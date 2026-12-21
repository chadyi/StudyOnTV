export interface DeviceVersionSnapshot {
  version?: string;
  versionCode?: number;
  runtimeVersion?: string;
  runtimeCode?: number;
  runtimeSource?: string;
}

type StoredVersion = {
  appCode: number;
  runtimeCode: number;
  appVer: string;
  runtimeVer: string;
};

const KEY_PREFIX = 'sotv.seenVersion.';

function hasPriorPanelPrefs(storage: Storage): boolean {
  try {
    for (let i = 0; i < storage.length; i++) {
      const k = storage.key(i);
      if (k && k.startsWith('studyontv.view.')) return true;
    }
  } catch {
    // 忽略存储受限异常
  }
  return false;
}

/**
 * 对比当前设备版本号与本浏览器上次记录的版本号：
 * 仅在主包 versionCode 或热更内核 runtimeCode 严格递增时返回 true，
 * 并立即写入最新版本号，确保每次升级只弹出一次提示且回滚/首次安装不误弹。
 */
export function consumeUpgradeNotice(
  host: string,
  device: DeviceVersionSnapshot | null | undefined,
  storage: Storage | null = typeof window !== 'undefined' ? window.localStorage : null,
): boolean {
  if (!device || !storage) return false;
  const appCode = Math.max(0, Number(device.versionCode) || 0);
  const runtimeCode = Math.max(0, Number(device.runtimeCode) || 0);
  if (appCode === 0 && runtimeCode === 0) return false;

  const key = KEY_PREFIX + (host.trim() || 'default');
  const next: StoredVersion = {
    appCode,
    runtimeCode,
    appVer: String(device.version || ''),
    runtimeVer: String(device.runtimeVersion || ''),
  };

  let prev: StoredVersion | null = null;
  try {
    const raw = storage.getItem(key);
    if (raw) {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object') {
        prev = {
          appCode: Math.max(0, Number(parsed.appCode) || 0),
          runtimeCode: Math.max(0, Number(parsed.runtimeCode) || 0),
          appVer: String(parsed.appVer || ''),
          runtimeVer: String(parsed.runtimeVer || ''),
        };
      }
    }
  } catch {
    prev = null;
  }

  let upgraded = false;
  if (prev) {
    upgraded =
      next.appCode > prev.appCode ||
      (next.appCode === prev.appCode && next.runtimeCode > prev.runtimeCode);
  } else if (device.runtimeSource === 'hot' && hasPriorPanelPrefs(storage)) {
    // 老用户从引入本提示前的版本热更上来，仅此一次提示已升级
    upgraded = true;
  }

  try {
    storage.setItem(key, JSON.stringify(next));
  } catch {
    // 隐私模式写入失败时不重复弹窗
    return false;
  }
  return upgraded;
}
