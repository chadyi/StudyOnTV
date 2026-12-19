import { useMemo, useState } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import {
  AlertTriangle,
  BookOpen,
  ChevronRight,
  Globe,
  Loader2,
  Plus,
  Sparkles,
  Upload,
} from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { t } from '@/i18n';
import { Alert, AlertDescription } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import { consumeOpenBankMarket } from '@/components/remote/HomeActionNotices';
import { blank } from '@/components/bank/shared';
import BankEntryDialogs from './BankEntryDialogs';
import {
  effectiveSelectedBanks,
  nextQuizBanksAfterToggle,
  resolveActiveChildName,
  toggleQuickFilterChip,
  type StudyBankMeta,
} from './bank-scope';

type Props = {
  sessionId: number;
  state: any;
  activeChild?: string;
  meta: StudyBankMeta;
  metaLoading: boolean;
  onSelectBank: (bank: string) => void;
  onViewAllQuestions: () => void;
  onOpenAdvanced?: () => void;
};

function QuickChip({
  active,
  disabled,
  label,
  onClick,
}: {
  active: boolean;
  disabled: boolean;
  label: string;
  onClick: () => void;
}) {
  return (
    <button
      type="button"
      aria-pressed={active}
      disabled={disabled}
      onClick={onClick}
      className={`inline-flex h-7 shrink-0 items-center rounded-full border px-2.5 text-xs transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring disabled:opacity-60 ${
        active
          ? 'border-primary/40 bg-primary/10 font-medium text-primary'
          : 'border-border/70 bg-background text-muted-foreground hover:bg-accent hover:text-foreground'
      }`}
    >
      {label}
    </button>
  );
}

