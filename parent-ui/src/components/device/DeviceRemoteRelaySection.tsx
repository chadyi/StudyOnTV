import { t, useI18n } from '@/i18n';
import { useRef } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { toast } from 'sonner';
import { api, getHost } from '@/api';
import { Switch } from '@/components/ui/switch';
import { ListGroup, ListRow } from '@/components/ui/list';
import { Button } from '@/components/ui/button';
import { DeviceRemoteRelayAudit, remoteRelayAuditKey } from './DeviceRemoteRelayAudit';

export type RelayState = {
  localOnly?: boolean;
  enabled?: boolean;
  relayUrl?: string;
  defaultRelayUrl?: string;
  pairCode?: string;
  status?: string;
  lastError?: string;
};

type ParentBridge = {
  runtimeCall?: (action: string, payloadJson: string) => string;
};

type PairedParent = {
  deviceId: string;
  name?: string;
  createdAt?: number;
  lastSeenAt?: number;
};

type PairedParentsState = {
  locked?: boolean;
  devices?: PairedParent[];
};

type ParentIdentity = {
  ok?: boolean;
  deviceId?: string;
  name?: string;
  publicKey?: string;
};

const PARENT_APP_ZH_URL = 'https://www.pgyer.com/tilegetijiazhangduan';
const PARENT_APP_GLOBAL_URL = 'https://github.com/chadyi/StudyOnTV/releases';
const PROMPT_DISMISS_PREFIX = 'sotv_remote_prompt_dismissed_';
const identityRegistrationByHost = new Map<string, Promise<void>>();

async function registerParentIdentityWithDevice(): Promise<void> {
  const b = parentBridge();
  if (!b?.runtimeCall) return;
  let raw: string | undefined;
  try {
    raw = b.runtimeCall('getRemoteParentIdentity', '{}');
  } catch {
    return;
  }
  if (!raw) return;
  let identity: ParentIdentity;
  try {
    identity = JSON.parse(raw);
  } catch {
    return;
  }
  if (!identity?.ok || !identity.deviceId || !identity.publicKey) return;
  await api('/api/remote-relay/parents', 'POST', {
    deviceId: identity.deviceId,
    name: identity.name || '',
    publicKey: identity.publicKey,
  });
}

/** 家长端首次访问远程页面时登记自己的长期公钥，供电视端单独撤销。 */
function ensureParentIdentityRegistered(): void {
  const b = parentBridge();
  if (!b?.runtimeCall) return;
  const key = getHost() || 'default';
  if (identityRegistrationByHost.has(key)) return;
  const pending = registerParentIdentityWithDevice().catch(() => {
    if (identityRegistrationByHost.get(key) === pending) identityRegistrationByHost.delete(key);
  });
  identityRegistrationByHost.set(key, pending);
}

export function parentBridge(): ParentBridge | null {
  if (typeof window === 'undefined') return null;
  const b = (window as unknown as { StudyOnTVParent?: ParentBridge }).StudyOnTVParent;
  return b && typeof b.runtimeCall === 'function' ? b : null;
}

export function canOfferRemoteRelay(relay: RelayState | undefined): boolean {
  if (!relay || relay.localOnly) return false;
  if (relay.defaultRelayUrl === '' && !relay.relayUrl && !relay.enabled) return false;
  return true;
}

function promptDismissKey(device?: any): string {
  const id = String(device?.id || device?.deviceId || getHost() || '').trim();
  return id ? `${PROMPT_DISMISS_PREFIX}${id}` : '';
}

export function isRemoteRelayPromptDismissed(device?: any): boolean {
  const key = promptDismissKey(device);
  if (!key) return false;
  try {
    return window.localStorage.getItem(key) === '1';
  } catch {
    return false;
  }
}

export function markRemoteRelayPromptDismissed(device?: any) {
  const key = promptDismissKey(device);
  if (!key) return;
  try {
    window.localStorage.setItem(key, '1');
  } catch {
    /* 非安全上下文或隐私模式可能禁用 localStorage */
  }
}

