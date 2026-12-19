import { t } from '@/i18n';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from './api';
import { Accordion, AccordionContent, AccordionItem, AccordionTrigger } from '@/components/ui/accordion';
import { SaveStatus, type SaveState } from '@/components/ui/save-status';
import { Button } from '@/components/ui/button';
import { Card, CardContent } from '@/components/ui/card';
import { Checkbox } from '@/components/ui/checkbox';
import { Field, FieldContent, FieldDescription, FieldError, FieldGroup, FieldLabel, FieldLegend, FieldSet, FieldTitle } from '@/components/ui/field';
import { Input } from '@/components/ui/input';
import { Separator } from '@/components/ui/separator';
import { Textarea } from '@/components/ui/textarea';
import { Switch } from '@/components/ui/switch';
import { NumberValueButton } from '@/components/rules/RulePrimitives';
import { useViewPref } from '@/lib/view-prefs';

const getTypeOptions = (): [string, string][] => [
  ['single', t('automation.t001')],
  ['multiple', t('automation.t002')],
  ['boolean', t('automation.t003')],
  ['text', t('automation.t004')],
  ['subjective', t('automation.t005')],
];
const inIntRange = (v: unknown, min: number, max: number) => {
  const n = Number(v);
  return v !== '' && v !== null && v !== undefined && Number.isInteger(n) && n >= min && n <= max;
};

function AutomationRow({ title, children }: { title: string; children: ReactNode }) {
  return (
    <Field orientation="horizontal" className="items-center justify-between border-t border-border/60 py-3">
      <FieldContent>
        <FieldTitle>{title}</FieldTitle>
      </FieldContent>
      {children}
    </Field>
  );
}

