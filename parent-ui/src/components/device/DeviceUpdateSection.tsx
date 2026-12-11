import { t, useI18n } from '@/i18n';
import { useEffect, useRef, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Check, LoaderCircle } from 'lucide-react';
import { toast } from 'sonner';
import { api } from '@/api';
import { Badge } from '@/components/ui/badge';
import { Button } from '@/components/ui/button';
import { Switch } from '@/components/ui/switch';
import RuntimeUpdateItem, { notifyUnifiedCheckResult, type RuntimeInfo } from './RuntimeUpdateItem';
import { ListRow } from '@/components/ui/list';
import DeviceAdbInstallFallback from './DeviceAdbInstallFallback';

const formatTime = (value: number) => (value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '');
const formatShortTime = (value: number) => {
  if (!value) return '';
  const d = new Date(value);
  const pad = (n: number) => String(n).padStart(2, '0');
  const now = new Date();
  const md = `${pad(d.getMonth() + 1)}/${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
  return d.getFullYear() === now.getFullYear() ? md : `${d.getFullYear()}/${md}`;
};
const formatCheckedLabel = (prefix: string, value: number) => {
  const short = formatShortTime(value);
  if (!short) return '';
  return prefix.endsWith(':') ? `${prefix} ${short}` : `${prefix}${short}`;
};

type UpdateInfo = {
  hasUpdate?: boolean;
  latest?: string;
  url?: string;
  notes?: string;
  checking?: boolean;
  checkedAt?: number;
  logAt?: number;
  log?: any[];
  installError?: string;
  installState?: 'idle' | 'downloading' | 'installing' | 'error';
  installProgress?: number;
  installMessage?: string;
  deviceUpdatePrompt?: boolean;
  apkReady?: boolean;
  downloadedVersion?: string;
  silentCapability?: 'device_owner' | 'self_update' | 'confirm';
  runtime?: RuntimeInfo;
};

/** 版本与更新：一行版本号加检查更新；进度、报错与提醒开关只在需要时出现。作为行集合嵌入「更新与关于」分组。 */
export default function DeviceUpdateSection({ sessionId, deviceData, onSaveState }: {
  sessionId: number;
  deviceData: any;
  onSaveState?: (saving: boolean) => void;
}) {
  const client = useQueryClient();
  const { locale } = useI18n();
  const [polling, setPolling] = useState(false);
  const pollTimer = useRef<number | null>(null);
  useEffect(() => () => { if (pollTimer.current !== null) window.clearTimeout(pollTimer.current); }, []);

  const localOnly = !!deviceData?.localOnly;
  const update = useQuery({
    queryKey: ['update', sessionId],
    queryFn: () => api('/api/update'),
    enabled: !!deviceData && !localOnly,
    refetchInterval: query => {
      const data = query.state.data as any;
      if (data?.installState === 'downloading' || data?.installState === 'installing' || data?.runtime?.updating || data?.runtime?.checking) return 1500;
      return polling ? 2000 : false;
    },
  });

  useEffect(() => {
    if (polling && update.data && !update.data.checking && !update.data.runtime?.checking) {
      setPolling(false);
      notifyUnifiedCheckResult(update.data);
    }
  }, [polling, update.data?.checking, update.data?.hasUpdate, update.data?.runtime?.checking, update.data?.runtime?.hasUpdate]);

  const check = useMutation({
    mutationFn: () => api('/api/update/check', 'POST', {}),
    onSuccess: result => {
      client.setQueryData(['update', sessionId], result);
      setPolling(true);
      toast.message(t('device.t167'));
      if (pollTimer.current !== null) window.clearTimeout(pollTimer.current);
      pollTimer.current = window.setTimeout(() => { pollTimer.current = null; setPolling(false); }, 70000);
    },
    onError: (error: any) => toast.error(error.message),
  });

  const installUpdate = useMutation({
    mutationFn: () => api('/api/update/install', 'POST', {}),
    onSuccess: (result: any) => {
      client.setQueryData(['update', sessionId], result);
      client.invalidateQueries({ queryKey: ['update', sessionId] });
      const cap = result?.silentCapability ?? update.data?.silentCapability;
      const silent = cap === 'device_owner' || cap === 'self_update';
      if (result?.installState === 'installing' || update.data?.apkReady) toast.message(silent ? t('device.t168') : t('device.t169'));
      else toast.message(t('device.t170'));
    },
    onError: (error: any) => toast.error(error?.message || t('device.t171')),
  });

  const cancelInstall = useMutation({
    mutationFn: () => api('/api/update/cancel', 'POST', {}),
    onSuccess: (result: any) => {
      client.setQueryData(['update', sessionId], result);
      client.invalidateQueries({ queryKey: ['update', sessionId] });
      toast.message(t('device.cancelInstallDone'));
    },
    onError: (error: any) => toast.error(error?.message || t('device.t171')),
  });

  const promptSetting = useMutation({
    mutationFn: (deviceUpdatePrompt: boolean) => api('/api/update', 'PUT', { deviceUpdatePrompt }),
    onSuccess: (result: any, deviceUpdatePrompt) => {
      client.setQueryData(['update', sessionId], (old: any) =>
        result && typeof result === 'object' ? { ...old, ...result } : old ? { ...old, deviceUpdatePrompt } : result,
      );
      client.invalidateQueries({ queryKey: ['update', sessionId] });
    },
    onError: (error: any) => toast.error(error?.message || t('device.t174')),
  });
  useEffect(() => onSaveState?.(promptSetting.isPending), [promptSetting.isPending]);

  const info = update.data as UpdateInfo | undefined;
  const checkedAt = Math.max(info?.logAt || info?.checkedAt || 0, info?.runtime?.checkedAt || 0);
  const checkingNow = Boolean(polling || info?.checking || info?.runtime?.checking);
  const installState = info?.installState;
  const progress = Math.min(100, Math.max(0, Math.round(Number(info?.installProgress) || 0)));
  const installingNow = installState === 'downloading' || installState === 'installing';
  const silent = info?.silentCapability === 'device_owner' || info?.silentCapability === 'self_update';
  const apkReady = Boolean(info?.hasUpdate && info?.apkReady);
  const readyVersion = String(info?.downloadedVersion || info?.latest || '');
  const runtimeLogs = Array.isArray(info?.runtime?.log) ? (info!.runtime!.log as any[]) : [];
  const failedRuntimeLogs = runtimeLogs.length > 0 && runtimeLogs.every(item => item && !item.ok) ? runtimeLogs : [];
  const failedSources = [...((info?.log || []) as any[]), ...failedRuntimeLogs].filter(
    item => item && !item.ok && !String(item.message || '').includes(t('device.t175')),
  );
  const notes = info?.hasUpdate ? String(info.notes || '').replace(/\[force\]/gi, '').trim() : '';
  const fallbackDownloadUrl = locale.startsWith('zh')
    ? (deviceData?.flavor === 'mobile' ? 'https://www.pgyer.com/StudyOnTVMobile' : 'https://www.pgyer.com/StudyOnTVTV')
    : 'https://github.com/chadyi/StudyOnTV/releases/latest';
  const manualDownloadUrl = (info?.url && /^https?:\/\//i.test(info.url) ? info.url : '') || fallbackDownloadUrl;
  const runtime: RuntimeInfo | undefined = info?.runtime || (deviceData?.runtimeVersion ? { version: deviceData.runtimeVersion, code: deviceData.runtimeCode, source: deviceData.runtimeSource } : undefined);

  const installLabel =
    installState === 'downloading'
      ? t('device.t185', { p1: progress })
      : installState === 'installing'
        ? silent ? t('device.t186') : t('device.t187')
        : installState === 'error'
          ? t('device.t188')
          : apkReady ? t('common.t022') : t('device.t189');

  return (
    <>
      <div id="setting-update" className="scroll-mt-20 py-3">
        <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-2">
          <span className="text-[15px] font-medium leading-6 text-foreground">{t('v4.aboutVersion')}</span>
          {!localOnly && (
            <div className="ms-auto flex flex-wrap items-center justify-end gap-2">
              {checkedAt > 0 && (
                <span className="text-xs tabular-nums text-muted-foreground" title={`${t('device.t183')}${formatTime(checkedAt)}`}>
                  {formatCheckedLabel(t('device.t183'), checkedAt)}
                </span>
              )}
              <Button variant="outline" size="sm" disabled={check.isPending || checkingNow || installingNow || !!info?.runtime?.updating} onClick={() => check.mutate()}>
                {checkingNow && <LoaderCircle className="animate-spin" />}
                {checkingNow ? t('device.t190') : t('device.t191')}
              </Button>
            </div>
          )}
        </div>
        <div className="mt-1.5 flex flex-wrap items-center gap-x-4 gap-y-1 text-[13px] leading-5 tabular-nums text-muted-foreground">
          <span>
            {t('device.appVersion')} <span className="font-medium text-foreground">v{deviceData?.version || '-'}</span>
          </span>
          {runtime?.version && (
            <span>
              {t('device.runtimeVersion')} <span className="font-medium text-foreground">v{runtime.version}</span>
            </span>
          )}
          {runtime?.stagedVersion && (
            <span>{t('device.runtimeStaged', { p1: runtime.stagedVersion })}</span>
          )}
        </div>
      </div>

      {!localOnly && info?.hasUpdate && info.latest && (
        <ListRow
          stacked
          title={t('device.t182', { p1: info.latest })}
          hint={apkReady && readyVersion ? <Badge variant="outline"><Check />{t('device.t184')}{readyVersion}</Badge> : undefined}
        >
          <div className="flex w-full flex-wrap items-center justify-end gap-2 sm:w-auto">
            <Button variant="outline" size="sm" asChild>
              <a href={manualDownloadUrl} target="_blank" rel="noopener noreferrer">{t('device.manualDownload')}</a>
            </Button>
            <Button size="sm" disabled={installUpdate.isPending || installingNow} onClick={() => installUpdate.mutate()}>
              {installUpdate.isPending || installingNow ? <LoaderCircle className="animate-spin" /> : null}
              {installLabel}
            </Button>
          </div>
        </ListRow>
      )}

      <RuntimeUpdateItem sessionId={sessionId} runtime={runtime} />

      {!localOnly && installState && installState !== 'idle' && (
        <div className="space-y-2 py-3.5">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span className={installState === 'error' ? 'font-medium text-destructive' : installState === 'installing' ? 'font-medium text-status-success' : 'font-medium text-foreground'}>
              {info?.installMessage || (installState === 'downloading' ? t('device.t200') : installState === 'installing' ? (silent ? t('device.t201') : t('device.t202')) : t('device.t203'))}
            </span>
            {installState === 'downloading' && <span className="tabular-nums text-muted-foreground">{progress}%</span>}
            {installState === 'installing' && (
              <Button size="sm" variant="ghost" disabled={cancelInstall.isPending} onClick={() => cancelInstall.mutate()}>{t('device.cancelInstall')}</Button>
            )}
            {installState === 'error' && info?.hasUpdate && (
              <Button size="sm" variant="outline" disabled={installUpdate.isPending} onClick={() => installUpdate.mutate()}>{t('common.t023')}</Button>
            )}
          </div>
          {installingNow && (
            <div className="h-2 w-full overflow-hidden rounded-full bg-muted">
              <div className="h-full rounded-full bg-primary transition-all duration-300" style={{ width: `${installState === 'installing' ? 100 : progress}%` }} />
            </div>
          )}
        </div>
      )}
      {!localOnly && (
        <DeviceAdbInstallFallback visible={apkReady} disabled={installingNow} />
      )}
      {!localOnly && notes && <ListRow title={t('device.t204')} hint={<span className="whitespace-pre-line">{notes}</span>} />}
      {!localOnly && info?.installError && (
        <ListRow
          stacked={!info?.hasUpdate}
          title={t('device.t209')}
          hint={t('device.t210', { p1: info.installError })}
        >
          {!info?.hasUpdate && (
            <div className="flex w-full flex-wrap items-center justify-end gap-2 sm:w-auto">
              <Button variant="outline" size="sm" asChild>
                <a href={manualDownloadUrl} target="_blank" rel="noopener noreferrer">{t('device.manualDownload')}</a>
              </Button>
            </div>
          )}
        </ListRow>
      )}
      {!localOnly && failedSources.length > 0 && (
        <ListRow title={t('device.t211')} hint={failedSources.map(item => `${item.source}：${item.message}`).join('；')} />
      )}

      {!localOnly && (
        <ListRow title={t('device.deviceUpdatePrompt')}>
          <Switch
            aria-label={t('device.deviceUpdatePrompt')}
            checked={info?.deviceUpdatePrompt !== false}
            disabled={promptSetting.isPending || !info}
            onCheckedChange={value => promptSetting.mutate(value)}
          />
        </ListRow>
      )}
    </>
  );
}
