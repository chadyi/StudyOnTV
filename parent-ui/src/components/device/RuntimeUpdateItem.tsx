import { t } from '@/i18n';
import { useEffect, useRef } from 'react';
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
  notes?: string;
  stagedVersion?: string;
  stagedCode?: number;
  checking?: boolean;
  updating?: boolean;
  checkedAt?: number;
  lastError?: string;
  canRollback?: boolean;
  log?: any[];
};

export function notifyUnifiedCheckResult(data: any) {
  const apkHas = Boolean(data?.hasUpdate && data?.latest);
  const rtHas = Boolean(data?.runtime?.hasUpdate && data?.runtime?.latestVersion);
  if (apkHas && rtHas) {
    toast.message(t('device.updateAndRuntimeFound', { p1: data.latest, p2: data.runtime.latestVersion }));
    return;
  }
  if (apkHas) {
    toast.message(
      data.apkReady
        ? t('device.t162', { p1: data.latest })
        : data.autoDownload && data.installState === 'downloading'
          ? t('device.t163', { p1: data.latest })
          : t('device.t164', { p1: data.latest }),
    );
    return;
  }
  if (rtHas) {
    toast.message(t('device.runtimeFound', { p1: data.runtime.latestVersion }));
    return;
  }
  const allLogs = [
    ...(Array.isArray(data?.log) ? data.log : []),
    ...(Array.isArray(data?.runtime?.log) ? data.runtime.log : []),
  ];
  if (allLogs.length && allLogs.every((item: any) => !item.ok)) {
    toast.error(t('device.updateCheckFailed', { p1: allLogs[0]?.message || t('device.t165') }));
  } else {
    toast.success(t('device.t166'));
  }
}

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
  const wasUpdating = useRef(false);

  useEffect(() => {
    const updating = !!runtime?.updating;
    if (wasUpdating.current && !updating) {
      client.invalidateQueries({ queryKey: ['device', sessionId] });
      client.invalidateQueries({ queryKey: ['update', sessionId] });
      if (runtime?.lastError) {
        toast.error(runtime.lastError);
      } else if (runtime?.stagedVersion) {
        toast.success(t('device.runtimeStagedDone', { p1: runtime.stagedVersion }));
      } else if (runtime?.version) {
        toast.success(t('device.runtimeUpdatedDone', { p1: runtime.version }));
        if (runtime.source === 'hot') {
          window.setTimeout(() => window.location.reload(), 900);
        }
      }
    }
    wasUpdating.current = updating;
  }, [
    client,
    sessionId,
    runtime?.updating,
    runtime?.lastError,
    runtime?.stagedVersion,
    runtime?.version,
  ]);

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
  const checking = !!runtime?.checking;
  const desc = runtime?.lastError || (runtime?.hasUpdate && runtime.notes ? runtime.notes : undefined);

  return (
    <>
      <SettingItem title={t('device.apkVersion')}>
        <span className="text-sm tabular-nums text-foreground">v{apkVersion}</span>
      </SettingItem>
      {runtime && (
        <SettingItem
          title={t('device.runtimeVersion')}
          description={desc}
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
              <Button size="sm" disabled={busy || checking} onClick={() => applyRuntime.mutate()}>
                {busy ? <LoaderCircle className="animate-spin" /> : <Download />}
                {busy ? t('device.runtimeUpdating') : t('device.runtimeUpdateNow', { p1: runtime.latestVersion })}
              </Button>
            )}
            {runtime.canRollback && (
              <Button
                size="sm"
                variant="outline"
                disabled={busy || checking || rollbackRuntime.isPending}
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