/** 将设备的远程加密配对凭据静默同步到已安装的家长端 App，家长无需手动复制配对码。 */
export function syncRemoteRelayToParentApp(relay: RelayState | undefined, device?: any): boolean {
  const b = parentBridge();
  if (!b?.runtimeCall || !relay || relay.localOnly) return false;
  try {
    if (relay.enabled && relay.pairCode) {
      const raw = b.runtimeCall(
        'saveRemotePair',
        JSON.stringify({
          pairCode: relay.pairCode,
          name: device?.name || '',
          version: device?.version || '',
          isTv: device?.flavor ? device.flavor === 'tv' : true,
        }),
      );
      if (raw) {
        const parsed = JSON.parse(raw);
        if (parsed && parsed.ok === false) return false;
      }
      ensureParentIdentityRegistered();
      return true;
    } else if (relay.enabled === false) {
      b.runtimeCall('removeRemotePair', '{}');
      return true;
    }
  } catch {
    /* 旧版家长端宿主忽略未知桥接调用 */
  }
  return false;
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
  const reqSeqRef = useRef(0);
  const inFlightRef = useRef(0);
  const query = useQuery<RelayState>({
    queryKey: ['remote-relay', sessionId],
    queryFn: async () => {
      const res: RelayState = await api('/api/remote-relay');
      if (inFlightRef.current === 0) {
        syncRemoteRelayToParentApp(res, device);
      }
      return res;
    },
    enabled: !localOnly,
    refetchInterval: q => {
      if (inFlightRef.current > 0) return false;
      const state = q.state.data;
      if (!state?.enabled) return false;
      return state.status === 'connected' ? 5000 : 1500;
    },
    retry: false,
  });

  const data = query.data;
  const enabled = !!data?.enabled;
  const parentsQuery = useQuery<PairedParentsState>({
    queryKey: ['remote-relay-parents', sessionId],
    queryFn: () => api('/api/remote-relay/parents'),
    enabled: !localOnly && !data?.localOnly && enabled,
    refetchInterval: 10000,
    retry: false,
  });
  const revokeParent = useMutation({
    mutationFn: (deviceId: string) =>
      api('/api/remote-relay/parents/revoke', 'POST', { deviceId }),
    onSuccess: (next: PairedParentsState) => {
      queryClient.setQueryData(['remote-relay-parents', sessionId], next);
      queryClient.invalidateQueries({ queryKey: remoteRelayAuditKey(sessionId) });
      toast.success(t('device.t229'));
    },
    onError: (err: any) => {
      toast.error(err?.message || t('device.t223'));
    },
  });

  const update = useMutation({
    mutationFn: async ({ enabled }: { enabled: boolean; seq: number }) =>
      api('/api/remote-relay', 'PUT', { enabled }),
    onMutate: async ({ enabled, seq }) => {
      inFlightRef.current += 1;
      await queryClient.cancelQueries({ queryKey: ['remote-relay', sessionId] });
      const prev = queryClient.getQueryData<RelayState>(['remote-relay', sessionId]);
      if (seq === reqSeqRef.current) {
        queryClient.setQueryData<RelayState>(['remote-relay', sessionId], old => ({
          ...(old || {}),
          enabled,
          status: enabled ? 'connecting' : 'disabled',
          lastError: '',
        }));
      }
      return { prev, seq };
    },
    onSuccess: (next: RelayState, vars) => {
      if (vars.seq !== reqSeqRef.current) return;
      queryClient.setQueryData(['remote-relay', sessionId], next);
      syncRemoteRelayToParentApp(next, device);
      queryClient.invalidateQueries({ queryKey: remoteRelayAuditKey(sessionId) });
    },
    onError: (err: any, vars, ctx) => {
      if (vars.seq !== reqSeqRef.current) return;
      if (ctx?.prev !== undefined) {
        queryClient.setQueryData(['remote-relay', sessionId], ctx.prev);
      }
      toast.error(err?.message || t('device.t223'));
    },
    onSettled: () => {
      inFlightRef.current = Math.max(0, inFlightRef.current - 1);
    },
  });

  if (
    localOnly ||
    data?.localOnly ||
    query.isError ||
    (data && data.defaultRelayUrl === '' && !data.relayUrl && !data.enabled)
  ) {
    return null;
  }

  const status = data?.status || (enabled ? 'connecting' : 'disabled');
  const statusDotClass =
    status === 'connected'
      ? 'bg-status-success'
      : status === 'error'
        ? 'bg-destructive'
        : enabled
          ? 'bg-status-warning'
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

  const pairedParents = enabled ? parentsQuery.data?.devices || [] : [];
  return (
    <>
    <ListGroup id="setting-remote-relay">
      <ListRow
        title={
          <span className="inline-flex items-center gap-1.5">
            <span>{t('device.t217')}</span>
            <span className="rounded-md bg-muted px-1.5 py-0.5 text-2xs font-medium leading-none text-muted-foreground">
              Beta
            </span>
          </span>
        }
        hint={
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
          disabled={!inParentApp || query.isLoading}
          onCheckedChange={checked => {
            if (!inParentApp) return;
            if (!checked) markRemoteRelayPromptDismissed(device);
            const seq = ++reqSeqRef.current;
            update.mutate({ enabled: checked, seq });
          }}
        />
      </ListRow>
    </ListGroup>
    {enabled && parentsQuery.data && (
      <ListGroup title={t('device.t226')}>
        {pairedParents.length === 0 ? (
          <ListRow title={t('device.t230')} />
        ) : (
          pairedParents.map(parent => (
            <ListRow
              key={parent.deviceId}
              title={parent.name || 'StudyOnTV'}
              hint={
                parent.lastSeenAt
                  ? t('device.t232', { p1: new Date(parent.lastSeenAt).toLocaleString() })
                  : t('device.t231')
              }
            >
              <Button
                variant="outline"
                size="sm"
                disabled={revokeParent.isPending}
                onClick={() => {
                  if (!window.confirm(t('device.t228'))) return;
                  revokeParent.mutate(parent.deviceId);
                }}
              >
                {t('device.t227')}
              </Button>
            </ListRow>
          ))
        )}
      </ListGroup>
    )}
    {data && !data.localOnly && !localOnly && <DeviceRemoteRelayAudit sessionId={sessionId} />}
    </>
  );
}
