export type LocalBackupStorageKind = 'app' | 'browser';
export type LocalBackupIntervalHours = 24 | 72 | 168;

export interface LocalBackupConfig {
  enabled: boolean;
  intervalHours: LocalBackupIntervalHours;
  lastCheckByDevice: Record<string, number>;
}

export interface LocalBackupMeta {
  id: string;
  deviceKey: string;
  deviceName: string;
  createdAt: number;
  updatedAt: number;
  auto: boolean;
  childrenCount: number;
  questionsCount: number;
  rawBytes: number;
  storedBytes: number;
  fingerprint: string;
}

export const DEFAULT_LOCAL_BACKUP_CONFIG: LocalBackupConfig = {
  enabled: true,
  intervalHours: 24,
  lastCheckByDevice: {},
};

export const LOCAL_BACKUP_MAX_PER_DEVICE = 5;
export const LOCAL_BACKUP_MAX_TOTAL = 15;

export function normalizeIntervalHours(raw: unknown): LocalBackupIntervalHours {
  const n = Number(raw);
  if (n === 72) return 72;
  if (n === 168) return 168;
  return 24;
}

export function resolveDeviceBackupKey(device: any, host: string): string {
  const id = typeof device?.id === 'string' ? device.id.trim() : '';
  if (id) return id.slice(0, 96);
  const ip = typeof device?.ip === 'string' ? device.ip.trim() : '';
  const port = device?.port ? String(device.port) : '';
  if (ip) return (port ? `${ip}:${port}` : ip).slice(0, 96);
  const cleanHost = (host || '').trim().replace(/^https?:\/\//i, '').replace(/\/.*$/, '');
  if (cleanHost && !cleanHost.startsWith('127.0.0.1:') && !cleanHost.startsWith('localhost:')) {
    return cleanHost.slice(0, 96);
  }
  const name = typeof device?.name === 'string' ? device.name.trim() : '';
  return (name || cleanHost || 'default').slice(0, 96);
}

export function resolveDeviceBackupName(device: any, host: string): string {
  const name = typeof device?.name === 'string' ? device.name.trim() : '';
  if (name) return name.slice(0, 64);
  const cleanHost = (host || '').trim().replace(/^https?:\/\//i, '').replace(/\/.*$/, '');
  return (cleanHost || 'StudyOnTV').slice(0, 64);
}

export function extractBackupCounts(backup: any): { childrenCount: number; questionsCount: number } {
  const root = backup?.backup && typeof backup.backup === 'object' ? backup.backup : backup;
  const childrenCount = Array.isArray(root?.children) ? root.children.length : 1;
  const questionsCount = Array.isArray(root?.questions)
    ? root.questions.length
    : Array.isArray(root?.items)
      ? root.items.length
      : 0;
  return { childrenCount, questionsCount };
}

function appendCanonical(parts: string[], value: unknown, isTopLevel: boolean): void {
  if (value === null || value === undefined) {
    parts.push('null');
    return;
  }
  if (Array.isArray(value)) {
    parts.push('[');
    for (let i = 0; i < value.length; i++) {
      if (i > 0) parts.push(',');
      appendCanonical(parts, value[i], false);
    }
    parts.push(']');
    return;
  }
  if (typeof value === 'object') {
    parts.push('{');
    const rec = value as Record<string, unknown>;
    const keys = Object.keys(rec)
      .filter(k => !(isTopLevel && (k === 'exportedAt' || k === 'generatedAt')))
      .sort();
    for (let i = 0; i < keys.length; i++) {
      if (i > 0) parts.push(',');
      const k = keys[i];
      parts.push(JSON.stringify(k), ':');
      appendCanonical(parts, rec[k], false);
    }
    parts.push('}');
    return;
  }
  parts.push(JSON.stringify(value));
}

/** 非安全上下文（局域网纯 HTTP）下无 crypto.subtle，使用确定性双 32 位 FNV 摘要做内容去重。 */
export function canonicalBackupFingerprint(backup: unknown): string {
  const parts: string[] = [];
  appendCanonical(parts, backup, true);
  const text = parts.join('');
  let h1 = 0x811c9dc5;
  let h2 = 0x01000193;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 0x01000193);
    h2 = Math.imul(h2 ^ (ch + (i & 0xff)), 0x85ebca6b);
  }
  const hex1 = (h1 >>> 0).toString(16).padStart(8, '0');
  const hex2 = (h2 >>> 0).toString(16).padStart(8, '0');
  return `${hex1}${hex2}_${text.length}`;
}