export default function BankAutomationPanel({
  sessionId,
  mode = 'all',
  bare = false,
}: {
  sessionId: number;
  mode?: 'all' | 'ai' | 'sources';
  bare?: boolean;
}) {
  const client = useQueryClient();
  const query = useQuery({
    queryKey: ['bankAutomation', sessionId],
    queryFn: () => api('/api/bank-automation'),
    refetchInterval: 5000,
  });
  const [accordionValue, setAccordionValue] = useViewPref<string>('bank.automationOpen', '');
  const [dirty, setDirty] = useState(false);
  const [saved, setSaved] = useState(false);
  const [form, setForm] = useState<any>({
    sources: [],
    autoAi: false,
    dailyRefill: false,
    minimum: 30,
    batch: 10,
    masteryAttempts: 5,
    masteryAccuracy: 90,
    topic: '',
    types: ['single', 'text'],
  });
  const [saveError, setSaveError] = useState('');
  const [failedSignature, setFailedSignature] = useState('');
  const signature = JSON.stringify(form);
  const latestSignature = useRef(signature);
  latestSignature.current = signature;

  useEffect(() => {
    if (query.data && !dirty) setForm((old: any) => ({ ...old, ...query.data }));
  }, [query.data, dirty]);

  const field = (key: string, value: any) => {
    setDirty(true);
    setSaved(false);
    setSaveError('');
    setForm((f: any) => ({ ...f, [key]: value }));
  };

  const updateSource = (idx: number, patch: Record<string, any>) =>
    field('sources', form.sources.map((s: any, j: number) => (idx === j ? { ...s, ...patch } : s)));

  const save = useMutation({
    mutationFn: (body: any) => api('/api/bank-automation', 'PUT', body),
    onMutate: () => setSaveError(''),
    onSuccess: (r, body) => {
      client.setQueryData(['bankAutomation', sessionId], r);
      if (latestSignature.current === JSON.stringify(body)) {
        setForm((old: any) => ({ ...old, ...r }));
        setDirty(false);
        setSaved(true);
        setFailedSignature('');
      }
    },
    onError: (e: any, body) => {
      setSaveError(e?.message || t('common.t008'));
      setFailedSignature(JSON.stringify(body));
      toast.error(e.message);
    },
  });

  const types: string[] = form.types || [];
  const trimmedSources = (form.sources || []).map((s: any) => ({
    name: String(s?.name || '').trim(),
    url: String(s?.url || '').trim(),
  }));
  const hasDraftSource = trimmedSources.some((s: any) => !s.name || !s.url);
  const sourceNameTooLong = trimmedSources.some((s: any) => s.name.length > 40);
  const sourceInvalidUrl = trimmedSources.some((s: any) => s.url && !/^https?:\/\/\S+/.test(s.url));
  const sourceDupName = new Set(trimmedSources.map((s: any) => s.name).filter(Boolean)).size !== trimmedSources.filter((s: any) => s.name).length;
  const sourceDupUrl = new Set(trimmedSources.map((s: any) => s.url).filter(Boolean)).size !== trimmedSources.filter((s: any) => s.url).length;
  const sourcesValid = !hasDraftSource && !sourceNameTooLong && !sourceInvalidUrl && !sourceDupName && !sourceDupUrl;
  const missingTopic = !!form.autoAi && !String(form.topic || '').trim();
  const topicTooLong = String(form.topic || '').trim().length > 2000;
  // 开启自动补题但未填出题范围时拦截自动保存，避免设备端返回「自动补题需要填写出题范围」错误
  const valid =
    sourcesValid &&
    inIntRange(form.minimum, 1, 500) &&
    inIntRange(form.batch, 1, 20) &&
    inIntRange(form.masteryAttempts, 1, 100) &&
    inIntRange(form.masteryAccuracy, 50, 100) &&
    !missingTopic &&
    !topicTooLong &&
    (!form.autoAi || types.length > 0);

  useEffect(() => {
    if (!dirty || !valid || save.isPending || failedSignature === signature) return;
    const timer = window.setTimeout(() => save.mutate(form), 800);
    return () => window.clearTimeout(timer);
  }, [signature, dirty, valid, save.isPending, failedSignature]);

  const sync = useMutation({
    mutationFn: () => api('/api/bank-automation/sync', 'POST', {}),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['bankAutomation', sessionId] });
      client.invalidateQueries({ queryKey: ['bank'] });
      client.invalidateQueries({ queryKey: ['bank-meta'] });
      toast.message(t('automation.t006'));
    },
    onError: (e: any) => toast.error(e.message),
  });

  const status = query.data?.status;
  const saveState: SaveState = save.isPending ? 'saving' : saveError ? 'error' : dirty ? (valid ? 'pending' : 'idle') : saved ? 'saved' : 'idle';
  const showSources = mode !== 'ai';
  const showAi = mode !== 'sources';
  const syncDisabled = dirty || !valid || missingTopic || sync.isPending || query.data?.running;

  const content = (
    <FieldGroup className="gap-4">
      {showSources && (
        <FieldSet className="gap-2.5">
          <div className="flex items-center justify-between gap-2">
            <div className="flex min-w-0 items-center gap-2">
              <FieldLegend className="mb-0">{t('automation.t008')}</FieldLegend>
              {bare && mode === 'sources' && <SaveStatus state={saveState} />}
            </div>
            <Button type="button" variant="outline" size="sm" className="shrink-0" disabled={form.sources.length >= 20} onClick={() => field('sources', [...form.sources, { name: '', url: '', enabled: true }])}>
              {t('automation.t010')}
            </Button>
          </div>
          {form.sources.length > 0 && (
            <div className="space-y-2">
              {form.sources.map((source: any, i: number) => (
                <div key={i} className="grid gap-2 rounded-xl border border-border/60 bg-muted/20 p-3 lg:grid-cols-[9rem_minmax(0,1fr)_auto_auto] lg:items-center">
                  <Input aria-label={t('automation.t011')} placeholder={t('automation.t012')} value={source.name} onChange={e => updateSource(i, { name: e.target.value })} />
                  <Input aria-label={t('automation.t013')} placeholder="https://…/questions.json" value={source.url} onChange={e => updateSource(i, { url: e.target.value })} />
                  <Field orientation="horizontal" className="w-auto gap-2">
                    <Checkbox id={`source-enabled-${i}`} checked={source.enabled !== false} onCheckedChange={checked => updateSource(i, { enabled: checked === true })} />
                    <FieldLabel htmlFor={`source-enabled-${i}`} className="font-normal">{t('automation.t014')}</FieldLabel>
                  </Field>
                  <Button type="button" variant="ghost" size="sm" onClick={() => field('sources', form.sources.filter((_: any, j: number) => i !== j))}>
                    {t('automation.t015')}
                  </Button>
                </div>
              ))}
            </div>
          )}
          {hasDraftSource && <FieldDescription className="text-xs text-amber-600 dark:text-amber-400">{t('automation.t016')}</FieldDescription>}
          {sourceNameTooLong && <FieldError>{t('automation.t017')}</FieldError>}
          {sourceInvalidUrl && <FieldError>{t('automation.t018')}</FieldError>}
          {sourceDupName && <FieldError>{t('automation.t019')}</FieldError>}
          {sourceDupUrl && <FieldError>{t('automation.t020')}</FieldError>}
        </FieldSet>
      )}

      {showSources && showAi && <Separator />}

      {showAi && (
        <FieldSet className="gap-0">
          <Field orientation="horizontal" className="items-center justify-between py-2.5">
            <FieldContent><FieldTitle className="text-sm font-semibold">{t('automation.t021')}</FieldTitle></FieldContent>
            <Switch aria-label={t('automation.t021')} className="w-8! shrink-0" checked={!!form.autoAi} onCheckedChange={v => field('autoAi', v)} />
          </Field>
          {form.autoAi && (
            <>
              <AutomationRow title={t('automation.dailyRefill')}>
                <Switch aria-label={t('automation.dailyRefill')} className="w-8! shrink-0" checked={!!form.dailyRefill} onCheckedChange={v => field('dailyRefill', v)} />
              </AutomationRow>
              <AutomationRow title={t('automation.t022')}>
                <NumberValueButton label={t('automation.t022')} value={Number(form.minimum) || 30} min={1} max={500} unit={t('common.t009')} presets={[10, 20, 30, 50, 100]} onChange={v => field('minimum', v)} />
              </AutomationRow>
              <AutomationRow title={t('automation.t023')}>
                <NumberValueButton label={t('automation.t023')} value={Number(form.batch) || 10} min={1} max={20} unit={t('common.t009')} presets={[5, 10, 15, 20]} onChange={v => field('batch', v)} />
              </AutomationRow>
              <AutomationRow title={t('automation.t024')}>
                <NumberValueButton label={t('automation.t024')} value={Number(form.masteryAttempts) || 5} min={1} max={100} unit={t('common.t010')} presets={[3, 5, 8, 10, 15]} onChange={v => field('masteryAttempts', v)} />
              </AutomationRow>
              <AutomationRow title={t('automation.t025')}>
                <NumberValueButton label={t('automation.t025')} value={Number(form.masteryAccuracy) || 90} min={50} max={100} unit="%" presets={[70, 80, 85, 90, 95, 100]} onChange={v => field('masteryAccuracy', v)} />
              </AutomationRow>
              <Field orientation="responsive" className="border-t border-border/60 py-3">
                <FieldContent>
                  <FieldTitle>{t('automation.t026')}</FieldTitle>
                  {form.autoAi && types.length === 0 && <FieldError>{t('automation.t027')}</FieldError>}
                </FieldContent>
                <div className="flex flex-wrap gap-x-4 gap-y-2">
                  {getTypeOptions().map(([value, label]) => (
                    <Field key={value} orientation="horizontal" className="w-auto gap-2">
                      <Checkbox id={`auto-type-${value}`} checked={types.includes(value)} onCheckedChange={checked => field('types', checked ? [...types, value] : types.filter((item: string) => item !== value))} />
                      <FieldLabel htmlFor={`auto-type-${value}`} className="font-normal">{label}</FieldLabel>
                    </Field>
                  ))}
                </div>
              </Field>
              <Field data-invalid={missingTopic || topicTooLong} className="space-y-1.5 border-t border-border/60 pt-3">
                <FieldLabel htmlFor="auto-ai-topic">{t('automation.t028')}</FieldLabel>
                <Textarea id="auto-ai-topic" aria-label={t('automation.t028')} aria-invalid={missingTopic || topicTooLong} placeholder={t('automation.t029')} value={form.topic} onChange={e => field('topic', e.target.value)} />
                {missingTopic && <FieldError>{t('automation.t028')} · {t('device.t107')}</FieldError>}
                {topicTooLong && <FieldError>{t('automation.t031')}</FieldError>}
              </Field>
            </>
          )}
        </FieldSet>
      )}

      <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
        <div className="min-w-0 space-y-0.5 text-xs text-muted-foreground">
          {status?.at && <p className="tabular-nums">{t('automation.t032')}{new Date(status.at).toLocaleString()} {status.message || ''}</p>}
          {status?.skipReason && <p className="text-foreground/80">{status.skipReason}</p>}
          {showSources && (status?.sources || []).map((s: any) => <p key={s.name}>{s.name}：{s.ok ? t('automation.t033', { p1: s.imported }) : s.message}</p>)}
          {showAi && status?.generated !== undefined && <p>{t('automation.t034')} {status.generated} {t('automation.t035')} {status.pausedMastered || 0} {t('common.t009')}</p>}
        </div>
        <Button type="button" variant="outline" size="sm" className="ms-auto shrink-0" disabled={syncDisabled} onClick={() => sync.mutate()}>
          {query.data?.running ? t('automation.t036') : t('automation.t037')}
        </Button>
      </div>
    </FieldGroup>
  );

  if (bare) {
    if (mode === 'sources') {
      return <div className="overflow-hidden rounded-2xl bg-card p-4 sm:p-5 dark:border dark:border-border">{content}</div>;
    }
    return (
      <section className="space-y-2">
        <div className="flex items-center justify-between gap-2 px-1">
          <span className="text-xs font-medium text-muted-foreground">{mode === 'ai' ? t('automation.t021') : t('automation.t007')}</span>
          <SaveStatus state={saveState} />
        </div>
        <div className="overflow-hidden rounded-2xl bg-card p-4 sm:p-5 dark:border dark:border-border">{content}</div>
      </section>
    );
  }

  return (
    <Card className="mt-3 gap-0 overflow-hidden py-0 shadow-none">
      <Accordion type="single" collapsible value={accordionValue} onValueChange={setAccordionValue}>
        <AccordionItem value="automation" className="border-0">
          <AccordionTrigger className="px-4 py-3.5 hover:no-underline">
            <span className="me-auto text-start text-sm font-semibold">{t('automation.t007')}</span>
            <SaveStatus state={saveState} />
          </AccordionTrigger>
          <AccordionContent className="border-t p-0">
            <CardContent className="p-4 sm:p-5">{content}</CardContent>
          </AccordionContent>
        </AccordionItem>
      </Accordion>
    </Card>
  );
}
