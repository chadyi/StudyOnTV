import { api } from '@/api';
import { exportFile, type ExportFileResult } from './file-export';
import {
  clearAutoBackupBackoff,
  fetchFullBackupPaginated,
  getAutoBackupBackoff,
  recordAutoBackupFailure,
  type BackupApiCaller,
} from './local-backup-fetch';
import {
  idbDeleteBackup,
  idbGetAllBackups,
  idbGetBackup,
  idbPutBackupAndPrune,
  normalizeBackupConfig,
  normalizeBackupMeta,
  readBrowserBackupConfig,
  writeBrowserBackupConfig,
  type BrowserBackupRecord,
} from './local-backup-idb';
import {
  buildBackupFileName,
  canonicalBackupFingerprint,
  extractBackupCounts,
  normalizeIntervalHours,
  planRetentionPrune,
  resolveDeviceBackupKey,
  resolveDeviceBackupName,
  shouldRunAutoBackup,
  type LocalBackupConfig,
  type LocalBackupIntervalHours,
  type LocalBackupMeta,
  type LocalBackupStorageKind,
} from './local-backup-policy';

export {
  clearAutoBackupBackoff,
  fetchFullBackupPaginated,
  getAutoBackupBackoff,
  recordAutoBackupFailure,
  type BackupApiCaller,
};

export interface LocalBackupState {
  storage: LocalBackupStorageKind;
  available: boolean;
  config: LocalBackupConfig;
  items: LocalBackupMeta[];
}

export const LOCAL_BACKUP_CHANGED_EVENT = 'sotv-local-backup-changed';

const BRIDGE_SINGLE_MAX_CHARS = 200_000;
const BRIDGE_CHUNK_CHARS = 160_000;

type ParentBridge = { runtimeCall?: (action: string, payload: string) => string };

let cachedNativeAvailable: boolean | null = null;
let autoBackupInFlight: Promise<boolean> | null = null;

function notifyChanged() {
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new Event(LOCAL_BACKUP_CHANGED_EVENT));
  }
}

function callNative(action: string, payload: Record<string, unknown> = {}): any | null {
  if (typeof window === 'undefined') return null;
  const bridge = (window as unknown as { StudyOnTVParent?: ParentBridge }).StudyOnTVParent;
  if (typeof bridge?.runtimeCall !== 'function') return null;
  try {
    const raw = bridge.runtimeCall(action, JSON.stringify(payload));
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    return parsed && typeof parsed === 'object' ? parsed : null;
  } catch {
    return null;
  }
}

function useNativeStorage(): boolean {
  if (cachedNativeAvailable !== null) return cachedNativeAvailable;
  const res = callNative('localBackupMeta');
  cachedNativeAvailable = !!(res?.ok && res?.handled && res?.storage === 'app');
  return cachedNativeAvailable;
}

function makeSnapshotId(now: number): string {
  const rand = Math.floor(Math.random() * 0x100000000).toString(36).slice(0, 6);
  return `bkp_${now}_${rand || '0'}`;
}

export async function loadLocalBackupState(): Promise<LocalBackupState> {
  if (useNativeStorage()) {
    const res = callNative('localBackupMeta');
    const items = Array.isArray(res?.items) ? (res.items.map(normalizeBackupMeta).filter(Boolean) as LocalBackupMeta[]) : [];
    return { storage: 'app', available: true, config: normalizeBackupConfig(res?.config), items };
  }
  const config = readBrowserBackupConfig();
  try {
    const records = await idbGetAllBackups();
    const items = records
      .map(normalizeBackupMeta)
      .filter((x): x is LocalBackupMeta => Boolean(x))
      .sort((a, b) => b.createdAt - a.createdAt);
    return { storage: 'browser', available: true, config, items };
  } catch {
    return { storage: 'browser', available: false, config, items: [] };
  }
}

