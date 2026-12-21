import { t } from '@/i18n';
import { useEffect, useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { ChevronRight } from 'lucide-react';
import { toast } from 'sonner';
import { Field, FieldContent, FieldError, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import { api } from './api';
import QuotaLimitRow from './components/rules/QuotaLimitRow';
import {
  Choice,
  FIELD_GROUP_CLASS,
  NumberValueButton,
  Panel,
  createRuleControls,
} from './components/rules/RulePrimitives';
import { RulesEverydayCard, RulesGuardCard } from './components/rules/RulesEverydaySection';
import { useRulesForm } from './components/rules/useRulesForm';
import { normalizeRules, type Rules } from './schema';

export type RulesTab = 'task' | 'time' | 'scope' | 'more';
export type RulesJumpTarget = { tab?: RulesTab; anchor?: string; seq: number };

type RulesMode = 'earn' | 'goal' | 'study';
type GoalPace = 'batch' | 'once';

function inferGoalPace(rules: Rules): GoalPace {
  const target = Number(rules.dailyFreeAfterQuestions) || 0;
  if (target <= 0) return 'batch';
  return Number(rules.questionsPerRound) >= Math.min(100, target) ? 'once' : 'batch';
}

function collectActiveAdvancedRules(c: Rules): string[] {
  const list: string[] = [];
  if (c.playMode && c.playMode !== 'round') list.push(t('rules.t085'));
  if (c.difficultyRewardEnabled) list.push(t('rules.t052'));
  if (c.spacedRepetitionEnabled) list.push(t('rules.t002'));
  if (c.allDay === false) list.push(c.scheduleMode === 'allow' ? t('schedule.t014') : t('schedule.t013'));
  if (c.forceFullscreenGate) list.push(t('rules.t128'));
  if (c.appAccessMode && c.appAccessMode !== 'none') list.push(t('rules.appAccessLabel'));
  if ((c.watchWhitelist?.length || 0) > 0) list.push(t('rules.t057'));
  if (c.learningContent && c.learningContent !== 'quiz') list.push(t('rules.t095'));
  if (c.memorizeFirst) list.push(t('rules.t025'));
  if (Number(c.dailyFreeMinutes) > 0) list.push(t('rules.t102'));
  if (Number(c.bootFreeMinutes) > 0) list.push(t('rules.t103'));
  if ((c.timePoints?.length || 0) > 0) list.push(t('rules.t055'));
  if ((c.exemptWindows?.length || 0) > 0) list.push(t('rules.t056'));
  return list;
}

export default function RulesPage({
  state,
  sessionId,
  device,
  switchingChild = false,
  jumpTarget,
  onJumpHandled,
  onOpenAdvanced,
}: {
  state: any;
  sessionId: number;
  device?: any;
  switchingChild?: boolean;
  jumpTarget?: RulesJumpTarget | null;
  onJumpHandled?: () => void;
  onOpenAdvanced?: (anchor?: string) => void;
}) {
  const [goalPace, setGoalPace] = useState<GoalPace>(() => inferGoalPace(normalizeRules(state?.config)));
  const { form, c, change, save, errors } = useRulesForm({
    state,
    sessionId,
    switchingChild,
    onRemoteReset: normalized => setGoalPace(inferGoalPace(normalized)),
  });

  const deviceQuery = useQuery({
    queryKey: ['device', sessionId],
    queryFn: () => api('/api/device'),
    enabled: !device,
  });
  const deviceData = device ?? deviceQuery.data;

  useEffect(() => {
    if (!jumpTarget) return;
    if (!jumpTarget.anchor) {
      onJumpHandled?.();
      return;
    }
    const timer = window.setTimeout(() => {
      document.getElementById(jumpTarget.anchor!)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      onJumpHandled?.();
    }, 120);
    return () => window.clearTimeout(timer);
  }, [jumpTarget?.seq]);

  const { toggle, number } = createRuleControls(form, c, change);
  const openAdvanced = (anchor?: string) => {
    if (onOpenAdvanced) onOpenAdvanced(anchor);
    else location.hash = '/settings/advanced';
  };

  const supervisionEnabled = c.supervisionEnabled !== false;
  const mode: RulesMode = !supervisionEnabled
    ? 'study'
    : Number(c.dailyFreeAfterQuestions) > 0
      ? 'goal'
      : 'earn';

  const selectMode = (next: RulesMode) => {
    if (next === 'study') {
      change('supervisionEnabled', false);
      return;
    }
    if (next === 'earn') {
      change('supervisionEnabled', true);
      change('dailyFreeAfterQuestions', 0);
      return;
    }
    change('supervisionEnabled', true);
    if (!(Number(c.dailyFreeAfterQuestions) > 0)) {
      change('dailyFreeAfterQuestions', 20);
      setGoalPace(Number(c.questionsPerRound) >= 20 ? 'once' : 'batch');
    } else {
      setGoalPace(inferGoalPace(c));
    }
  };

  const selectGoalPace = (next: GoalPace) => {
    setGoalPace(next);
    const target = Math.max(1, Number(c.dailyFreeAfterQuestions) || 20);
    if (next === 'once') {
      const synced = Math.min(100, target);
      if (Number(c.questionsPerRound) !== synced) change('questionsPerRound', synced);
    } else if (Number(c.questionsPerRound) >= target && target > 1) {
      change('questionsPerRound', Math.min(5, target - 1));
    }
  };

  const roundLabel =
    c.playMode === 'streak'
      ? t('rules.t090')
      : c.playMode === 'count'
        ? t('rules.t091')
        : t('rules.t092');

  const rewardRow = (
    <Field orientation="horizontal" className="items-center justify-between py-3.5">
      <FieldContent>
        <FieldTitle>{t('rules.t081')}</FieldTitle>
      </FieldContent>
      {c.difficultyRewardEnabled ? (
        <button
          type="button"
          onClick={() => openAdvanced('setting-adv-quiz')}
          className="inline-flex shrink-0 items-center gap-1 text-xs text-muted-foreground transition-colors hover:text-foreground"
        >
          <span>{t('v4.rulesDifficultyManaged')}</span>
          <span className="font-medium text-primary">{t('v4.rulesAdvancedLink')}</span>
          <ChevronRight className="size-3.5 text-muted-foreground/70" />
        </button>
      ) : (
        number('sessionMinutes', 1, 120)
      )}
    </Field>
  );

  const dailyLimitRow = (
    <>
      <QuotaLimitRow
        title={t('rules.t082')}
        enabled={!!c.dailyLimitEnabled}
        value={Number.isFinite(Number(c.dailyMinutes)) ? Number(c.dailyMinutes) : 40}
        unit={t('common.t024')}
        min={1}
        max={480}
        presets={[20, 30, 40, 60, 90]}
        onChange={(enabled, val) => {
          change('dailyLimitEnabled', enabled);
          if (val !== undefined) change('dailyMinutes', val);
        }}
      />
      {c.dailyLimitEnabled && (
        <QuotaLimitRow
          id="setting-weekend-daily"
          title={t('rules.weekendDailyTitle')}
          enabled={!!c.weekendDailyEnabled}
          value={Number.isFinite(Number(c.weekendDailyMinutes)) ? Number(c.weekendDailyMinutes) : 60}
          unit={t('common.t024')}
          min={1}
          max={480}
          presets={[40, 60, 90, 120, 180]}
          offLabel={t('rules.weekendSameAsWeekday')}
          onChange={(enabled, val) => {
            change('weekendDailyEnabled', enabled);
            if (val !== undefined) change('weekendDailyMinutes', val);
          }}
        />
      )}
    </>
  );

  const activeAdvanced = collectActiveAdvancedRules(c);

  return (
    <form
      onSubmit={form.handleSubmit(
        v => save.mutate(v),
        () => toast.error(t('rules.t132')),
      )}
      className="rules-form space-y-5"
    >
      <Panel id="setting-rules-mode" title={t('rules.t084')}>
        <FieldSet className="gap-0">
          <FieldGroup className={FIELD_GROUP_CLASS}>
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{t('remote.t140')}</FieldTitle>
              </FieldContent>
              <Choice
                label={t('remote.t140')}
                value={mode}
                onChange={v => selectMode(v as RulesMode)}
                options={[
                  ['earn', t('v4.rulesModeEarn')],
                  ['goal', t('v4.rulesModeGoal')],
                  ['study', t('v4.rulesModeStudyOnly')],
                ]}
              />
            </Field>

            {mode === 'earn' && (
              <>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>{roundLabel}</FieldTitle>
                  </FieldContent>
                  {number('questionsPerRound', 1, 100)}
                </Field>
                {rewardRow}
                {dailyLimitRow}
                <QuotaLimitRow
                  title={t('rules.t083')}
                  enabled={!!c.roundsLimitEnabled}
                  value={Number.isFinite(Number(c.roundsPerDay)) ? Number(c.roundsPerDay) : 3}
                  unit={t('common.t010')}
                  min={1}
                  max={100}
                  presets={[1, 2, 3, 5, 8]}
                  onChange={(enabled, val) => {
                    change('roundsLimitEnabled', enabled);
                    if (val !== undefined) change('roundsPerDay', val);
                  }}
                />
              </>
            )}

            {mode === 'goal' && (
              <>
                <Field
                  id="setting-daily-free-questions"
                  orientation="horizontal"
                  className="scroll-mt-20 items-center justify-between py-3.5"
                >
                  <FieldContent>
                    <FieldTitle>{t('rules.dailyFreeAfterQuestions')}</FieldTitle>
                  </FieldContent>
                  <NumberValueButton
                    label={t('rules.dailyFreeAfterQuestions')}
                    value={Math.max(1, Number(c.dailyFreeAfterQuestions) || 20)}
                    min={1}
                    max={500}
                    unit={t('common.t009')}
                    presets={[10, 15, 20, 30, 50]}
                    onChange={v => {
                      change('dailyFreeAfterQuestions', v);
                      if (goalPace === 'once') {
                        change('questionsPerRound', Math.min(100, Math.max(1, v)));
                      }
                    }}
                  />
                </Field>

                <Field
                  orientation="horizontal"
                  className="flex-wrap items-center justify-between gap-2 py-3.5"
                >
                  <FieldContent>
                    <FieldTitle>{t('v4.rulesGoalPaceLabel')}</FieldTitle>
                  </FieldContent>
                  <div
                    className="inline-flex shrink-0 rounded-lg bg-secondary p-0.5"
                    role="radiogroup"
                    aria-label={t('v4.rulesGoalPaceLabel')}
                  >
                    {(
                      [
                        ['batch', t('v4.rulesGoalPaceBatch')],
                        ['once', t('v4.rulesGoalPaceOnce')],
                      ] as const
                    ).map(([id, label]) => (
                      <button
                        key={id}
                        type="button"
                        role="radio"
                        aria-checked={goalPace === id}
                        onClick={() => selectGoalPace(id)}
                        className={`rounded-md px-2.5 py-1 text-xs transition-colors ${
                          goalPace === id
                            ? 'bg-card font-medium text-foreground shadow-xs'
                            : 'text-muted-foreground hover:text-foreground'
                        }`}
                      >
                        {label}
                      </button>
                    ))}
                  </div>
                </Field>

                {goalPace === 'batch' && (
                  <>
                    <Field orientation="horizontal" className="items-center justify-between py-3.5">
                      <FieldContent>
                        <FieldTitle>{roundLabel}</FieldTitle>
                      </FieldContent>
                      {number('questionsPerRound', 1, 100)}
                    </Field>
                    {rewardRow}
                  </>
                )}

                {dailyLimitRow}
              </>
            )}

            {mode === 'study' && (
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{roundLabel}</FieldTitle>
                </FieldContent>
                {number('questionsPerRound', 1, 100)}
              </Field>
            )}
          </FieldGroup>
        </FieldSet>
      </Panel>

      <RulesEverydayCard
        c={c}
        typeCounts={state?.questionTypeCounts}
        change={change}
        toggle={toggle}
        number={number}
      />

      {mode !== 'study' && (
        <RulesGuardCard
          form={form}
          c={c}
          deviceData={deviceData}
          toggle={toggle}
          number={number}
        />
      )}

      <button
        type="button"
        onClick={() => openAdvanced()}
        className="flex w-full items-center justify-between gap-3 rounded-2xl bg-card px-4 py-3.5 text-left transition-colors hover:bg-accent/40 active:bg-accent sm:px-5 dark:border dark:border-border"
      >
        <span className="min-w-0 flex-1 truncate text-xs text-muted-foreground">
          {activeAdvanced.length > 0
            ? t('v4.rulesAdvancedActive', { p1: activeAdvanced.join('、') })
            : t('v4.rulesAdvancedHint')}
        </span>
        <span className="inline-flex shrink-0 items-center gap-1 text-sm font-medium text-foreground">
          <span>{t('v4.rulesAdvancedLink')}</span>
          <ChevronRight className="size-4 text-muted-foreground/70" />
        </span>
      </button>

      {errors.length > 0 && (
        <div className="space-y-2">
          {errors.map(item => (
            <FieldError key={item.key}>{item.text}</FieldError>
          ))}
        </div>
      )}
    </form>
  );
}
