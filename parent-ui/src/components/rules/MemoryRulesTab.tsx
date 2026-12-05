import type { ReactNode } from 'react';
import { Controller, type UseFormReturn } from 'react-hook-form';
import { ClearExtraPoolButton } from '@/components/ClearExtraPoolButton';
import { Field, FieldContent, FieldDescription, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import type { Rules } from '@/schema';
import { Choice, FIELD_GROUP_CLASS, Panel } from './RulePrimitives';

type Props = {
  form: UseFormReturn<Rules>;
  c: Rules;
  state: any;
  sessionId: number;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
};

export default function MemoryRulesTab({
  form,
  c,
  state,
  sessionId,
  toggle,
  number,
}: Props) {
  return (
    <>
      <Panel title="自动复习与错题加练">
        <FieldSet className="gap-0">
          <FieldGroup className={FIELD_GROUP_CLASS}>
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>到点自动复习旧题</FieldTitle>
              </FieldContent>
              {toggle('spacedRepetitionEnabled')}
            </Field>
            {c.spacedRepetitionEnabled && (
              <>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>自动复习范围</FieldTitle>
                  </FieldContent>
                  <Controller
                    name="spacedScope"
                    control={form.control}
                    render={({ field }) => (
                      <Choice
                        label="哪些题需要自动复习"
                        value={field.value || 'all'}
                        onChange={field.onChange}
                        options={[
                          ['all', '全部题目'],
                          ['wrong_only', '仅错题'],
                        ]}
                      />
                    )}
                  />
                </Field>
                <Field className="py-3">
                  <FieldDescription className="text-xs">
                    已进入复习 {state?.repetition?.studied || 0} 题 · 今日到期 {state?.repetition?.due || 0} 题
                  </FieldDescription>
                </Field>
              </>
            )}
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>答错自动加练</FieldTitle>
              </FieldContent>
              {toggle('extraEnabled')}
            </Field>
            {c.extraEnabled && (
              <>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>每累计答错（题）</FieldTitle>
                  </FieldContent>
                  {number('wrongThreshold', 1, 100)}
                </Field>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>自动多加练（题）</FieldTitle>
                  </FieldContent>
                  {number('extraQuestions', 1, 100)}
                </Field>
              </>
            )}
            <Field orientation="horizontal" className="items-center justify-between py-3.5">
              <FieldContent>
                <FieldTitle>待完成加练</FieldTitle>
                <FieldDescription className="text-xs">
                  当前 {Number(state?.learning?.extraPool) || 0} 题
                </FieldDescription>
              </FieldContent>
              <ClearExtraPoolButton sessionId={sessionId} count={Number(state?.learning?.extraPool) || 0} />
            </Field>
          </FieldGroup>
        </FieldSet>
      </Panel>
      <p className="px-1 text-xs leading-5 text-muted-foreground">
        题目朗读设置请前往
        <a className="mx-1 underline underline-offset-4" href="#/settings/speech">
          设置 → 朗读
        </a>
      </p>
    </>
  );
}
