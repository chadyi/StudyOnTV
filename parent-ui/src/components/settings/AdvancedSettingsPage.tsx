import { t } from '@/i18n';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ChevronDown } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import BankAutomationPanel from '@/BankAutomationPanel';
import DevicesPage from '@/DevicesPage';
import LogsPage from '@/LogsPage';
import DeviceDailyReportSection from '@/components/device/DeviceDailyReportSection';
import DeviceIntegrationSection from '@/components/device/DeviceIntegrationSection';
import { AdvancedAppGuardSection, AdvancedScheduleSection } from '@/components/rules/AdvancedGuardSection';
import { AdvancedQuizSection, AdvancedRareSection } from '@/components/rules/AdvancedQuizSection';
import MemoryRulesTab from '@/components/rules/MemoryRulesTab';
import { createRuleControls } from '@/components/rules/RulePrimitives';
import ScopeRulesTab from '@/components/rules/ScopeRulesTab';
import { useRulesForm } from '@/components/rules/useRulesForm';
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible';
import { FieldError } from '@/components/ui/field';
import { Separator } from '@/components/ui/separator';

const COLLAPSIBLE_ANCHORS = new Set([
  'setting-adv-rare',
  'setting-adv-sources',
  'setting-adv-devices',
  'setting-adv-integration',
  'setting-adv-logs',
]);

function DeviceCollapsibleSection({
  id,
  title,
  open,
  onOpenChange,
  children,
}: {
  id: string;
  title: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  children: ReactNode;
}) {
  return (
    <section id={id} className="scroll-mt-20">
      <Collapsible open={open} onOpenChange={onOpenChange}>
        <CollapsibleTrigger
          type="button"
          className="flex w-full items-center justify-between gap-3 rounded-2xl bg-card px-4 py-3.5 text-left text-sm font-medium text-foreground transition-colors hover:bg-accent/40 sm:px-5 dark:border dark:border-border"
        >
          <span>{title}</span>
          <ChevronDown
            className={`size-4 shrink-0 text-muted-foreground transition-transform ${open ? 'rotate-180' : ''}`}
          />
        </CollapsibleTrigger>
        <CollapsibleContent className="pt-3">{open ? children : null}</CollapsibleContent>
      </Collapsible>
    </section>
  );
}

