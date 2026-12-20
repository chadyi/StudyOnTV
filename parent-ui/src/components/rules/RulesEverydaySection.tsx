import { t } from '@/i18n';
import type { ReactNode } from 'react';
import { Controller, type UseFormReturn } from 'react-hook-form';
import { Field, FieldContent, FieldDescription, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import type { Rules } from '@/schema';
import WatchWhitelistField from '@/WatchWhitelistField';
import QuestionTypeMixBar from './QuestionTypeMixBar';
import { Choice, FIELD_GROUP_CLASS, Panel } from './RulePrimitives';

export function RulesEverydayCard({
  c,
  studyOnly,
  roundLabel,
  typeCounts,
  change,
  toggle,
  number,
}: {
  c: Rules;
  studyOnly: boolean;
  roundLabel: string;
  typeCounts?: Record<string, number>;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
}) {
  return (
    <Panel title={t('v4.rulesEverydaySection')}>
      <FieldSet className="gap-0">
        <FieldGroup className={FIELD_GROUP_CLASS}>
          {studyOnly && (
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{roundLabel}</FieldTitle>
              </FieldContent>
              {number('questionsPerRound', 1, 100)}
            </Field>
          )}

          <QuestionTypeMixBar
            enabled={!!c.typeMixEnabled}
            questionsPerRound={Number(c.questionsPerRound) || 5}
            weights={c.typeMixWeights || {}}
            bankCounts={typeCounts}
            onToggle={v => change('typeMixEnabled', v)}
            onWeightsChange={next => change('typeMixWeights', next)}
          />

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t042')}</FieldTitle>
            </FieldContent>
            {toggle('shuffleOptions')}
          </Field>

          <Field
            id="setting-auto-next"
            orientation="horizontal"
            className="scroll-mt-20 items-center justify-between py-3.5"
          >
            <FieldContent>
              <FieldTitle>{t('rules.autoNextSeconds')}</FieldTitle>
            </FieldContent>
            {number('autoNextSeconds', 0, 30)}
          </Field>

          <Field
            id="setting-sound-effects"
            orientation="horizontal"
            className="scroll-mt-20 items-center justify-between py-3.5"
          >
            <FieldContent>
              <FieldTitle>{t('rules.soundEffects')}</FieldTitle>
            </FieldContent>
            {toggle('soundEffects')}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('speech.autoReadModeLabel')}</FieldTitle>
              <FieldDescription className="text-xs leading-5">
                {t('speech.autoReadRuleHint')}
                <a className="mx-1 underline underline-offset-4" href="#/settings/audio-display">
                  {t('v4.settingsAudioDisplay')}
                </a>
              </FieldDescription>
            </FieldContent>
            <Choice
              label={t('speech.autoReadModeLabel')}
              value={c.autoRead ? 'auto' : 'manual'}
              onChange={v => change('autoRead', v === 'auto')}
              options={[
                ['manual', t('speech.autoReadManual')],
                ['auto', t('speech.autoReadImmediate')],
              ]}
            />
          </Field>

          {c.autoRead && (
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{t('speech.t064')}</FieldTitle>
              </FieldContent>
              <Choice
                label={t('speech.t064')}
                value={c.readScope || 'question'}
                onChange={v => change('readScope', v)}
                options={[
                  ['question', t('speech.t033')],
                  ['questionOptions', t('speech.t034')],
                  ['questionOptionsAnswer', t('speech.t035')],
                ]}
              />
            </Field>
          )}
        </FieldGroup>
      </FieldSet>
    </Panel>
  );
}

export function RulesGuardCard({
  form,
  c,
  deviceData,
  toggle,
  number,
}: {
  form: UseFormReturn<Rules>;
  c: Rules;
  deviceData: any;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
}) {
  const isMobileFlavor = deviceData?.flavor === 'mobile';
  const missingMonitorPerm =
    !!deviceData?.monitor && !deviceData.monitor.accessibility && !deviceData.monitor.usage;

  return (
    <Panel id="setting-rest" title={t('v4.rulesGuardSection')}>
      <FieldSet className="gap-0">
        <FieldGroup className={FIELD_GROUP_CLASS}>
          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t046')}</FieldTitle>
            </FieldContent>
            {toggle('restEnabled')}
          </Field>
          {c.restEnabled && (
            <>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{t('rules.t121')}</FieldTitle>
                </FieldContent>
                {number('restWatchMinutes', 1, 480)}
              </Field>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{t('rules.t122')}</FieldTitle>
                </FieldContent>
                {number('restMinutes', 1, 120)}
              </Field>
            </>
          )}
          {isMobileFlavor && (
            <Field className="py-3.5">
              <Controller
                name="watchWhitelist"
                control={form.control}
                render={({ field }) => (
                  <WatchWhitelistField
                    title={t('rules.t125')}
                    warning={
                      !!(c.watchWhitelist && c.watchWhitelist.length > 0) && missingMonitorPerm ? (
                        <p className="text-xs leading-5 text-amber-600 dark:text-amber-400">
                          {t('rules.t126')}
                        </p>
                      ) : null
                    }
                    value={field.value || []}
                    onChange={field.onChange}
                  />
                )}
              />
            </Field>
          )}
        </FieldGroup>
      </FieldSet>
    </Panel>
  );
}
