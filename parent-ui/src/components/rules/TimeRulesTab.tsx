import type { ReactNode } from 'react';
import { Controller, type UseFormReturn } from 'react-hook-form';
import { ChevronDown, Clock3 } from 'lucide-react';
import { Alert, AlertDescription } from '@/components/ui/alert';
import { Button } from '@/components/ui/button';
import { Field, FieldContent, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import { zoneOptions, type Rules } from '@/schema';
import TimePoints from '@/TimePoints';
import WatchWhitelistField from '@/WatchWhitelistField';
import WeekSchedule from '@/WeekSchedule';
import { Choice, FIELD_GROUP_CLASS, Panel } from './RulePrimitives';

type Props = {
  form: UseFormReturn<Rules>;
  c: Rules;
  supervisionEnabled: boolean;
  deviceData: any;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
  number: (key: any, min: number, max: number) => ReactNode;
};

export default function TimeRulesTab({
  form,
  c,
  supervisionEnabled,
  deviceData,
  change,
  toggle,
  number,
}: Props) {
  // Radix 的 SelectItem 不接受空字符串，所以「跟随设备」在控件里用 device 代替
  const zoneChoices = zoneOptions.map(([value, label]) => [value || 'device', label] as [string, string]);

  return (
    <>
      {!supervisionEnabled && (
        <Alert>
          <Clock3 />
          <AlertDescription className="flex flex-wrap items-center gap-3">
            <span>当前为「只学习，不锁屏」模式，不会限制看电视或平板。如需限制观看时长，请切换到管控模式。</span>
            <Button
              type="button"
              size="sm"
              variant="outline"
              className="ms-auto"
              onClick={() => change('supervisionEnabled', true)}
            >
              切换为先答题再看电视
            </Button>
          </AlertDescription>
        </Alert>
      )}
      <div className={supervisionEnabled ? 'space-y-5' : 'space-y-5 opacity-65'}>
        <Panel title="观看时段与防绕过">
          <FieldSet className="gap-0">
            <FieldGroup className={FIELD_GROUP_CLASS}>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>全天管控</FieldTitle>
                </FieldContent>
                {toggle('allDay')}
              </Field>
              {!c.allDay && (
                <>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>未选时段处理</FieldTitle>
                    </FieldContent>
                    <Controller
                      control={form.control}
                      name="scheduleMode"
                      render={({ field }) => (
                        <Choice
                          label="未选中时段怎么处理"
                          value={field.value || 'allow'}
                          onChange={v => field.onChange(v)}
                          options={[
                            ['allow', '未选时段锁屏'],
                            ['control', '未选时段自由看'],
                          ]}
                        />
                      )}
                    />
                  </Field>
                  <WeekSchedule
                    value={c.weekSlots}
                    onChange={v => change('weekSlots', v)}
                    holidayMode={c.holidayMode || 'sunday'}
                    onHolidayMode={v => change('holidayMode', v)}
                    scheduleMode={c.scheduleMode || 'allow'}
                  />
                </>
              )}
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>连续看太久强制休息</FieldTitle>
                </FieldContent>
                {toggle('restEnabled')}
              </Field>
              {c.restEnabled && (
                <>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>连续观看</FieldTitle>
                    </FieldContent>
                    {number('restWatchMinutes', 1, 480)}
                  </Field>
                  <Field orientation="horizontal" className="items-center justify-between py-3.5">
                    <FieldContent>
                      <FieldTitle>强制休息</FieldTitle>
                    </FieldContent>
                    {number('restMinutes', 1, 120)}
                  </Field>
                </>
              )}
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>防孩子进系统设置</FieldTitle>
                </FieldContent>
                {toggle('blockSettingsDuringControl')}
              </Field>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>锁屏页支持密码解锁</FieldTitle>
                </FieldContent>
                {toggle('allowQuizUnlock')}
              </Field>
              <Field className="py-3.5">
                <Controller
                  name="watchWhitelist"
                  control={form.control}
                  render={({ field }) => (
                    <WatchWhitelistField
                      title="不计时的应用"
                      warning={
                        !!(c.watchWhitelist && c.watchWhitelist.length > 0) &&
                        deviceData?.monitor &&
                        !deviceData.monitor.accessibility &&
                        !deviceData.monitor.usage ? (
                          <p className="text-xs leading-5 text-amber-600 dark:text-amber-400">
                            请到「设置 → 设备」开启使用情况访问或无障碍服务，白名单才会生效。
                          </p>
                        ) : null
                      }
                      value={field.value || []}
                      onChange={field.onChange}
                    />
                  )}
                />
              </Field>
            </FieldGroup>
            <details className="group border-t border-border/60">
              <summary className="flex cursor-pointer list-none items-center gap-1.5 py-3.5 text-xs text-muted-foreground transition-colors hover:text-foreground [&::-webkit-details-marker]:hidden">
                <ChevronDown className="size-3.5" />
                高级兼容设置
              </summary>
              <FieldGroup className={FIELD_GROUP_CLASS}>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>结合网速判断是否在看视频</FieldTitle>
                  </FieldContent>
                  {toggle('trafficAssistEnabled')}
                </Field>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>后台防休眠保活</FieldTitle>
                  </FieldContent>
                  {toggle('backgroundAnchorEnabled')}
                </Field>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>强制全屏弹题</FieldTitle>
                  </FieldContent>
                  {toggle('forceFullscreenGate')}
                </Field>
                <Field orientation="horizontal" className="items-center justify-between py-3.5">
                  <FieldContent>
                    <FieldTitle>设备时区</FieldTitle>
                  </FieldContent>
                  <Choice
                    value={c.timezone || 'device'}
                    onChange={v => change('timezone', v === 'device' ? '' : v)}
                    options={zoneChoices}
                    label="设备时区"
                  />
                </Field>
              </FieldGroup>
            </details>
          </FieldSet>
        </Panel>
        <Panel title="网课与免打扰时段">
          <TimePoints
            points={c.timePoints}
            exempt={c.exemptWindows}
            onPoints={v => change('timePoints', v)}
            onExempt={v => change('exemptWindows', v)}
          />
        </Panel>
      </div>
    </>
  );
}