export default function AdvancedSettingsPage({
  state,
  sessionId,
  device,
  switchingChild = false,
  localOnly,
  onSwitchHost,
  focusAnchor,
  focusSeq,
  onAnchorFocused,
}: {
  state: any;
  sessionId: number;
  device?: any;
  switchingChild?: boolean;
  localOnly: boolean;
  onSwitchHost: (host: string, name?: string) => void;
  focusAnchor?: string;
  focusSeq?: number;
  onAnchorFocused?: () => void;
}) {
  const [gradeSubjectMode, setGradeSubjectMode] = useState(
    () => Object.keys(state?.config?.gradeSubjects || {}).length > 0,
  );
  const [openBlocks, setOpenBlocks] = useState<Record<string, boolean>>(() =>
    focusAnchor && COLLAPSIBLE_ANCHORS.has(focusAnchor) ? { [focusAnchor]: true } : {},
  );
  const handledFocusRef = useRef('');

  const { form, c, change, save, errors } = useRulesForm({
    state,
    sessionId,
    switchingChild,
    onRemoteReset: (normalized, childChanged) => {
      const hasRemote = Object.keys(normalized.gradeSubjects || {}).length > 0;
      if (childChanged) setGradeSubjectMode(hasRemote);
      else if (hasRemote) setGradeSubjectMode(true);
    },
  });

  const bankMeta = useQuery({
    queryKey: ['bank-meta', sessionId],
    queryFn: () => api('/api/questions/meta'),
  });
  const deviceQuery = useQuery({
    queryKey: ['device', sessionId],
    queryFn: () => api('/api/device'),
    enabled: !device,
  });
  const deviceData = device ?? deviceQuery.data;
  const effectiveLocalOnly = localOnly || !!deviceData?.localOnly;

  useEffect(() => {
    if (!focusAnchor) return;
    const focusKey = `${focusAnchor}:${focusSeq ?? 0}`;
    if (handledFocusRef.current === focusKey) return;
    if (COLLAPSIBLE_ANCHORS.has(focusAnchor) && !openBlocks[focusAnchor]) {
      setOpenBlocks(prev => ({ ...prev, [focusAnchor]: true }));
      return;
    }
    const timer = window.setTimeout(() => {
      handledFocusRef.current = focusKey;
      document.getElementById(focusAnchor)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
      onAnchorFocused?.();
    }, 120);
    return () => window.clearTimeout(timer);
  }, [focusAnchor, focusSeq, openBlocks]);

  const setBlockOpen = (id: string, open: boolean) =>
    setOpenBlocks(prev => (prev[id] === open ? prev : { ...prev, [id]: open }));

  const { toggle, number } = createRuleControls(form, c, change);
  const scopeSubjects: string[] = bankMeta.data?.subjects || [];
  const scopeLevels: string[] = bankMeta.data?.levels || [];

  return (
    <div className="space-y-7">
      <form
        onSubmit={form.handleSubmit(
          v => save.mutate(v),
          () => toast.error(t('rules.t132')),
        )}
        className="space-y-5"
      >
        <h2 className="px-1 text-xs font-semibold tracking-wider text-muted-foreground">
          {t('v4.advancedChildScope')}
        </h2>

        <AdvancedQuizSection
          id="setting-adv-quiz"
          form={form}
          c={c}
          change={change}
          toggle={toggle}
          number={number}
        />

        <MemoryRulesTab
          id="setting-adv-memory"
          form={form}
          c={c}
          state={state}
          sessionId={sessionId}
          toggle={toggle}
          number={number}
        />

        <ScopeRulesTab
          id="setting-adv-scope"
          title={t('v4.advancedOrderScope')}
          c={c}
          scopeSubjects={scopeSubjects}
          scopeLevels={scopeLevels}
          gradeSubjectMode={gradeSubjectMode}
          setGradeSubjectMode={setGradeSubjectMode}
          change={change}
          toggle={toggle}
        />

        <AdvancedScheduleSection
          id="setting-adv-time"
          form={form}
          c={c}
          change={change}
          toggle={toggle}
        />

        <AdvancedAppGuardSection
          id="setting-adv-guard"
          form={form}
          c={c}
          deviceData={deviceData}
          change={change}
          toggle={toggle}
        />

        <AdvancedRareSection
          id="setting-adv-rare"
          open={!!openBlocks['setting-adv-rare']}
          onOpenChange={open => setBlockOpen('setting-adv-rare', open)}
          form={form}
          c={c}
          change={change}
          toggle={toggle}
          number={number}
        />

        {errors.length > 0 && (
          <div className="space-y-2">
            {errors.map(item => (
              <FieldError key={item.key}>{item.text}</FieldError>
            ))}
          </div>
        )}
      </form>

      <Separator />

      <div className="space-y-3">
        <h2 className="px-1 text-xs font-semibold tracking-wider text-muted-foreground">
          {t('v4.advancedDeviceScope')}
        </h2>

        <DeviceCollapsibleSection
          id="setting-adv-sources"
          title={t('v4.advancedSources')}
          open={!!openBlocks['setting-adv-sources']}
          onOpenChange={open => setBlockOpen('setting-adv-sources', open)}
        >
          <BankAutomationPanel sessionId={sessionId} mode="sources" bare />
        </DeviceCollapsibleSection>

        <DeviceCollapsibleSection
          id="setting-adv-devices"
          title={t('v4.advancedSync')}
          open={!!openBlocks['setting-adv-devices']}
          onOpenChange={open => setBlockOpen('setting-adv-devices', open)}
        >
          <DevicesPage
            sessionId={sessionId}
            device={deviceData}
            questionCount={state?.questions}
            onSwitchHost={onSwitchHost}
          />
        </DeviceCollapsibleSection>

        <DeviceCollapsibleSection
          id="setting-adv-integration"
          title={t('v4.advancedWebhookMcp')}
          open={!!openBlocks['setting-adv-integration']}
          onOpenChange={open => setBlockOpen('setting-adv-integration', open)}
        >
          <div className="space-y-4">
            <DeviceDailyReportSection sessionId={sessionId} localOnly={effectiveLocalOnly} />
            <DeviceIntegrationSection sessionId={sessionId} deviceData={deviceData} />
          </div>
        </DeviceCollapsibleSection>

        <DeviceCollapsibleSection
          id="setting-adv-logs"
          title={t('v4.advancedLogs')}
          open={!!openBlocks['setting-adv-logs']}
          onOpenChange={open => setBlockOpen('setting-adv-logs', open)}
        >
          <LogsPage sessionId={sessionId} />
        </DeviceCollapsibleSection>
      </div>
    </div>
  );
}
