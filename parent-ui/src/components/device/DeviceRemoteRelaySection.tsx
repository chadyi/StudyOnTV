import { t, useI18n } from '@/i18n';
import { useEffect, useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api } from '@/api';
import { Switch } from '@/components/ui/switch';
import { SettingItem, SettingsCard } from './DeviceSettingsFrame';

export type RelayState = {
  localOnly?: boolean;
  enabled?: boolean;
  pairCode?: string;
  status?: string;
  lastError?: string;
};

type ParentBridge = {
  runtimeCall?: (action: string, payloadJson: string) => string;
};

const PARENT_APP_ZH_URL = 'https://www.pgyer.com/tilegetijiazhangduan';
const PARENT_APP_GLOBAL_URL = 'https://github.com/chadyi/StudyOnTV/releases';

function parentBridge(): ParentBridge | null {
  if (typeof window === 'undefined') return null;
  const b = (window as unknown as { StudyOnTVParent?: ParentBridge }).StudyOnTVParent;
  return b && typeof b.runtimeCall === 'function' ? b : null;
}

/** 将设备的远程加密配对凭据静默同步到已安装的家长端 App，家长无需手动复制配对码。 */
export function syncRemoteRelayToParentApp(relay: RelayState | undefined, device?: any) {
  const b = parentBridge();
  if (!b?.runtimeCall || !relay || relay.localOnly) return;
  try {
    if (relay.enabled && relay.pairCode) {
      b.runtimeCall(
        'saveRemotePair',
        JSON.stringify({
          pairCode: relay.pairCode,
          name: device?.name || '',
          version: device?.version || '',
          isTv: device?.flavor ? device.flavor === 'tv' : true,
        }),
      );
    } else if (relay.enabled === false) {
      b.runtimeCall('removeRemotePair', '{}');
    }
  } catch {
    /* 旧版家长端宿主忽略未知桥接调用 */
  }
}

/** 家长端 App 局域网打开任意后台页时，静默同步远程加密配对凭据（无需访问设置页或复制配对码）。 */
export function useParentRemoteRelaySync(sessionId: number, device?: any) {
  const syncedRef = useRef('');
  useEffect(() => {
    if (!device || device.localOnly || !parentBridge()?.runtimeCall) return;
    const key = `${sessionId}:${device.name || ''}:${device.version || ''}`;
    if (syncedRef.current === key) return;
    syncedRef.current = key;
    api('/api/remote-relay')
      .then((res: RelayState) => syncRemoteRelayToParentApp(res, device))
      .catch(() => {});
  }, [sessionId, device?.localOnly, device?.name, device?.version]);
}

export default function DeviceRemoteRelaySection({
  sessionId,
  device,
  localOnly,
}: {
  sessionId: number;
  device?: any;
  localOnly: boolean;
}) {
  const queryClient = useQueryClient();
  const { locale } = useI18n();
  const inParentApp = !!parentBridge();
  const downloadUrl = locale.startsWith('zh') ? PARENT_APP_ZH_URL : PARENT_APP_GLOBAL_URL;

  const query = useQuery<RelayState>({
    queryKey: ['remote-relay', sessionId],
    queryFn: async () => {
      const res: RelayState = await api('/api/remote-relay');
      syncRemoteRelayToParentApp(res, device);
      return res;
    },
    enabled: !localOnly,
    refetchInterval: q => (q.state.data?.enabled ? 5000 : false),
    retry: false,
  });

  const data = query.data;

  const update = useMutation({
    mutationFn: (enabled: boolean) => api('/api/remote-relay', 'PUT', { enabled }),
    onSuccess: (next: RelayState) => {
      queryClient.setQueryData(['remote-relay', sessionId], next);
      syncRemoteRelayToParentApp(next, device);
    },
    onError: (err: any) => toast.error(err?.message || t('device.t223')),
  });

  if (localOnly || data?.localOnly || query.isError) return null;

  const enabled = !!data?.enabled;
  const status = data?.status || (enabled ? 'connecting' : 'disabled');
  const statusDotClass =
    status === 'connected'
      ? 'bg-emerald-500'
      : status === 'error'
        ? 'bg-destructive'
        : enabled
          ? 'bg-amber-500'
          : 'bg-muted-foreground/40';
  const statusText =
    status === 'connected'
      ? t('device.t219')
      : status === 'reconnecting'
        ? t('device.t221')
        : status === 'error'
          ? data?.lastError || t('device.t222')
          : enabled
            ? t('device.t220')
            : t('device.t218');

  return (
    <SettingsCard>
      <SettingItem
        title={
          <span className="inline-flex items-center gap-1.5">
            <span>{t('device.t217')}</span>
            <span className="rounded-md bg-muted px-1.5 py-0.5 text-[11px] font-medium leading-none text-muted-foreground">
              Beta
            </span>
          </span>
        }
        description={
          <div className="space-y-1">
            {(inParentApp || enabled) && (
              <span className="inline-flex items-center gap-1.5">
                <span className={`inline-block size-2 rounded-full ${statusDotClass}`} />
                <span>{statusText}</span>
              </span>
            )}
            {!inParentApp && (
              <p>
                {t('device.t224')}{' '}
                <a
                  href={downloadUrl}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="text-primary underline underline-offset-2"
                >
                  {t('device.t225')}
                </a>
              </p>
            )}
          </div>
        }
      >
        <Switch
          checked={enabled}
          disabled={!inParentApp || query.isLoading || update.isPending}
          onCheckedChange={checked => {
            if (inParentApp) update.mutate(checked);
          }}
        />
      </SettingItem>
    </SettingsCard>
  );
}
