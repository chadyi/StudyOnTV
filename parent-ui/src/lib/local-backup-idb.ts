import {
  DEFAULT_LOCAL_BACKUP_CONFIG,
  normalizeIntervalHours,
  type LocalBackupConfig,
  type LocalBackupMeta,
} from './local-backup-policy';

export interface BrowserBackupRecord extends LocalBackupMeta {
  json: string;
}

const IDB_NAME = 'studyontv-local-backup';
const IDB_VERSION = 1;
const IDB_STORE = 'snapshots';
const BROWSER_CFG_KEY = 'sotv_local_backup_cfg_v1';

export function normalizeBackupConfig(raw: any): LocalBackupConfig {
  const checks: Record<string, number> = {};
  if (raw?.lastCheckByDevice && typeof raw.lastCheckByDevice === 'object') {
    for (const [k, v] of Object.entries(raw.lastCheckByDevice)) {
      const n = Number(v);
      if (k && Number.isFinite(n) && n > 0) checks[k] = n;
    }
  }
  return {
    enabled: raw?.enabled !== false,
    intervalHours: normalizeIntervalHours(raw?.intervalHours),
    lastCheckByDevice: checks,
  };
}

export function normalizeBackupMeta(raw: any): LocalBackupMeta | null {
  if (!raw || typeof raw !== 'object' || typeof raw.id !== 'string' || !raw.id) return null;
  const createdAt = Number(raw.createdAt) || Date.now();
  return {
    id: raw.id,
    deviceKey: String(raw.deviceKey || 'default'),
    deviceName: String(raw.deviceName || 'StudyOnTV'),
    createdAt,
    updatedAt: Number(raw.updatedAt) || createdAt,
    auto: Boolean(raw.auto),
    childrenCount: Number(raw.childrenCount) || 1,
    questionsCount: Number(raw.questionsCount) || 0,
    rawBytes: Number(raw.rawBytes) || 0,
    storedBytes: Number(raw.storedBytes) || Number(raw.rawBytes) || 0,
    fingerprint: String(raw.fingerprint || ''),
  };
}

export function readBrowserBackupConfig(): LocalBackupConfig {
  try {
    const raw = window.localStorage.getItem(BROWSER_CFG_KEY);
    return raw ? normalizeBackupConfig(JSON.parse(raw)) : { ...DEFAULT_LOCAL_BACKUP_CONFIG, lastCheckByDevice: {} };
  } catch {
    return { ...DEFAULT_LOCAL_BACKUP_CONFIG, lastCheckByDevice: {} };
  }
}

export function writeBrowserBackupConfig(cfg: LocalBackupConfig): void {
  try {
    window.localStorage.setItem(BROWSER_CFG_KEY, JSON.stringify(cfg));
  } catch {
    /* 隐私模式可能禁用 localStorage */
  }
}

function openBrowserDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    if (typeof indexedDB === 'undefined') {
      reject(new Error('indexeddb_unavailable'));
      return;
    }
    const req = indexedDB.open(IDB_NAME, IDB_VERSION);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(IDB_STORE)) {
        db.createObjectStore(IDB_STORE, { keyPath: 'id' });
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error || new Error('indexeddb_open_failed'));
  });
}

export async function idbGetAllBackups(): Promise<BrowserBackupRecord[]> {
  const db = await openBrowserDb();
  try {
    return await new Promise<BrowserBackupRecord[]>((resolve, reject) => {
      const tx = db.transaction(IDB_STORE, 'readonly');
      const req = tx.objectStore(IDB_STORE).getAll();
      req.onsuccess = () => resolve(Array.isArray(req.result) ? (req.result as BrowserBackupRecord[]) : []);
      req.onerror = () => reject(req.error || new Error('idb_read_failed'));
    });
  } finally {
    db.close();
  }
}

export async function idbGetBackup(id: string): Promise<BrowserBackupRecord | null> {
  const db = await openBrowserDb();
  try {
    return await new Promise<BrowserBackupRecord | null>((resolve, reject) => {
      const tx = db.transaction(IDB_STORE, 'readonly');
      const req = tx.objectStore(IDB_STORE).get(id);
      req.onsuccess = () => resolve((req.result as BrowserBackupRecord) || null);
      req.onerror = () => reject(req.error || new Error('idb_get_failed'));
    });
  } finally {
    db.close();
  }
}

export async function idbPutBackupAndPrune(record: BrowserBackupRecord, removeIds: string[]): Promise<void> {
  const db = await openBrowserDb();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(IDB_STORE, 'readwrite');
      const store = tx.objectStore(IDB_STORE);
      store.put(record);
      for (const id of removeIds) store.delete(id);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error || new Error('idb_write_failed'));
    });
  } finally {
    db.close();
  }
}

export async function idbDeleteBackup(id: string): Promise<void> {
  const db = await openBrowserDb();
  try {
    await new Promise<void>((resolve, reject) => {
      const tx = db.transaction(IDB_STORE, 'readwrite');
      tx.objectStore(IDB_STORE).delete(id);
      tx.oncomplete = () => resolve();
      tx.onerror = () => reject(tx.error || new Error('idb_delete_failed'));
    });
  } finally {
    db.close();
  }
}
