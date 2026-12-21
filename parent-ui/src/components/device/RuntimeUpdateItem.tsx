import { t } from '@/i18n';
import { useEffect, useRef } from 'react';
import { useMutation, useQueryClient } from '@tanstack/react-query';
import { Download, LoaderCircle } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Button } from '@/components/ui/button';
import { SettingsRow } from '@/components/settings/SettingsGroup';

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
  runtime,
}: {
  sessionId: number;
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

  const busy = !!runtime?.updating || applyRuntime.isPending;
  const hasUpdate = !!runtime?.hasUpdate && !!runtime.latestVersion;
  // 只有有新版本、正在更新或更新失败时才占一行，平时版本号已在上面展示
  if (!runtime || (!hasUpdate && !busy && !runtime.lastError)) return null;

  return (
    <SettingsRow title={t('device.runtimeVersion')} hint={runtime.lastError || (hasUpdate && runtime.notes ? runtime.notes : undefined)}>
      <span className="text-sm tabular-nums text-muted-foreground">v{runtime.version || '-'}</span>
      {hasUpdate && (
        <Button size="sm" disabled={busy || !!runtime.checking} onClick={() => applyRuntime.mutate()}>
          {busy ? <LoaderCircle className="animate-spin" /> : <Download />}
          {busy ? t('device.runtimeUpdating') : t('device.runtimeUpdateNow', { p1: runtime.latestVersion })}
        </Button>
      )}
    </SettingsRow>
  );
}