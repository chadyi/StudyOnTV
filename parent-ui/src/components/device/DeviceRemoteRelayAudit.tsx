import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { t } from '@/i18n';
import { api } from '@/api';
import { ListGroup, ListRow } from '@/components/ui/list';
import { Button } from '@/components/ui/button';

type AuditEntry = {
  at?: number;
  lastAt?: number;
  count?: number;
  channel?: string;
  kind?: string;
  action?: string;
  method?: string;
  path?: string;
  status?: number;
  actorId?: string;
  actorName?: string;
  targetId?: string;
  targetName?: string;
  detail?: string;
};

type AuditSummary = {
  total?: number;
  remote?: number;
  denied?: number;
  relay?: number;
  p2p?: number;
  lan?: number;
  firstAt?: number;
  lastAt?: number;
  retained?: number;
  limit?: number;
};

type AuditState = {
  summary?: AuditSummary;
  entries?: AuditEntry[];
};

const AUDIT_ROW_LIMIT = 80;

export function remoteRelayAuditKey(sessionId: number) {
  return ['remote-relay-audit', sessionId];
}

export function DeviceRemoteRelayAudit({ sessionId }: { sessionId: number }) {
  const [remoteOnly, setRemoteOnly] = useState(false);
  const auditQuery = useQuery<AuditState>({
    queryKey: remoteRelayAuditKey(sessionId),
    queryFn: () => api('/api/remote-relay/audit'),
    refetchInterval: false,
    retry: false,
    staleTime: 15_000,
  });
  const audit = auditQuery.data;
  const summary = audit?.summary;
  if (!audit || auditQuery.isError) return null;

  const filtered = (audit.entries || []).filter(
    entry => !remoteOnly || entry.channel === 'relay' || entry.channel === 'p2p',
  );
  const visible = filtered.slice(0, AUDIT_ROW_LIMIT);

  const channelLabel = (channel?: string) =>
    channel === 'relay' ? t('device.t239') : channel === 'p2p' ? t('device.t240') : t('device.t241');
  const actionLabel = (entry: AuditEntry) => {
    if (entry.kind === 'auth_failed') return t('device.t248');
    if (entry.kind === 'pairing') return entry.action === 'revoke' ? t('device.t243') : t('device.t242');
    if (entry.kind === 'config') {
      if (entry.action === 'enable') return t('device.t244');
      if (entry.action === 'disable') return t('device.t245');
      if (entry.action === 'reset_key') return t('device.t246');
      return t('device.t247');
    }
    return `${entry.method || entry.action || ''} ${entry.path || ''}`.trim();
  };
  const actorLabel = (entry: AuditEntry) => {
    if (entry.channel === 'lan') return '';
    if (entry.actorName) return entry.actorName;
    if (entry.actorId === 'legacy') return t('device.t251');
    return t('device.t250');
  };
  const hintOf = (entry: AuditEntry) =>
    [
      entry.kind === 'pairing' ? entry.targetName || actorLabel(entry) : actorLabel(entry),
      entry.kind === 'api' || entry.kind === 'auth_failed' ? entry.path || '' : '',
      entry.status ? String(entry.status) : '',
      entry.detail || '',
      entry.lastAt || entry.at ? new Date(entry.lastAt || entry.at || 0).toLocaleString() : '',
      entry.count && entry.count > 1 ? t('device.t249', { p1: entry.count }) : '',
    ]
      .filter(Boolean)
      .join(' · ');

  return (
    <ListGroup
      id="setting-remote-relay-audit"
      title={t('device.t233')}
      hint={
        summary
          ? t('device.t234', {
              p1: summary.total || 0,
              p2: summary.remote || 0,
              p3: summary.denied || 0,
            })
          : undefined
      }
      footer={
        <>
          <span className="me-auto self-center text-xs text-muted-foreground">
            {t('device.t252')}
          </span>
          <Button variant="outline" size="sm" onClick={() => setRemoteOnly(v => !v)}>
            {remoteOnly ? t('device.t236') : t('device.t235')}
          </Button>
          <Button
            variant="outline"
            size="sm"
            disabled={auditQuery.isFetching}
            onClick={() => auditQuery.refetch()}
          >
            {t('device.t237')}
          </Button>
        </>
      }
    >
      {visible.length === 0 ? (
        <ListRow title={t('device.t238')} />
      ) : (
        visible.map((entry, index) => (
          <ListRow
            key={`${entry.at || 0}-${entry.kind || ''}-${entry.action || ''}-${entry.path || ''}-${index}`}
            tone={entry.kind === 'auth_failed' || (entry.status || 0) >= 400 ? 'warning' : 'default'}
            title={
              <span className="inline-flex flex-wrap items-center gap-1.5">
                <span className="rounded-md bg-muted px-1.5 py-0.5 text-2xs font-medium leading-none text-muted-foreground">
                  {channelLabel(entry.channel)}
                </span>
                <span className="break-all">{actionLabel(entry)}</span>
              </span>
            }
            hint={hintOf(entry)}
          />
        ))
      )}
      {filtered.length > visible.length && (
        <ListRow title={t('device.t253', { p1: visible.length })} />
      )}
    </ListGroup>
  );
}