export async function updateLocalBackupConfig(patch: {
  enabled?: boolean;
  intervalHours?: LocalBackupIntervalHours;
  touchDeviceKey?: string;
  checkedAt?: number;
}): Promise<LocalBackupConfig> {
  if (patch.enabled === true) clearAutoBackupBackoff();
  if (useNativeStorage()) {
    const res = callNative('localBackupSetConfig', patch);
    notifyChanged();
    return normalizeBackupConfig(res?.config);
  }
  const current = readBrowserBackupConfig();
  const next: LocalBackupConfig = {
    enabled: patch.enabled !== undefined ? patch.enabled : current.enabled,
    intervalHours: patch.intervalHours !== undefined ? normalizeIntervalHours(patch.intervalHours) : current.intervalHours,
    lastCheckByDevice: { ...current.lastCheckByDevice },
  };
  if (patch.touchDeviceKey) {
    next.lastCheckByDevice[patch.touchDeviceKey] = patch.checkedAt || Date.now();
  }
  writeBrowserBackupConfig(next);
  notifyChanged();
  return next;
}

function saveNativeSnapshot(deviceKey: string, deviceName: string, jsonText: string, auto: boolean): { item: LocalBackupMeta; deduplicated: boolean } {
  let res: any;
  if (jsonText.length <= BRIDGE_SINGLE_MAX_CHARS) {
    res = callNative('localBackupSave', { deviceKey, deviceName, auto, json: jsonText });
  } else {
    const start = callNative('localBackupSaveStart', { deviceKey, deviceName, auto });
    const sessionId = start?.ok && start?.handled && typeof start.id === 'string' ? start.id : '';
    if (!sessionId) throw new Error(start?.error || 'backup_save_start_failed');
    for (let offset = 0; offset < jsonText.length; offset += BRIDGE_CHUNK_CHARS) {
      const chunkRes = callNative('localBackupSaveChunk', {
        id: sessionId,
        chunk: jsonText.slice(offset, offset + BRIDGE_CHUNK_CHARS),
      });
      if (!chunkRes?.ok || !chunkRes?.handled) {
        callNative('localBackupSaveCancel', { id: sessionId });
        throw new Error(chunkRes?.error || 'backup_save_chunk_failed');
      }
    }
    res = callNative('localBackupSaveFinish', { id: sessionId });
  }
  const item = normalizeBackupMeta(res?.item);
  if (!res?.ok || !res?.handled || !item) throw new Error(res?.error || 'backup_save_failed');
  return { item, deduplicated: Boolean(res.deduplicated) };
}

export async function saveLocalBackupSnapshot(params: {
  deviceKey: string;
  deviceName: string;
  data: any;
  auto: boolean;
}): Promise<{ item: LocalBackupMeta; deduplicated: boolean }> {
  const jsonText = JSON.stringify(params.data);
  if (useNativeStorage()) {
    const saved = saveNativeSnapshot(params.deviceKey, params.deviceName, jsonText, params.auto);
    clearAutoBackupBackoff(params.deviceKey);
    notifyChanged();
    return saved;
  }

  const now = Date.now();
  const { childrenCount, questionsCount } = extractBackupCounts(params.data);
  const fingerprint = canonicalBackupFingerprint(params.data);
  const rawBytes = new TextEncoder().encode(jsonText).byteLength;
  const existing = await idbGetAllBackups();
  const existingMetas = existing.map(normalizeBackupMeta).filter((x): x is LocalBackupMeta => Boolean(x));

  const cfg = readBrowserBackupConfig();
  cfg.lastCheckByDevice[params.deviceKey] = now;

  if (params.auto) {
    const latestSame = existing
      .filter(r => r.deviceKey === params.deviceKey)
      .sort((a, b) => b.createdAt - a.createdAt)[0];
    if (latestSame && latestSame.fingerprint === fingerprint) {
      const updated: BrowserBackupRecord = { ...latestSame, updatedAt: now, deviceName: params.deviceName || latestSame.deviceName };
      await idbPutBackupAndPrune(updated, []);
      writeBrowserBackupConfig(cfg);
      clearAutoBackupBackoff(params.deviceKey);
      notifyChanged();
      return { item: normalizeBackupMeta(updated)!, deduplicated: true };
    }
  }

  const record: BrowserBackupRecord = {
    id: makeSnapshotId(now),
    deviceKey: params.deviceKey,
    deviceName: params.deviceName,
    createdAt: now,
    updatedAt: now,
    auto: params.auto,
    childrenCount,
    questionsCount,
    rawBytes,
    storedBytes: rawBytes,
    fingerprint,
    json: jsonText,
  };
  const { removeIds } = planRetentionPrune([record, ...existingMetas]);
  await idbPutBackupAndPrune(record, removeIds);
  writeBrowserBackupConfig(cfg);
  clearAutoBackupBackoff(params.deviceKey);
  notifyChanged();
  return { item: normalizeBackupMeta(record)!, deduplicated: false };
}

