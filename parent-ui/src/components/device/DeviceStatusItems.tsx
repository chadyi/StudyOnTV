import { t } from '@/i18n';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Check, ChevronRight } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import { keepAliveSummary } from '@/keepalive';
import { SettingItem } from './DeviceSettingsFrame';

function autostartWarning(status: any): string | undefined {
  if (status.ok || status.pending) return undefined;
  if (!status.known) return t('device.t119');
  return t('device.t120');
}

function monitorWarning(monitor: any): string | undefined {
  if (!monitor?.service) return t('device.t121');
  if (monitor.accessibilityLost) return t('device.t122');
  if (monitor.accessibilityEnabled && !monitor.accessibility) return t('device.t123');
  const missing: string[] = [];
  if (!monitor.overlay) missing.push(t('device.t124'));
  if (!monitor.usage && !monitor.accessibility) missing.push(t('device.t125'));
  return missing.length ? t('device.t126', { p1: missing.join('、') }) : undefined;
}

type Props = {
  sessionId: number;
  deviceData: any;
  onOpenKeepAlive?: () => void;
};

export default function DeviceStatusItems({ sessionId, deviceData, onOpenKeepAlive }: Props) {
  const client = useQueryClient();
  const keepalive = deviceData?.keepalive ? keepAliveSummary(deviceData) : null;

  const enableGuard = useMutation({
    mutationFn: () => api('/api/device/uninstall-guard', 'PUT', {}),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.success(t('device.t127'));
    },
    onError: (error: any) => toast.error(error.message),
  });
  const disableGuard = useMutation({
    mutationFn: () => api('/api/device/uninstall-guard', 'DELETE'),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.success(t('device.t128'));
    },
    onError: (error: any) => toast.error(error.message),
  });
  const launcher = useMutation({
    mutationFn: (hidden: boolean) => api('/api/device/launcher', 'PUT', { hidden }),
    onSuccess: (result: any) => {
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.success(result.launcherHidden ? t('device.t129') : t('device.t130'));
    },
    onError: (error: any) => toast.error(error.message),
  });
  const desktop = useMutation({
    mutationFn: (enabled: boolean) => api('/api/device/desktop', 'PUT', { enabled }),
    onSuccess: (result: any) => {
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.success(
        result.enabled
          ? result.isDefault
            ? t('device.t131')
            : t('device.t132')
          : t('device.t133'),
      );
    },
    onError: (error: any) => toast.error(error.message),
  });
  const chooseDesktop = useMutation({
    mutationFn: () => api('/api/device/desktop/choose', 'POST', {}),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.success(t('device.t134'));
    },
    onError: (error: any) => toast.error(error.message),
  });

  return (
    <>
      {deviceData?.autostart && (
        <SettingItem title={t('device.t135')} description={autostartWarning(deviceData.autostart)}>
          <span
            className={
              deviceData.autostart.ok
                ? 'text-sm text-emerald-600 dark:text-emerald-400'
                : deviceData.autostart.pending
                  ? 'text-sm text-muted-foreground'
                  : 'text-sm text-amber-600 dark:text-amber-400'
            }
          >
            {!deviceData.autostart.known
              ? t('device.t136')
              : deviceData.autostart.ok
                ? t('device.t137')
                : deviceData.autostart.pending
                  ? t('device.t138')
                  : t('device.t139')}
          </span>
        </SettingItem>
      )}
      {onOpenKeepAlive ? (
        <button
          type="button"
          onClick={onOpenKeepAlive}
          className="flex w-full items-center justify-between gap-3 py-3.5 text-left transition-colors active:opacity-70"
        >
          <span className="text-[14.5px] font-normal text-foreground">{t('device.t140')}</span>
          <span className="flex items-center gap-1.5">
            {keepalive && (
              <span
                className={
                  keepalive.level === 'ok'
                    ? 'text-sm text-emerald-600 dark:text-emerald-400'
                    : keepalive.level === 'warn'
                      ? 'text-sm text-amber-600 dark:text-amber-400'
                      : 'text-sm text-muted-foreground'
                }
              >
                {keepalive.text}
              </span>
            )}
            <ChevronRight className="size-4 text-muted-foreground/60" />
          </span>
        </button>
      ) : (
        keepalive && (
          <SettingItem title={t('device.t140')}>
            <span className="text-sm text-muted-foreground">{keepalive.text}</span>
          </SettingItem>
        )
      )}
      {deviceData?.monitor && (
        <SettingItem title={t('device.t141')} description={monitorWarning(deviceData.monitor)} wideControl>
          <div className="flex flex-wrap gap-1.5 sm:justify-end">
            {[
              [t('device.t142'), deviceData.monitor.service],
              [t('device.t124'), deviceData.monitor.overlay],
              [t('device.t143'), deviceData.monitor.usage],
              [t('device.t144'), deviceData.monitor.accessibility],
            ].map(([label, available]: any) => (
              <Badge
                key={label}
                variant="outline"
                className={
                  available
                    ? 'border-transparent bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                    : 'border-transparent bg-amber-500/10 text-amber-700 dark:text-amber-300'
                }
              >
                {available ? <Check /> : null}
                {label}
              </Badge>
            ))}
          </div>
        </SettingItem>
      )}
      {!!deviceData?.monitor?.lastError && (
        <SettingItem title={t('device.t145')} description={deviceData.monitor.lastError}>
          <span className="text-xs text-muted-foreground">{t('device.t146')}</span>
        </SettingItem>
      )}
      <SettingItem title={t('device.t147')}>
        {deviceData?.uninstallProtected ? (
          <Button
            size="sm"
            variant="outline"
            className="border-destructive/40 text-destructive hover:bg-destructive/10"
            onClick={() => {
              if (confirm(t('device.t148'))) disableGuard.mutate();
            }}
          >{t('device.t149')}</Button>
        ) : deviceData?.deviceOwner ? (
          <Button size="sm" variant="outline" disabled={enableGuard.isPending} onClick={() => enableGuard.mutate()}>{t('device.t150')}</Button>
        ) : (
          <span className="text-sm text-muted-foreground">{t('device.t151')}</span>
        )}
      </SettingItem>
      <SettingItem title={t('device.t152')}>
        <Switch
          checked={!!deviceData?.launcherHidden}
          disabled={launcher.isPending || !deviceData}
          onCheckedChange={hidden => {
            if (
              hidden &&
              !confirm(
                t('device.t153'),
              )
            )
              return;
            launcher.mutate(hidden);
          }}
          aria-label={t('device.t152')}
        />
      </SettingItem>
      {/* 默认发的包不带电视桌面，设备会报 supported: false，这时整项隐藏 */}
      {deviceData?.desktop?.supported !== false && (
        <SettingItem
          title={t('device.t154')}
          description={
            deviceData?.desktop?.enabled && !deviceData?.desktop?.isDefault
              ? t('device.desktopStillDefault', { p1: deviceData.desktop.homeLabel || t('device.t155') })
              : undefined
          }
        >
          <div className="flex items-center gap-2">
            {deviceData?.desktop?.enabled && !deviceData?.desktop?.isDefault && (
              <Button size="sm" variant="outline" disabled={chooseDesktop.isPending} onClick={() => chooseDesktop.mutate()}>{t('device.t156')}</Button>
            )}
            <Switch
              checked={!!deviceData?.desktop?.enabled}
              disabled={desktop.isPending || !deviceData}
              onCheckedChange={enabled => {
                if (
                  enabled &&
                  !confirm(t('device.t157'))
                )
                  return;
                if (!enabled && !confirm(t('device.t158')))
                  return;
                desktop.mutate(enabled);
              }}
              aria-label={t('device.t154')}
            />
          </div>
        </SettingItem>
      )}
      <SettingItem title={t('device.t159')}>
        <Button variant="link" className="h-auto p-0 text-sm" asChild>
          <a
            target="_blank"
            rel="noreferrer"
            href={`http://${deviceData?.ip || location.hostname}:${deviceData?.port || 8099}/practice`}
          >{t('device.t160')}</a>
        </Button>
      </SettingItem>
    </>
  );
}
