import { api } from '@/api';
import { nextBackupBackoffAfterFailure, type BackupFailureBackoff } from './local-backup-policy';

export type BackupApiCaller = (path: string, method?: string, body?: any, timeoutMs?: number) => Promise<any>;

const BACKUP_BACKOFF_KEY = 'sotv_local_backup_backoff_v1';
const DEFAULT_BACKUP_PAGE_SIZE = 60;
const FALLBACK_BACKUP_PAGE_SIZE = 15;
const MAX_BACKUP_PAGES = 1000;

const memoryBackoffByDevice: Record<string, BackupFailureBackoff> = {};

function readBackoffMap(): Record<string, BackupFailureBackoff> {
  const merged: Record<string, BackupFailureBackoff> = { ...memoryBackoffByDevice };
  if (typeof window === 'undefined') return merged;
  try {
    const raw = window.localStorage.getItem(BACKUP_BACKOFF_KEY);
    if (!raw) return merged;
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed === 'object') {
      for (const [k, v] of Object.entries(parsed)) {
        const entry = v as any;
        const failures = Number(entry?.failures);
        const nextRetryAt = Number(entry?.nextRetryAt);
        if (k && Number.isFinite(failures) && failures > 0 && Number.isFinite(nextRetryAt) && nextRetryAt > 0) {
          const prev = merged[k];
          if (!prev || nextRetryAt > prev.nextRetryAt) {
            merged[k] = { failures, nextRetryAt };
          }
        }
      }
    }
  } catch {
    /* 隐私模式可能禁用 localStorage，降级使用内存退避表 */
  }
  return merged;
}

function writeBackoffMap(map: Record<string, BackupFailureBackoff>): void {
  for (const key of Object.keys(memoryBackoffByDevice)) delete memoryBackoffByDevice[key];
  for (const [k, v] of Object.entries(map)) memoryBackoffByDevice[k] = v;
  if (typeof window === 'undefined') return;
  try {
    if (Object.keys(map).length === 0) window.localStorage.removeItem(BACKUP_BACKOFF_KEY);
    else window.localStorage.setItem(BACKUP_BACKOFF_KEY, JSON.stringify(map));
  } catch {
    /* 忽略 localStorage 不可写异常 */
  }
}

export function getAutoBackupBackoff(deviceKey: string): BackupFailureBackoff | undefined {
  return readBackoffMap()[deviceKey];
}

export function clearAutoBackupBackoff(deviceKey?: string): void {
  const map = readBackoffMap();
  if (!deviceKey) {
    writeBackoffMap({});
    return;
  }
  if (deviceKey in map) {
    delete map[deviceKey];
    writeBackoffMap(map);
  }
}

export function recordAutoBackupFailure(deviceKey: string, nowMs = Date.now()): BackupFailureBackoff {
  const map = readBackoffMap();
  const next = nextBackupBackoffAfterFailure(map[deviceKey], nowMs);
  map[deviceKey] = next;
  writeBackoffMap(map);
  return next;
}

/**
 * 分页拉取整机备份：先拉不含题库的元信息快照，再按页拉取题库并去重拼接，
 * 避免电视端单次 JSONObject.toString() 一次性分配数十至上百 MB 触发 OOM。
 */
export async function fetchFullBackupPaginated(
  fetchApi: BackupApiCaller = api,
  options?: { pageSize?: number; fallbackPageSize?: number },
): Promise<any> {
  const meta = await fetchApi('/api/backup?includeQuestions=0', 'GET', undefined, 60000);
  if (!meta || typeof meta !== 'object' || Array.isArray(meta)) {
    throw new Error('备份数据格式不正确');
  }
  if (meta.includeQuestions === true && Array.isArray(meta.questions) && meta.questions.length > 0) {
    return meta;
  }
  const initialPageSize = Math.max(1, Math.min(200, Math.floor(options?.pageSize || DEFAULT_BACKUP_PAGE_SIZE)));
  const fallbackPageSize = Math.max(1, Math.min(initialPageSize, Math.floor(options?.fallbackPageSize || FALLBACK_BACKUP_PAGE_SIZE)));
  let pageSize = initialPageSize;
  let offset = 0;
  let total = Infinity;
  let pages = 0;
  const seenIds = new Set<string>();
  const questions: any[] = [];

  while (offset < total && pages < MAX_BACKUP_PAGES) {
    let page: any;
    try {
      page = await fetchApi(
        `/api/questions?all=1&inlineMedia=1&sort=oldest&limit=${pageSize}&offset=${offset}`,
        'GET',
        undefined,
        60000,
      );
    } catch (err) {
      if (pageSize > fallbackPageSize) {
        pageSize = fallbackPageSize;
        continue;
      }
      throw err;
    }
    pages += 1;
    const rawItems = Array.isArray(page?.items) ? page.items : [];
    const reportedTotal = Number(page?.total);
    if (Number.isFinite(reportedTotal) && reportedTotal >= 0) total = reportedTotal;
    for (const raw of rawItems) {
      if (!raw || typeof raw !== 'object') continue;
      const id = typeof raw.id === 'string' ? raw.id : '';
      if (id && seenIds.has(id)) continue;
      if (id) seenIds.add(id);
      const { stats: _stats, ...clean } = raw;
      questions.push(clean);
    }
    offset += rawItems.length;
    if (rawItems.length === 0 || rawItems.length < pageSize) break;
  }

  return { ...meta, includeQuestions: true, questions };
}
