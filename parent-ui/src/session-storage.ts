export const SESSION_STORAGE_KEY = 'sotv-panel-session';
const SESSIONS_MAP_KEY = 'sotv-panel-sessions';
const REMEMBER_PREF_KEY = 'sotv-panel-remember';
const MAX_SAVED_HOSTS = 16;

type ParentBridge = {
  getSavedToken?: () => string;
  saveToken?: (token: string) => void;
};

type LocationLike = {
  host: string;
  protocol: string;
  port: string;
  pathname: string;
};

function bridge(): ParentBridge | null {
  if (typeof window === 'undefined') return null;
  return ((window as unknown as { StudyOnTVParent?: ParentBridge }).StudyOnTVParent) ?? null;
}

function nativeSessionBridge(): ParentBridge | null {
  const b = bridge();
  return b && typeof b.getSavedToken === 'function' && typeof b.saveToken === 'function' ? b : null;
}

export function normalizeHostKey(raw: string): string {
  const trimmed = raw.trim();
  if (!trimmed) return '';
  const hasHttps = /^https:\/\//i.test(trimmed);
  const clean = trimmed.replace(/^https?:\/\//i, '').replace(/\/.*$/, '').toLowerCase();
  if (!clean) return '';
  return hasHttps ? `https://${clean}` : clean;
}

function readSessionsMap(): Record<string, string> {
  try {
    if (typeof localStorage === 'undefined') return {};
    const parsed = JSON.parse(localStorage.getItem(SESSIONS_MAP_KEY) || '{}');
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
    const out: Record<string, string> = {};
    for (const [k, v] of Object.entries(parsed)) {
      if (typeof v === 'string' && v.trim()) out[k] = v.trim();
    }
    return out;
  } catch {
    return {};
  }
}

function writeSessionsMap(map: Record<string, string>) {
  try {
    if (typeof localStorage === 'undefined') return;
    const entries = Object.entries(map).slice(-MAX_SAVED_HOSTS);
    localStorage.setItem(SESSIONS_MAP_KEY, JSON.stringify(Object.fromEntries(entries)));
  } catch {}
}

export function getRememberPreference(): boolean {
  try {
    if (typeof localStorage === 'undefined') return true;
    return localStorage.getItem(REMEMBER_PREF_KEY) !== '0';
  } catch {
    return true;
  }
}

export function setRememberPreference(remember: boolean) {
  try {
    if (typeof localStorage === 'undefined') return;
    localStorage.setItem(REMEMBER_PREF_KEY, remember ? '1' : '0');
  } catch {}
}

export function getSavedTokenForHost(host: string): string {
  const key = normalizeHostKey(host);
  if (!key) return '';
  const map = readSessionsMap();
  if (map[key]) return map[key];
  try {
    if (typeof localStorage === 'undefined') return '';
    const v = JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) || 'null');
    if (v?.token && v?.host && normalizeHostKey(v.host) === key) return String(v.token);
  } catch {}
  return '';
}

export function saveHostSession(host: string, token: string, remember = true) {
  const key = normalizeHostKey(host);
  if (!remember || !token) {
    forgetHostSession(host);
    return;
  }
  // 独立家长端 App 只把会话交给原生加密存储，不在 WebView localStorage 留明文副本。
  const native = nativeSessionBridge();
  if (native) {
    let saved = false;
    try {
      native.saveToken!(token);
      saved = true;
    } catch {}
    // 原生存储可用但写入失败时也不退回明文 localStorage；用户重新登录即可恢复。
    clearLocalHostSessions(host);
    if (saved) return;
    return;
  }
  try {
    if (typeof localStorage !== 'undefined' && key) {
      localStorage.setItem(SESSION_STORAGE_KEY, JSON.stringify({ host, token }));
      const map = readSessionsMap();
      delete map[key];
      map[key] = token;
      writeSessionsMap(map);
    }
  } catch {}
  try {
    bridge()?.saveToken?.(token);
  } catch {}
}

function clearLocalHostSessions(host?: string) {
  const key = host ? normalizeHostKey(host) : '';
  try {
    if (typeof localStorage !== 'undefined') {
      if (key) {
        const map = readSessionsMap();
        if (key in map) {
          delete map[key];
          writeSessionsMap(map);
        }
        const single = JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) || 'null');
        if (!single || !single.host || normalizeHostKey(single.host) === key) {
          localStorage.removeItem(SESSION_STORAGE_KEY);
        }
      } else {
        localStorage.removeItem(SESSION_STORAGE_KEY);
      }
    }
  } catch {}
}

export function forgetHostSession(host?: string) {
  clearLocalHostSessions(host);
  try {
    bridge()?.saveToken?.('');
  } catch {}
}

export function restoreInitialSession(
  loc: LocationLike | undefined = typeof location !== 'undefined' ? location : undefined,
): { host: string; token: string } | null {
  const isDevServer = loc?.port === '5173';
  const isServedByDevice =
    !!loc && !isDevServer && loc.protocol.startsWith('http') && !!loc.host && loc.pathname.startsWith('/admin');

  try {
    if (isServedByDevice && loc) {
      const native = nativeSessionBridge();
      if (native) {
        const nativeToken = native.getSavedToken!()?.trim() || '';
        // 旧版本写在 localStorage 的会话副本迁移到原生加密存储后立即清除。
        const legacy = getSavedTokenForHost(loc.host);
        if (!nativeToken && legacy) {
          try {
            native.saveToken!(legacy);
          } catch {}
        }
        const token = native.getSavedToken!()?.trim() || '';
        clearLocalHostSessions(loc.host);
        return token ? { host: loc.host, token } : null;
      }
      const fromMap = getSavedTokenForHost(loc.host);
      if (fromMap) return { host: loc.host, token: fromMap };

      const single =
        typeof localStorage !== 'undefined'
          ? JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) || 'null')
          : null;
      if (single?.token && single?.host && !/^https:\/\//i.test(single.host)) {
        return { host: loc.host, token: String(single.token) };
      }

      return null;
    }

    if (typeof localStorage === 'undefined') return null;
    const single = JSON.parse(localStorage.getItem(SESSION_STORAGE_KEY) || 'null');
    if (single?.token && single?.host) {
      return { host: String(single.host), token: String(single.token) };
    }
  } catch {}
  return null;
}
