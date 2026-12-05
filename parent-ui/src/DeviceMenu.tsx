import { useEffect, useState, type ReactNode } from 'react';
import {
  Copy,
  LogOut,
  MonitorSmartphone,
  Pin,
  RefreshCw,
  ShieldCheck,
  Trash2,
  Wrench,
} from 'lucide-react';
import { toast } from 'sonner';
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from '@/components/ui/dropdown-menu';
import { getHost } from './api';
import { copyText } from './lib/clipboard';

export interface ParentShellBridge {
  closeConsole?: () => void;
  setNativeTopBarVisible?: (visible: boolean) => void;
  canDebugCapture?: () => boolean;
  openDebugCapture?: (page: string) => void;
  openAdbFix?: () => void;
  openAdbInstall?: () => void;
  isPinned?: () => boolean;
  togglePin?: () => boolean;
  removeDevice?: () => void;
}

export function getParentShell(): ParentShellBridge | null {
  const b = (window as unknown as { StudyOnTVParent?: ParentShellBridge }).StudyOnTVParent;
  return b && typeof b.setNativeTopBarVisible === 'function' ? b : null;
}

/** 在独立家长端 App WebView 中隐藏重复的原生顶栏，统一由本页单顶栏承载返回与操作。 */
export function useUnifiedParentTopBar() {
  const shell = getParentShell();
  useEffect(() => {
    if (!shell) return;
    try {
      shell.setNativeTopBarVisible?.(false);
    } catch {}
    return () => {
      try {
        shell.setNativeTopBarVisible?.(true);
      } catch {}
    };
  }, [shell]);
  return shell;
}

export function DeviceMenu({
  device,
  logout,
  children,
  side = 'bottom',
}: {
  device: any;
  logout: () => void;
  children: ReactNode;
  side?: 'right' | 'bottom';
}) {
  const shell = getParentShell();
  const [pinned, setPinned] = useState(() => {
    try {
      return !!shell?.isPinned?.();
    } catch {
      return false;
    }
  });
  const handleCopyUrl = async () => {
    const url = location.href.split('#')[0];
    const ok = await copyText(url);
    toast[ok ? 'success' : 'error'](ok ? `已复制 ${url}` : '复制失败');
  };
  const handleTogglePin = () => {
    try {
      const next = !!shell?.togglePin?.();
      setPinned(next);
      toast.success(next ? '已置顶设备' : '已取消置顶');
    } catch {}
  };
  return (
    <DropdownMenu modal={false}>
      <DropdownMenuTrigger asChild>{children}</DropdownMenuTrigger>
      <DropdownMenuContent className="min-w-56 rounded-xl" side={side} align="end" sideOffset={4}>
        <DropdownMenuLabel className="font-normal">
          <div className="grid text-sm leading-tight">
            <span className="font-semibold">{device?.name || '被控设备'}</span>
            <span className="text-xs text-muted-foreground">
              {device ? `${device.flavor === 'tv' ? '电视版' : '手机 / 平板版'} v${device.version}` : getHost()}
            </span>
          </div>
        </DropdownMenuLabel>
        <DropdownMenuSeparator />
        {shell && (
          <>
            {shell.openAdbFix && (
              <DropdownMenuItem onClick={() => shell.openAdbFix?.()}>
                <ShieldCheck />
                修复权限
              </DropdownMenuItem>
            )}
            {shell.openAdbInstall && (
              <DropdownMenuItem onClick={() => shell.openAdbInstall?.()}>
                <Wrench />
                重装 / 升级
              </DropdownMenuItem>
            )}
            {shell.togglePin && (
              <DropdownMenuItem onClick={handleTogglePin}>
                <Pin />
                {pinned ? '取消置顶' : '置顶设备'}
              </DropdownMenuItem>
            )}
            <DropdownMenuItem onClick={() => location.reload()}>
              <RefreshCw />
              刷新页面
            </DropdownMenuItem>
            <DropdownMenuItem onClick={handleCopyUrl}>
              <Copy />
              复制管理网址
            </DropdownMenuItem>
            <DropdownMenuSeparator />
          </>
        )}
        <DropdownMenuItem onClick={() => { location.hash = '/devices'; }}>
          <MonitorSmartphone />
          切换或同步设备
        </DropdownMenuItem>
        <DropdownMenuItem onClick={logout} variant="destructive">
          <LogOut />
          退出登录
        </DropdownMenuItem>
        {shell?.removeDevice && (
          <DropdownMenuItem onClick={() => shell.removeDevice?.()} variant="destructive">
            <Trash2 />
            从列表移除设备
          </DropdownMenuItem>
        )}
      </DropdownMenuContent>
    </DropdownMenu>
  );
}