export interface BackupFailureBackoff {
  failures: number;
  nextRetryAt: number;
}

const FAILURE_BACKOFF_MINUTES = [10, 30, 120, 360];

export function computeAutoBackupRetryDelayMs(consecutiveFailures: number): number {
  if (!Number.isFinite(consecutiveFailures) || consecutiveFailures <= 0) return 0;
  const idx = Math.min(FAILURE_BACKOFF_MINUTES.length - 1, Math.floor(consecutiveFailures) - 1);
  return FAILURE_BACKOFF_MINUTES[idx] * 60_000;
}

export function nextBackupBackoffAfterFailure(
  current: BackupFailureBackoff | undefined,
  nowMs: number,
): BackupFailureBackoff {
  const failures = Math.min(16, Math.max(0, Number(current?.failures) || 0) + 1);
  return {
    failures,
    nextRetryAt: nowMs + computeAutoBackupRetryDelayMs(failures),
  };
}

export function shouldRunAutoBackup(params: {
  enabled: boolean;
  intervalHours: LocalBackupIntervalHours;
  nowMs: number;
  lastCheckAt: number;
  lastSnapshotAt: number;
  questionCount: number;
  nextRetryAt?: number;
}): boolean {
  if (!params.enabled) return false;
  // 电视被清空数据变成 0 题时不自动落盘，避免空快照覆盖或挤掉旧备份
  if (!Number.isFinite(params.questionCount) || params.questionCount <= 0) return false;
  if (params.nextRetryAt && Number.isFinite(params.nextRetryAt) && params.nowMs < params.nextRetryAt) {
    return false;
  }
  const intervalMs = normalizeIntervalHours(params.intervalHours) * 3_600_000;
  const latestActivity = Math.max(params.lastCheckAt || 0, params.lastSnapshotAt || 0);
  if (latestActivity <= 0) return true;
  return params.nowMs - latestActivity >= intervalMs;
}

export function planRetentionPrune(
  items: LocalBackupMeta[],
  maxPerDevice = LOCAL_BACKUP_MAX_PER_DEVICE,
  maxTotal = LOCAL_BACKUP_MAX_TOTAL,
): { keep: LocalBackupMeta[]; removeIds: string[] } {
  const sorted = [...items].sort((a, b) => b.createdAt - a.createdAt);
  const perDevice = new Map<string, number>();
  const keep: LocalBackupMeta[] = [];
  const removeIds: string[] = [];

  for (const item of sorted) {
    const count = perDevice.get(item.deviceKey) ?? 0;
    if (count >= maxPerDevice || keep.length >= maxTotal) {
      removeIds.push(item.id);
    } else {
      keep.push(item);
      perDevice.set(item.deviceKey, count + 1);
    }
  }
  return { keep, removeIds };
}

export function sortSnapshotsForDevice(items: LocalBackupMeta[], currentDeviceKey: string): LocalBackupMeta[] {
  return [...items].sort((a, b) => {
    const aCur = a.deviceKey === currentDeviceKey ? 1 : 0;
    const bCur = b.deviceKey === currentDeviceKey ? 1 : 0;
    if (aCur !== bCur) return bCur - aCur;
    return b.createdAt - a.createdAt;
  });
}

export function formatBackupBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  if (bytes < 1024) return `${Math.round(bytes)} B`;
  if (bytes < 1024 * 1024) return `${Math.max(1, Math.round(bytes / 1024))} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

export function buildBackupFileName(ts: number): string {
  const d = new Date(ts || Date.now());
  const y = d.getFullYear();
  const mo = String(d.getMonth() + 1).padStart(2, '0');
  const day = String(d.getDate()).padStart(2, '0');
  const hh = String(d.getHours()).padStart(2, '0');
  const mm = String(d.getMinutes()).padStart(2, '0');
  return `studyontv-backup-${y}${mo}${day}-${hh}${mm}.json`;
}
