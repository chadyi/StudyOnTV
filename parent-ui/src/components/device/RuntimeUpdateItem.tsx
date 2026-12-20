import { t } from '@/i18n';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Download, LoaderCircle, RotateCcw } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { SettingItem } from './DeviceSettingsFrame';

export type RuntimeInfo = {
  version?: string;
  code?: number;
  source?: 'builtin' | 'hot';
  builtinVersion?: string;
  hasUpdate?: boolean;
  latestVersion?: string;
  latestCode?: number;
  stagedVersion?: string;
  stagedCode?: number;
  checking?: boolean;
  updating?: boolean;
  lastError?: string;
  canRollback?: boolean;
};

export default function RuntimeUpdateItem({
  sessionId,
  apkVersion,
  runtime,
}: {
  sessionId: number;
  apkVersion: string;
  runtime?: RuntimeInfo;
}) {
  const client = useQueryClient();

  const applyRuntime = useMutation({
    mutationFn: () => api('/api/runtime/update', 'POST', {}),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['update', sessionId] });
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.message(t('device.runtimeUpdateStarted'));
    },
    onError: (error: any) => toast.error(error?.message || t('device.t171')),
  });

  const rollbackRuntime = useMutation({
    mutationFn: () => api('/api/runtime/rollback', 'POST', {}),
    onSuccess: () => {
      client.invalidateQueries({ queryKey: ['update', sessionId] });
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      toast.success(t('device.runtimeRollbackDone'));
    },
    onError: (error: any) => toast.error(error?.message || t('device.t171')),
  });

  const runtimeVer = runtime?.version || '-';
  const isHot = runtime?.source === 'hot';
  const busy = !!runtime?.updating || applyRuntime.isPending;

  return (
    <>
      <SettingItem title={t('device.apkVersion')}>
        <span className="text-sm tabular-nums text-foreground">v{apkVersion}</span>
      </SettingItem>
      {runtime && (
        <SettingItem
          title={t('device.runtimeVersion')}
          description={runtime.lastError || undefined}
          wideControl={!!(runtime.hasUpdate || runtime.canRollback)}
        >
          <div className="flex flex-wrap items-center justify-end gap-2">
            <span className="text-sm tabular-nums text-foreground">v{runtimeVer}</span>
            <Badge variant={isHot ? 'outline' : 'secondary'}>
              {isHot ? t('device.runtimeHot') : t('device.runtimeBuiltin')}
            </Badge>
            {runtime.stagedVersion && (
              <Badge variant="outline">{t('device.runtimeStaged', { p1: runtime.stagedVersion })}</Badge>
            )}
            {runtime.hasUpdate && runtime.latestVersion && (
              <Button size="sm" disabled={busy} onClick={() => applyRuntime.mutate()}>
                {busy ? <LoaderCircle className="animate-spin" /> : <Download />}
                {busy ? t('device.runtimeUpdating') : t('device.runtimeUpdateNow', { p1: runtime.latestVersion })}
              </Button>
            )}
            {runtime.canRollback && (
              <Button
                size="sm"
                variant="outline"
                disabled={busy || rollbackRuntime.isPending}
                onClick={() => rollbackRuntime.mutate()}
              >
                <RotateCcw />
                {t('device.runtimeRollback')}
              </Button>
            )}
          </div>
        </SettingItem>
      )}
    </>
  );
}
