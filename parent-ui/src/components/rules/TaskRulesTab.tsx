import { useEffect, useState, type ReactNode } from 'react';
import { Controller, type UseFormReturn } from 'react-hook-form';
import { ChevronDown } from 'lucide-react';
import { Collapsible, CollapsibleContent, CollapsibleTrigger } from '@/components/ui/collapsible';
import { Field, FieldContent, FieldDescription, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import { Input } from '@/components/ui/input';
import { Textarea } from '@/components/ui/textarea';
import type { Rules } from '@/schema';
import { Choice, FIELD_GROUP_CLASS, Panel } from './RulePrimitives';

const parseVideoLines = (text: string) =>
  text
    .split('\n')
    .map(s => s.trim())
    .filter(Boolean);

type Props = {
  form: UseFormReturn<Rules>;
  c: Rules;
  supervisionEnabled: boolean;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
};

export default function TaskRulesTab({
  form,
  c,
  supervisionEnabled,
  change,
  toggle,
  number,
}: Props) {
  const [videoText, setVideoText] = useState(() => (c.educationalVideos || []).join('\n'));
  const [videoFocused, setVideoFocused] = useState(false);
  const videosKey = (c.educationalVideos || []).join('\n');
  useEffect(() => {
    if (!videoFocused) setVideoText(videosKey);
  }, [videosKey, videoFocused]);

  const rewardAndQuotaFields = (
    <FieldGroup className={FIELD_GROUP_CLASS}>
      <Field orientation="horizontal" className="items-center justify-between py-3.5">
        <FieldContent>
          <FieldTitle>按题目难度给不同奖励</FieldTitle>
        </FieldContent>
        {toggle('difficultyRewardEnabled')}
      </Field>

      {c.difficultyRewardEnabled ? (
        [1, 2, 3, 4, 5].map(star => (
          <Field key={star} orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{'★'.repeat(star)} 每题奖励（分）</FieldTitle>
            </FieldContent>
            <Input
              className="h-8 w-20 text-center"
              aria-label={star + '星奖励'}
              type="number"
              min={0.1}
              max={120}
              step={0.1}
              {...form.register(`difficultyRewards.${star}`, { valueAsNumber: true })}
            />
          </Field>
        ))
      ) : (
        <Field orientation="horizontal" className="items-center justify-between py-3.5">
          <FieldContent>
            <FieldTitle>过关奖励（分钟）</FieldTitle>
          </FieldContent>
          {number('sessionMinutes', 1, 120)}
        </Field>
      )}

      <Field orientation="horizontal" className="items-center justify-between py-3.5">
        <FieldContent>
          <FieldTitle>每日观看上限</FieldTitle>
        </FieldContent>
        {toggle('dailyLimitEnabled')}
      </Field>
      {c.dailyLimitEnabled && (
        <Field orientation="horizontal" className="items-center justify-between py-3.5">
          <FieldContent>
            <FieldTitle>每天最多看（分钟）</FieldTitle>
          </FieldContent>
          {number('dailyMinutes', 1, 480)}
        </Field>
      )}

      <Field orientation="horizontal" className="items-center justify-between py-3.5">
        <FieldContent>
          <FieldTitle>每日过关次数上限</FieldTitle>
        </FieldContent>
        {toggle('roundsLimitEnabled')}
      </Field>
      {c.roundsLimitEnabled && (
        <Field orientation="horizontal" className="items-center justify-between py-3.5">
          <FieldContent>
            <FieldTitle>每天最多过关（次）</FieldTitle>
          </FieldContent>
          {number('roundsPerDay', 1, 100)}
        </Field>
      )}
    </FieldGroup>
  );

  return (
    <Panel title="答题与奖励">
      <FieldSet className="gap-0">
        <FieldGroup className={FIELD_GROUP_CLASS}>
          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>过关方式</FieldTitle>
            </FieldContent>
            <Controller
              name="playMode"
              control={form.control}
              render={({ field }) => (
                <Choice
                  value={field.value}
                  onChange={field.onChange}
                  label="过关方式"
                  options={[
                    ['round', '答完一组达标'],
                    ['streak', '连续答对 N 题'],
                    ['count', '累计答对 N 题'],
                    ['practice', '自由刷题'],
                  ]}
                />
              )}
            />
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>
                {c.playMode === 'streak'
                  ? '连续答对目标'
                  : c.playMode === 'count'
                    ? '累计答对目标'
                    : '每组题量'}
              </FieldTitle>
            </FieldContent>
            {number('questionsPerRound', 1, 100)}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>先背再测</FieldTitle>
            </FieldContent>
            {toggle('memorizeFirst')}
          </Field>

          {supervisionEnabled && rewardAndQuotaFields}
        </FieldGroup>
      </FieldSet>

      {!supervisionEnabled && (
        <Collapsible className="border-t border-border/60">
          <CollapsibleTrigger
            type="button"
            className="group flex items-center gap-1.5 py-3.5 text-xs text-muted-foreground transition-colors hover:text-foreground"
          >
            <ChevronDown className="size-3.5" />
            时长与奖励规则（切换管控模式后生效）
          </CollapsibleTrigger>
          <CollapsibleContent>{rewardAndQuotaFields}</CollapsibleContent>
        </Collapsible>
      )}

      <Collapsible className="border-t border-border/60">
        <CollapsibleTrigger
          type="button"
          className="group flex items-center gap-1.5 py-3.5 text-xs text-muted-foreground transition-colors hover:text-foreground"
        >
          <ChevronDown className="size-3.5" />
          更多答题与显示设置
        </CollapsibleTrigger>
        <CollapsibleContent>
          <FieldSet className="gap-0">
            <FieldGroup className={FIELD_GROUP_CLASS}>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>学习内容</FieldTitle>
                </FieldContent>
                <Controller
                  name="learningContent"
                  control={form.control}
                  render={({ field }) => (
                    <Choice
                      label="学习内容"
                      value={field.value}
                      onChange={field.onChange}
                      options={[
                        ['quiz', '答题'],
                        ['video', '公益视频'],
                        ['alternate', '视频与答题交替'],
                      ]}
                    />
                  )}
                />
              </Field>

              {c.learningContent !== 'quiz' && (
                <>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>每次视频学习（分）</FieldTitle>
                    </FieldContent>
                    {number('videoMinutes', 1, 30)}
                  </Field>
                  <Field className="py-3.5">
                    <FieldContent>
                      <FieldTitle>公益视频直链</FieldTitle>
                      <FieldDescription className="text-xs leading-5">每行一个 HTTP/HTTPS 地址</FieldDescription>
                    </FieldContent>
                    <Textarea
                      aria-label="公益视频直链"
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

              {supervisionEnabled && (
                <>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>每日免费时长（分）</FieldTitle>
                    </FieldContent>
                    {number('dailyFreeMinutes', 0, 120)}
                  </Field>

                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>开机免费时长（分）</FieldTitle>
                    </FieldContent>
                    {number('bootFreeMinutes', 0, 120)}
                  </Field>
                </>
              )}

              {c.bootFreeMinutes > 0 && (
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>开机免费冷却（分）</FieldTitle>
                  </FieldContent>
                  {number('bootFreeIntervalMinutes', 0, 1440)}
                </Field>
              )}

              {c.playMode === 'round' && (
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>过关正确率（%）</FieldTitle>
                  </FieldContent>
                  <Controller
                    name="passRatio"
                    control={form.control}
                    render={({ field }) => (
                      <Input
                        className="h-8 w-20 text-center"
                        type="number"
                        min={1}
                        max={100}
                        aria-label="过关所需正确率"
                        value={Number.isFinite(field.value) ? Math.round(Number(field.value) * 100) : ''}
                        onChange={e =>
                          field.onChange(e.target.value === '' ? NaN : Number(e.target.value) / 100)
                        }
                      />
                    )}
                  />
                </Field>
              )}

              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>答错看解析停顿（秒）</FieldTitle>
                </FieldContent>
                {number('wrongReviewSeconds', 0, 300)}
              </Field>

              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>答错自动换新题</FieldTitle>
                </FieldContent>
                {toggle('wrongAnswerNext')}
              </Field>

              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>打乱选项顺序</FieldTitle>
                </FieldContent>
                {toggle('shuffleOptions')}
              </Field>

              {supervisionEnabled && (
                <>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>显示剩余时间角标</FieldTitle>
                    </FieldContent>
                    {toggle('showCountdown')}
                  </Field>
                  {c.showCountdown && (
                    <Field orientation="horizontal" className="items-center justify-between py-3.5">
                      <FieldContent>
                        <FieldTitle>角标位置</FieldTitle>
                      </FieldContent>
                      <Controller
                        name="countdownPosition"
                        control={form.control}
                        render={({ field }) => (
                          <Choice
                            label="倒计时角标位置"
                            value={field.value}
                            onChange={field.onChange}
                            options={[
                              ['top-right', '右上角'],
                              ['top-left', '左上角'],
                              ['bottom-right', '右下角'],
                              ['bottom-left', '左下角'],
                            ]}
                          />
                        )}
                      />
                    </Field>
                  )}
                </>
              )}

              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>学习页字号（%）</FieldTitle>
                </FieldContent>
                {number('fontScale', 75, 200)}
              </Field>
            </FieldGroup>
          </FieldSet>
        </CollapsibleContent>
      </Collapsible>
    </Panel>
  );
}
