import { t } from '@/i18n';
import { useEffect, useState, type ReactNode } from 'react';
import { Controller, type UseFormReturn } from 'react-hook-form';
import { ChevronDown } from 'lucide-react';
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible';
import { Field, FieldContent, FieldDescription, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import { Textarea } from '@/components/ui/textarea';
import type { Rules } from '@/schema';
import { Choice, FIELD_GROUP_CLASS, NumberValueButton, Panel } from './RulePrimitives';

const parseVideoLines = (text: string) =>
  text
    .split('\n')
    .map(s => s.trim())
    .filter(Boolean);

type SectionProps = {
  id?: string;
  form: UseFormReturn<Rules>;
  c: Rules;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
};

export function AdvancedQuizSection({ id, form, c, change, toggle, number }: SectionProps) {
  return (
    <Panel id={id} title={t('v4.advancedQuizRules')}>
      <FieldSet className="gap-0">
        <FieldGroup className={FIELD_GROUP_CLASS}>
          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t085')}</FieldTitle>
            </FieldContent>
            <Controller
              name="playMode"
              control={form.control}
              render={({ field }) => (
                <Choice
                  value={field.value}
                  onChange={field.onChange}
                  label={t('rules.t085')}
                  options={[
                    ['round', t('rules.t086')],
                    ['streak', t('rules.t087')],
                    ['count', t('rules.t088')],
                    ['practice', t('rules.t089')],
                  ]}
                />
              )}
            />
          </Field>

          {c.playMode === 'round' && (
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{t('rules.t105')}</FieldTitle>
              </FieldContent>
              <Controller
                name="passRatio"
                control={form.control}
                render={({ field }) => (
                  <NumberValueButton
                    label={t('rules.t106')}
                    value={Number.isFinite(field.value) ? Math.round(Number(field.value) * 100) : 60}
                    min={1}
                    max={100}
                    unit="%"
                    presets={[60, 70, 80, 90, 100]}
                    onChange={v => field.onChange(v / 100)}
                  />
                )}
              />
            </Field>
          )}

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t052')}</FieldTitle>
            </FieldContent>
            {toggle('difficultyRewardEnabled')}
          </Field>

          {c.difficultyRewardEnabled &&
            [1, 2, 3, 4, 5].map(star => (
              <Field key={star} orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>
                    {'★'.repeat(star)} {t('rules.t079')}
                  </FieldTitle>
                </FieldContent>
                <NumberValueButton
                  label={star + t('rules.t080')}
                  value={Number((c.difficultyRewards as any)?.[star]) || 1}
                  min={0.1}
                  max={120}
                  step={0.1}
                  unit={t('common.t024')}
                  presets={[0.5, 1, 2, 3, 5, 10]}
                  onChange={v => change(`difficultyRewards.${star}`, v)}
                />
              </Field>
            ))}

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t102')}</FieldTitle>
            </FieldContent>
            {number('dailyFreeMinutes', 0, 120)}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t103')}</FieldTitle>
            </FieldContent>
            {number('bootFreeMinutes', 0, 120)}
          </Field>

          {c.bootFreeMinutes > 0 && (
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>{t('rules.t104')}</FieldTitle>
              </FieldContent>
              {number('bootFreeIntervalMinutes', 0, 1440)}
            </Field>
          )}

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t107')}</FieldTitle>
            </FieldContent>
            {number('wrongReviewSeconds', 0, 300)}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t108')}</FieldTitle>
            </FieldContent>
            {toggle('wrongAnswerNext')}
          </Field>
        </FieldGroup>
      </FieldSet>
    </Panel>
  );
}

export function AdvancedRareSection({
  id,
  open,
  onOpenChange,
  form,
  c,
  change,
  toggle,
  number,
}: SectionProps & { open: boolean; onOpenChange: (open: boolean) => void }) {
  const [videoText, setVideoText] = useState(() => (c.educationalVideos || []).join('\n'));
  const [videoFocused, setVideoFocused] = useState(false);
  const videosKey = (c.educationalVideos || []).join('\n');
  useEffect(() => {
    if (!videoFocused) setVideoText(videosKey);
  }, [videosKey, videoFocused]);

  return (
    <section
      id={id}
      className="scroll-mt-20 overflow-hidden rounded-2xl bg-card dark:border dark:border-border"
    >
      <Collapsible open={open} onOpenChange={onOpenChange}>
        <CollapsibleTrigger
          type="button"
          className="flex w-full items-center justify-between gap-3 px-4 py-3.5 text-left text-sm font-medium text-foreground transition-colors hover:bg-accent/40 sm:px-5"
        >
          <span>{t('v4.advancedRare')}</span>
          <ChevronDown
            className={`size-4 shrink-0 text-muted-foreground transition-transform ${open ? 'rotate-180' : ''}`}
          />
        </CollapsibleTrigger>
        <CollapsibleContent className="border-t border-border/60 px-4 py-1 sm:px-5">
          <FieldSet className="gap-0">
            <FieldGroup className={FIELD_GROUP_CLASS}>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{t('rules.t095')}</FieldTitle>
                </FieldContent>
                <Controller
                  name="learningContent"
                  control={form.control}
                  render={({ field }) => (
                    <Choice
                      label={t('rules.t095')}
                      value={field.value}
                      onChange={field.onChange}
                      options={[
                        ['quiz', t('rules.t096')],
                        ['video', t('rules.t097')],
                        ['alternate', t('rules.t098')],
                      ]}
                    />
                  )}
                />
              </Field>

              {c.learningContent !== 'quiz' && (
                <>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>{t('rules.t099')}</FieldTitle>
                    </FieldContent>
                    {number('videoMinutes', 1, 30)}
                  </Field>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>{t('rules.t138')}</FieldTitle>
                    </FieldContent>
                    <Controller
                      name="videoPlayOrder"
                      control={form.control}
                      render={({ field }) => (
                        <Choice
                          label={t('rules.t138')}
                          value={field.value}
                          onChange={field.onChange}
                          options={[
                            ['sequence', t('rules.t139')],
                            ['random', t('rules.t140')],
                          ]}
                        />
                      )}
                    />
                  </Field>
                  <Field className="py-3.5">
                    <FieldContent>
                      <FieldTitle>{t('rules.t100')}</FieldTitle>
                      <FieldDescription className="text-xs leading-5">{t('rules.t101')}</FieldDescription>
                    </FieldContent>
                    <Textarea
                      aria-label={t('rules.t100')}
                      rows={4}
                      value={videoText}
                      onFocus={() => setVideoFocused(true)}
                      onChange={e => {
                        const raw = e.target.value;
                        setVideoText(raw);
                        change('educationalVideos', parseVideoLines(raw));
                      }}
                      onBlur={e => {
                        setVideoFocused(false);
                        setVideoText(parseVideoLines(e.target.value).join('\n'));
                      }}
                    />
                  </Field>
                </>
              )}

              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{t('rules.t025')}</FieldTitle>
                </FieldContent>
                {toggle('memorizeFirst')}
              </Field>
            </FieldGroup>
          </FieldSet>
        </CollapsibleContent>
      </Collapsible>
    </section>
  );
}
