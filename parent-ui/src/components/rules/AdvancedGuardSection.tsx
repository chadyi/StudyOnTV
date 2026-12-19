import { t } from '@/i18n';
import type { ReactNode } from 'react';
import { Controller, type UseFormReturn } from 'react-hook-form';
import { Field, FieldContent, FieldGroup, FieldSet, FieldTitle } from '@/components/ui/field';
import { zoneOptions, type Rules } from '@/schema';
import TimePoints from '@/TimePoints';
import WatchWhitelistField from '@/WatchWhitelistField';
import WeekSchedule from '@/WeekSchedule';
import { Choice, FIELD_GROUP_CLASS, Panel } from './RulePrimitives';

type ScheduleProps = {
  id?: string;
  form: UseFormReturn<Rules>;
  c: Rules;
  change: (key: any, value: any) => void;
  toggle: (key: any) => ReactNode;
};

export function AdvancedScheduleSection({ id, form, c, change, toggle }: ScheduleProps) {
  return (
    <Panel id={id} title={t('v4.advancedSchedule')}>
      <FieldSet className="gap-0">
        <FieldGroup className={FIELD_GROUP_CLASS}>
          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t050')}</FieldTitle>
            </FieldContent>
            {toggle('allDay')}
          </Field>
          {!c.allDay && (
            <>
              <Field orientation="horizontal" className="items-center justify-between py-3.5">
                <FieldContent>
                  <FieldTitle>{t('rules.t117')}</FieldTitle>
                </FieldContent>
                <Controller
                  control={form.control}
                  name="scheduleMode"
                  render={({ field }) => (
                    <Choice
                      label={t('rules.t118')}
                      value={field.value || 'allow'}
                      onChange={v => field.onChange(v)}
                      options={[
                        ['allow', t('rules.t119')],
                        ['control', t('rules.t120')],
                      ]}
                    />
                  )}
                />
              </Field>
              <div className="border-t border-border/60 py-3.5">
                <WeekSchedule
                  value={c.weekSlots}
                  onChange={v => change('weekSlots', v)}
                  holidayMode={c.holidayMode || 'sunday'}
                  onHolidayMode={v => change('holidayMode', v)}
                  scheduleMode={c.scheduleMode || 'allow'}
                />
              </div>
            </>
          )}
        </FieldGroup>
        <div className="border-t border-border/60 py-3.5">
          <TimePoints
            points={c.timePoints}
            exempt={c.exemptWindows}
            onPoints={v => change('timePoints', v)}
            onExempt={v => change('exemptWindows', v)}
          />
        </div>
      </FieldSet>
    </Panel>
  );
}

export function AdvancedAppGuardSection({
  id,
  form,
  c,
  deviceData,
  change,
  toggle,
}: ScheduleProps & { deviceData: any }) {
  // Radix 的 SelectItem 不接受空字符串，所以「跟随设备」在控件里用 device 代替
  const zoneChoices = zoneOptions.map(([value, label]) => [value || 'device', label] as [string, string]);
  const missingMonitorPerm =
    !!deviceData?.monitor && !deviceData.monitor.accessibility && !deviceData.monitor.usage;

  return (
    <Panel id={id} title={t('v4.advancedAppGuard')}>
      <FieldSet className="gap-0">
        <FieldGroup className={FIELD_GROUP_CLASS}>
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

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.appAccessLabel')}</FieldTitle>
            </FieldContent>
            <Controller
              control={form.control}
              name="appAccessMode"
              render={({ field }) => (
                <Choice
                  label={t('rules.appAccessLabel')}
                  value={field.value || 'none'}
                  onChange={v => field.onChange(v)}
                  options={[
                    ['none', t('rules.appAccessNone')],
                    ['blacklist', t('rules.appAccessBlacklist')],
                    ['allowlist', t('rules.appAccessAllowlist')],
                  ]}
                />
              )}
            />
          </Field>

          {c.appAccessMode && c.appAccessMode !== 'none' && (
            <Field className="py-3.5">
              <Controller
                name="restrictedApps"
                control={form.control}
                render={({ field }) => (
                  <WatchWhitelistField
                    title={
                      c.appAccessMode === 'allowlist'
                        ? t('rules.appAccessAllowlistTitle')
                        : t('rules.appAccessBlacklistTitle')
                    }
                    warning={
                      <div className="space-y-1">
                        <p className="text-xs leading-5 text-muted-foreground">
                          {c.appAccessMode === 'allowlist'
                            ? t('rules.appAccessAllowlistHint')
                            : t('rules.appAccessBlacklistHint')}
                        </p>
                        {!!(c.restrictedApps && c.restrictedApps.length > 0) && missingMonitorPerm && (
                          <p className="text-xs leading-5 text-amber-600 dark:text-amber-400">
                            {t('rules.t126')}
                          </p>
                        )}
                      </div>
                    }
                    value={field.value || []}
                    onChange={field.onChange}
                  />
                )}
              />
            </Field>
          )}

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t123')}</FieldTitle>
            </FieldContent>
            {toggle('blockSettingsDuringControl')}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t124')}</FieldTitle>
            </FieldContent>
            {toggle('allowQuizUnlock')}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t047')}</FieldTitle>
            </FieldContent>
            {toggle('trafficAssistEnabled')}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t048')}</FieldTitle>
            </FieldContent>
            {toggle('backgroundAnchorEnabled')}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t128')}</FieldTitle>
            </FieldContent>
            {toggle('forceFullscreenGate')}
          </Field>

          <Field orientation="horizontal" className="items-center justify-between py-3.5">
            <FieldContent>
              <FieldTitle>{t('rules.t129')}</FieldTitle>
            </FieldContent>
            <Choice
              value={c.timezone || 'device'}
              onChange={v => change('timezone', v === 'device' ? '' : v)}
              options={zoneChoices}
              label={t('rules.t129')}
            />
          </Field>
        </FieldGroup>
      </FieldSet>
    </Panel>
  );
}
