/**
 * 悬浮锁屏层内兜底加载 /admin/?overlay_fallback=1 时的安全与返回键桥接：
 * 1. 解锁收起悬浮窗时（宿主调用 window.SOTV_PAUSE），立即跳回 /#/lock 并通知内核退出兜底态，
 *    避免旧底座 60 秒 WebView 缓存再次露出管理页；
 * 2. 旧底座悬浮层会把返回键/确定键转发到 window.TV，在此承接返回键退出回锁屏页与确定键触发提交。
 */
export function isOverlayFallbackMode(search: string): boolean {
  const s = String(search || '');
  if (!s) return false;
  try {
    if (typeof URLSearchParams === 'function') {
      return new URLSearchParams(s).get('overlay_fallback') === '1';
    }
  } catch {
    // 老旧 WebView 缺少 URLSearchParams 时走下方正则兜底，绝不静默返回 false 放行持久化
  }
  return /(?:^|[?&])overlay_fallback=1(?:&|$)/.test(s);
}

/** 锁屏兜底入口与学习页共享 WebView 存储，必须强制重验密码且绝不写入免密登录态。 */
export function shouldRestoreOverlaySession(search: string): boolean {
  return !isOverlayFallbackMode(search);
}

export function shouldPersistOverlaySession(search: string): boolean {
  return !isOverlayFallbackMode(search);
}

export function shouldExitOverlayAdminOnBack(pathname: string, hash: string, historyLength: number): boolean {
  const cleanHash = (hash || '').replace(/^#\/?/, '').trim();
  if (cleanHash.length > 0 && cleanHash !== 'remote' && cleanHash !== 'login') return false;
  if (pathname && !pathname.endsWith('/admin/') && !pathname.endsWith('/admin')) return false;
  return historyLength <= 2;
}

export function installOverlayFallbackBridge(onExit?: () => void): void {
  if (typeof window === 'undefined' || !isOverlayFallbackMode(window.location.search)) return;
  const win = window as unknown as {
    SOTVNative?: { runtimeCall?: (action: string, payload: string) => string };
    SOTV_PAUSE?: () => void;
    SOTV_RESUME?: () => void;
    TV?: { move?: () => boolean; select?: () => void; back?: () => void };
  };
  let exited = false;
  const exitToLock = () => {
    if (exited) return;
    exited = true;
    try { onExit?.(); } catch {}
    try { win.SOTVNative?.runtimeCall?.('exitOverlayAdmin', ''); } catch {}
    window.location.replace('/#/lock');
  };
  win.SOTV_PAUSE = exitToLock;
  win.SOTV_RESUME = () => {};
  win.TV = {
    move: () => false,
    select: () => {
      const el = document.activeElement as HTMLElement | null;
      if (el && typeof el.click === 'function') el.click();
    },
    back: () => {
      if (shouldExitOverlayAdminOnBack(window.location.pathname, window.location.hash, window.history.length)) {
        exitToLock();
      } else {
        window.history.back();
      }
    },
  };
}