export async function readLocalBackupSnapshot(id: string): Promise<any> {
  if (useNativeStorage()) {
    const parts: string[] = [];
    let offset = 0;
    for (let guard = 0; guard < 512; guard++) {
      const res = callNative('localBackupRead', { id, offset, length: BRIDGE_CHUNK_CHARS });
      if (!res?.ok || !res?.handled) throw new Error(res?.error || 'backup_read_failed');
      if (typeof res.chunk === 'string') parts.push(res.chunk);
      if (res.done) break;
      const next = Number(res.nextOffset);
      if (!Number.isFinite(next) || next <= offset) break;
      offset = next;
    }
    return JSON.parse(parts.join(''));
  }
  const rec = await idbGetBackup(id);
  if (!rec?.json) throw new Error('backup_not_found');
  return JSON.parse(rec.json);
}

export async function deleteLocalBackupSnapshot(id: string): Promise<void> {
  if (useNativeStorage()) {
    const res = callNative('localBackupDelete', { id });
    if (!res?.ok || !res?.handled) throw new Error(res?.error || 'backup_delete_failed');
    notifyChanged();
    return;
  }
  await idbDeleteBackup(id);
  notifyChanged();
}

export async function exportLocalBackupSnapshot(item: LocalBackupMeta): Promise<ExportFileResult> {
  if (useNativeStorage()) {
    const res = callNative('localBackupExport', { id: item.id });
    if (res?.ok && res?.handled) return res.mode === 'shared' ? 'shared' : 'saved';
  }
  const data = await readLocalBackupSnapshot(item.id);
  const blob = new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' });
  return exportFile({ filename: buildBackupFileName(item.createdAt), mimeType: 'application/json', blob });
}

export async function runAutoBackupIfDue(params: {
  device: any;
  host: string;
  questionCount: number;
  nowMs?: number;
  fetchApi?: BackupApiCaller;
}): Promise<boolean> {
  if (autoBackupInFlight) return autoBackupInFlight;
  autoBackupInFlight = (async () => {
    const nowMs = params.nowMs ?? Date.now();
    const deviceKey = resolveDeviceBackupKey(params.device, params.host);
    try {
      const state = await loadLocalBackupState();
      if (!state.available || !state.config.enabled) return false;
      const lastCheckAt = state.config.lastCheckByDevice[deviceKey] || 0;
      const latestForDevice = state.items.find(i => i.deviceKey === deviceKey);
      const backoff = getAutoBackupBackoff(deviceKey);
      const due = shouldRunAutoBackup({
        enabled: state.config.enabled,
        intervalHours: state.config.intervalHours,
        nowMs,
        lastCheckAt,
        lastSnapshotAt: latestForDevice?.updatedAt || latestForDevice?.createdAt || 0,
        questionCount: params.questionCount,
        nextRetryAt: backoff?.nextRetryAt,
      });
      if (!due) return false;

      const data = await fetchFullBackupPaginated(params.fetchApi ?? api);
      const { questionsCount } = extractBackupCounts(data);
      if (questionsCount <= 0) {
        recordAutoBackupFailure(deviceKey, nowMs);
        return false;
      }

      await saveLocalBackupSnapshot({
        deviceKey,
        deviceName: resolveDeviceBackupName(params.device, params.host),
        data,
        auto: true,
      });
      return true;
    } catch {
      // 失败必须落盘指数退避，防止设备重启或页面重连时反复拉取触发死循环
      recordAutoBackupFailure(deviceKey, nowMs);
      return false;
    } finally {
      autoBackupInFlight = null;
    }
  })();
  return autoBackupInFlight;
}