export default function BankScopeList({
  sessionId,
  state,
  activeChild,
  meta,
  metaLoading,
  onSelectBank,
  onViewAllQuestions,
  onOpenAdvanced,
}: Props) {
  const client = useQueryClient();
  const [form, setForm] = useState<any>(null);
  const [importing, setImporting] = useState(false);
  const [marketOpen, setMarketOpen] = useState(() => consumeOpenBankMarket());
  const [aiOpen, setAiOpen] = useState(false);

  const config = state?.config || {};
  const childrenList = Array.isArray(state?.children) ? state.children : [];
  const multiChild = childrenList.length >= 2;
  const childName = resolveActiveChildName(state, activeChild);

  const allBanks = meta.banks || [];
  const quizBanks: string[] = Array.isArray(config.quizBanks) ? config.quizBanks : [];
  const quizLevels: string[] = Array.isArray(config.quizLevels) ? config.quizLevels : [];
  const quizSubjects: string[] = Array.isArray(config.quizSubjects) ? config.quizSubjects : [];
  const gradeSubjects: Record<string, string[]> =
    config.gradeSubjects && typeof config.gradeSubjects === 'object' && !Array.isArray(config.gradeSubjects)
      ? config.gradeSubjects
      : {};
  const gradeSubjectEntries = Object.entries(gradeSubjects);
  const hasGradeSubjects = gradeSubjectEntries.length > 0;

  const activeBanks = useMemo(
    () => effectiveSelectedBanks(quizBanks, allBanks),
    [quizBanks, allBanks],
  );
  const enabledBankCount = activeBanks.length === 0 ? allBanks.length : activeBanks.length;
  const isBankEnabled = (bank: string) => activeBanks.length === 0 || activeBanks.includes(bank);

  const levelOptions = useMemo(
    () => Array.from(new Set([...(meta.levels || []), ...quizLevels])).filter(Boolean),
    [meta.levels, quizLevels],
  );
  const subjectOptions = useMemo(
    () => Array.from(new Set([...(meta.subjects || []), ...quizSubjects])).filter(Boolean),
    [meta.subjects, quizSubjects],
  );

  const saveScope = useMutation({
    mutationFn: (patch: Record<string, any>) => api('/api/config', 'PUT', patch),
    onSuccess: (res: any) => {
      client.setQueryData(['state', sessionId], (old: any) =>
        old ? { ...old, config: res.config } : old,
      );
      void client.invalidateQueries({ queryKey: ['state', sessionId] });
      void client.invalidateQueries({ queryKey: ['bank-meta'] });
    },
    onError: (e: any) => toast.error(e?.message || t('common.t008')),
  });

  function handleToggleBank(bank: string, checked: boolean) {
    const nextBanks = nextQuizBanksAfterToggle({
      bank,
      checked,
      quizBanks,
      allBanks,
      multiChild,
    });
    if (!nextBanks) {
      toast.message(t('v4.studyKeepOneBank'));
      return;
    }
    saveScope.mutate({ quizBanks: nextBanks });
  }

  function handleToggleLevel(level: string) {
    const next = toggleQuickFilterChip(quizLevels, level, levelOptions);
    saveScope.mutate({ quizLevels: next });
  }

  function handleToggleSubject(subject: string) {
    const next = toggleQuickFilterChip(quizSubjects, subject, subjectOptions);
    saveScope.mutate({ quizSubjects: next });
  }

  function clearFilters() {
    saveScope.mutate({ quizLevels: [], quizSubjects: [], gradeSubjects: {} });
  }

  const hasActiveScopeCount = typeof meta.activeScopeCount === 'number';
  const showZeroAlert = hasActiveScopeCount && meta.activeScopeCount === 0 && meta.total > 0;
  const defaultNewBank = activeBanks[0] || allBanks[0] || blank.bank;

  const summaryText = hasActiveScopeCount
    ? multiChild && childName
      ? t('v4.studyScopeSummary', { p1: childName, p2: meta.activeScopeCount })
      : t('v4.studyScopeSummarySingle', { p1: meta.activeScopeCount })
    : allBanks.length > 0
      ? `${t('common.t003')} ${enabledBankCount}/${allBanks.length}`
      : t('v4.studyAllBanks');

  const gradeSubjectSummary = gradeSubjectEntries
    .map(([grade, subs]) => `${grade}（${subs.length ? subs.join('、') : t('common.t014')}）`)
    .join(' · ');

  const hasQuickFilters = !hasGradeSubjects && (levelOptions.length > 0 || subjectOptions.length > 0);
  const hasFilterActive = quizLevels.length > 0 || quizSubjects.length > 0;

  return (
    <div className="space-y-3 pb-6">
      <section className="rounded-2xl bg-card px-4 py-3.5 dark:border dark:border-border">
        <div className="flex items-center justify-between gap-2">
          <p className="min-w-0 text-sm font-medium text-foreground tabular-nums">{summaryText}</p>
          {saveScope.isPending && (
            <Loader2 className="size-3.5 shrink-0 animate-spin text-muted-foreground" aria-hidden="true" />
          )}
        </div>

        {showZeroAlert && (
          <Alert variant="destructive" className="mt-3">
            <AlertTriangle className="size-4" />
            <AlertDescription className="flex flex-col gap-2 text-xs leading-5 text-destructive">
              <span>{t('v4.studyScopeZero')}</span>
              <Button
                type="button"
                size="sm"
                variant="outline"
                className="h-7 w-fit border-destructive/30 bg-background px-2.5 text-xs text-destructive hover:bg-destructive/10 hover:text-destructive"
                disabled={saveScope.isPending}
                onClick={clearFilters}
              >
                {t('v4.studyClearFilters')}
              </Button>
            </AlertDescription>
          </Alert>
        )}

        {hasGradeSubjects && (
          <div className="mt-3 flex flex-wrap items-center justify-between gap-2 border-t border-border/60 pt-2.5">
            <div className="min-w-0 flex-1 text-xs leading-5 text-muted-foreground">
              <span className="font-medium text-foreground">{t('v4.studyGradeSubjectsActive')}</span>
              {gradeSubjectSummary && <span className="ms-1.5">{gradeSubjectSummary}</span>}
            </div>
            {onOpenAdvanced && (
              <Button
                type="button"
                size="sm"
                variant="outline"
                className="h-7 shrink-0 px-2.5 text-xs"
                onClick={onOpenAdvanced}
              >
                {t('v4.studyEditInAdvanced')}
              </Button>
            )}
          </div>
        )}

        {hasQuickFilters && (
          <div className="mt-3 space-y-2 border-t border-border/60 pt-2.5">
            {hasFilterActive && (
              <p className="text-[11px] font-medium text-muted-foreground">{t('v4.studyActiveFilters')}</p>
            )}
            {levelOptions.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5">
                <QuickChip
                  active={quizLevels.length === 0}
                  disabled={saveScope.isPending}
                  label={t('v4.studyAllGrades')}
                  onClick={() => handleToggleLevel('')}
                />
                {levelOptions.map(lvl => (
                  <QuickChip
                    key={lvl}
                    active={quizLevels.includes(lvl)}
                    disabled={saveScope.isPending}
                    label={lvl}
                    onClick={() => handleToggleLevel(lvl)}
                  />
                ))}
              </div>
            )}
            {subjectOptions.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5">
                <QuickChip
                  active={quizSubjects.length === 0}
                  disabled={saveScope.isPending}
                  label={t('v4.studyAllSubjects')}
                  onClick={() => handleToggleSubject('')}
                />
                {subjectOptions.map(sub => (
                  <QuickChip
                    key={sub}
                    active={quizSubjects.includes(sub)}
                    disabled={saveScope.isPending}
                    label={sub}
                    onClick={() => handleToggleSubject(sub)}
                  />
                ))}
              </div>
            )}
          </div>
        )}
      </section>

      <div className="grid grid-cols-2 gap-2 sm:flex sm:flex-wrap sm:items-center">
        <Button
          type="button"
          size="sm"
          variant={meta.total === 0 ? 'default' : 'secondary'}
          className="h-9 justify-center"
          onClick={() => setMarketOpen(true)}
        >
          <Globe className="size-4" />
          <span>{t('bank.t098')}</span>
        </Button>
        <Button
          type="button"
          size="sm"
          variant="secondary"
          className="h-9 justify-center"
          onClick={() => setImporting(true)}
        >
          <Upload className="size-4" />
          <span>{t('bank.t096')}</span>
        </Button>
        <Button
          type="button"
          size="sm"
          variant="secondary"
          className="h-9 justify-center"
          onClick={() => setAiOpen(true)}
        >
          <Sparkles className="size-4" />
          <span>{t('bank.t097')}</span>
        </Button>
        <Button
          type="button"
          size="sm"
          variant={meta.total === 0 ? 'secondary' : 'default'}
          className="h-9 justify-center"
          onClick={() => setForm({ ...blank, bank: defaultNewBank })}
        >
          <Plus className="size-4" />
          <span>{t('bank.t095')}</span>
        </Button>
      </div>

      <section className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
        {metaLoading && allBanks.length === 0 ? (
          <div className="flex items-center justify-center gap-2 py-12 text-sm text-muted-foreground">
            <Loader2 className="size-4 animate-spin" />
            <span>{t('bank.t295')}</span>
          </div>
        ) : allBanks.length === 0 ? (
          <div className="flex flex-col items-center justify-center gap-2 px-6 py-12 text-center">
            <BookOpen className="size-6 text-muted-foreground/70" />
            <p className="text-sm font-medium text-foreground">{t('bank.t299')}</p>
            <p className="text-xs text-muted-foreground">{t('bank.t300')}</p>
          </div>
        ) : (
          <div className="divide-y divide-border/60">
            {allBanks.map(bank => {
              const stat = meta.bankStats?.[bank];
              const checked = isBankEnabled(bank);
              return (
                <div key={bank} className="flex items-center">
                  <button
                    type="button"
                    onClick={() => onSelectBank(bank)}
                    className="flex min-w-0 flex-1 items-center justify-between gap-2 px-4 py-3.5 text-left transition-colors hover:bg-accent/50 active:bg-accent/70 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                  >
                    <div className="min-w-0 flex-1">
                      <span className="block truncate text-sm font-medium text-foreground">{bank}</span>
                      {stat && (
                        <span className="mt-0.5 flex items-center gap-2 text-xs text-muted-foreground tabular-nums">
                          <span>{t('v4.studyBankCount', { p1: stat.total })}</span>
                          {stat.wrong > 0 && (
                            <span className="text-destructive">{t('v4.studyBankWrong', { p1: stat.wrong })}</span>
                          )}
                        </span>
                      )}
                    </div>
                    <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" aria-hidden="true" />
                  </button>
                  <div className="flex shrink-0 items-center pe-4 ps-2">
                    <Switch
                      aria-label={bank}
                      checked={checked}
                      disabled={saveScope.isPending}
                      onCheckedChange={next => handleToggleBank(bank, next)}
                    />
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </section>

      {meta.total > 0 && (
        <button
          type="button"
          onClick={onViewAllQuestions}
          className="flex w-full items-center justify-between rounded-2xl bg-card px-4 py-3 text-sm text-muted-foreground transition-colors hover:bg-accent/50 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring dark:border dark:border-border"
        >
          <span>{t('v4.studyAllQuestions')}</span>
          <span className="inline-flex items-center gap-1 text-xs tabular-nums">
            <span>{t('v4.studyBankCount', { p1: meta.total })}</span>
            <ChevronRight className="size-4 opacity-60" aria-hidden="true" />
          </span>
        </button>
      )}

      <BankEntryDialogs
        sessionId={sessionId}
        meta={meta}
        defaultBank={defaultNewBank}
        form={form}
        importing={importing}
        marketOpen={marketOpen}
        aiOpen={aiOpen}
        onCloseForm={() => setForm(null)}
        onImportingChange={setImporting}
        onMarketOpenChange={setMarketOpen}
        onAiOpenChange={setAiOpen}
      />
    </div>
  );
}
