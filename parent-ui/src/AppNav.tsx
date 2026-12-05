import { useEffect, useState, type ReactNode } from 'react';
import {
  ArrowLeft,
  BookOpen,
  BookX,
  ChartColumn,
  ChevronsUpDown,
  ClipboardCheck,
  Copy,
  House,
  LayoutGrid,
  Leaf,
  LogOut,
  MonitorSmartphone,
  RefreshCw,
  Settings,
  SlidersHorizontal,
  Tv,
} from 'lucide-react';
import { toast } from 'sonner';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';
import { Separator } from '@/components/ui/separator';
import { Sheet, SheetContent, SheetHeader, SheetTitle } from '@/components/ui/sheet';
import {
  Sidebar,
  SidebarContent,
  SidebarFooter,
  SidebarGroup,
  SidebarGroupLabel,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuBadge,
  SidebarMenuButton,
  SidebarMenuItem,
  SidebarRail,
  SidebarTrigger,
  useSidebar,
} from '@/components/ui/sidebar';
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
import { useIsMobile } from './hooks/use-mobile';

export type PageId =
  | 'remote'
  | 'rules'
  | 'bank'
  | 'wrong'
  | 'grading'
  | 'records'
  | 'devices'
  | 'settings';

export const pages: {
  id: PageId;
  title: string;
  short: string;
  icon: any;
  description: string;
}[] = [
  { id: 'remote', title: '首页', short: '首页', icon: House, description: '状态、学习模式与今日概览' },
  { id: 'grading', title: '作答批改', short: '批改', icon: ClipboardCheck, description: '处理待批作业' },
  { id: 'bank', title: '题库', short: '题库', icon: BookOpen, description: '题目、分类与导入导出' },
  { id: 'wrong', title: '错题库', short: '错题', icon: BookX, description: '错题沉淀、筛选与一键加练' },
  { id: 'rules', title: '学习计划', short: '计划', icon: SlidersHorizontal, description: '背诵模式、范围、时段与奖励' },
  { id: 'records', title: '学情与记录', short: '学情', icon: ChartColumn, description: '薄弱项诊断、记忆曲线与使用时长' },
  { id: 'devices', title: '多设备', short: '设备', icon: MonitorSmartphone, description: '局域网多设备发现与批量同步' },
  { id: 'settings', title: '设置', short: '设置', icon: Settings, description: '设备、孩子、朗读与系统设置' },
];

interface ParentShellBridge {
  closeConsole?: () => void;
  setNativeTopBarVisible?: (visible: boolean) => void;
  canDebugCapture?: () => boolean;
  openDebugCapture?: (page: string) => void;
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

export function AppSidebar({
  page,
  go,
  pending,
  device,
  logout,
}: {
  page: PageId;
  go: (p: PageId) => void;
  pending: number;
  device: any;
  logout: () => void;
}) {
  const groups: [string, PageId[]][] = [
    ['学习', ['remote', 'rules', 'bank', 'wrong', 'grading', 'records']],
    ['系统', ['devices', 'settings']],
  ];
  const { isMobile, setOpenMobile } = useSidebar();
  const navigate = (p: PageId) => {
    go(p);
    if (isMobile) setOpenMobile(false);
  };
  return (
    <Sidebar collapsible="icon" variant="sidebar">
      <SidebarHeader>
        <SidebarMenu>
          <SidebarMenuItem>
            <SidebarMenuButton size="lg" onClick={() => navigate('remote')} tooltip="题了个题">
              <span className="brand-icon size-8">
                <Leaf className="size-4" />
              </span>
              <div className="grid flex-1 text-start text-sm leading-tight">
                <span className="truncate font-semibold">题了个题</span>
                <span className="truncate text-xs text-muted-foreground">家长管理</span>
              </div>
            </SidebarMenuButton>
          </SidebarMenuItem>
        </SidebarMenu>
      </SidebarHeader>
      <SidebarContent>
        {groups.map(([label, ids]) => (
          <SidebarGroup key={label}>
            <SidebarGroupLabel>{label}</SidebarGroupLabel>
            <SidebarMenu>
              {ids.map((id) => {
                const p = pages.find((x) => x.id === id)!;
                return (
                  <SidebarMenuItem key={id}>
                    <SidebarMenuButton isActive={page === id} tooltip={p.title} onClick={() => navigate(id)}>
                      <p.icon />
                      <span>{p.title}</span>
                    </SidebarMenuButton>
                    {id === 'grading' && pending > 0 && <SidebarMenuBadge>{pending}</SidebarMenuBadge>}
                  </SidebarMenuItem>
                );
              })}
            </SidebarMenu>
          </SidebarGroup>
        ))}
      </SidebarContent>
      <SidebarFooter>
        <SidebarMenu>
          <SidebarMenuItem>
            <DeviceMenu device={device} logout={logout} side="right">
              <SidebarMenuButton size="lg" className="data-[state=open]:bg-sidebar-accent">
                <span className="flex size-8 items-center justify-center text-muted-foreground">
                  <Tv className="size-[18px]" />
                </span>
                <div className="grid flex-1 text-start text-sm leading-tight">
                  <span className="truncate font-semibold">{device?.name || '被控设备'}</span>
                  <span className="truncate text-xs text-muted-foreground">
                    <span className="me-1.5 inline-block size-1.5 rounded-full bg-emerald-500" />
                    {getHost()}
                  </span>
                </div>
                <ChevronsUpDown className="ms-auto size-4" />
              </SidebarMenuButton>
            </DeviceMenu>
          </SidebarMenuItem>
        </SidebarMenu>
      </SidebarFooter>
      <SidebarRail />
    </Sidebar>
  );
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
  const handleCopyUrl = async () => {
    const url = location.href.split('#')[0];
    const ok = await copyText(url);
    toast[ok ? 'success' : 'error'](ok ? `已复制 ${url}` : '复制失败');
  };
  return (
    <DropdownMenu modal={false}>
      <DropdownMenuTrigger asChild>{children}</DropdownMenuTrigger>
      <DropdownMenuContent className="min-w-56 rounded-lg" side={side} align="end" sideOffset={4}>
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
          断开并重新连接
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

export function Header({ title, children }: { title: string; children: ReactNode }) {
  const isMobile = useIsMobile();
  const shell = getParentShell();
  return (
    <header className="app-header sticky top-0 z-30 h-10">
      <div className="app-header-inner relative flex h-full items-center gap-2 px-3 md:px-5">
        {shell?.closeConsole ? (
          <Button
            variant="ghost"
            size="icon"
            className="size-8 shrink-0"
            aria-label="返回设备列表"
            onClick={() => shell.closeConsole?.()}
          >
            <ArrowLeft className="size-[18px]" />
          </Button>
        ) : !isMobile ? (
          <>
            <SidebarTrigger variant="ghost" />
            <Separator orientation="vertical" className="h-5" />
          </>
        ) : (
          <span className="flex md:hidden">
            <span className="brand-icon size-7">
              <Leaf className="size-4" />
            </span>
          </span>
        )}
        <h2 className="truncate text-sm font-semibold">{title}</h2>
        <div className="ms-auto flex items-center gap-1">{children}</div>
      </div>
    </header>
  );
}

const MOBILE_PRIMARY_PAGES: PageId[] = ['remote', 'bank', 'rules', 'records'];
const MOBILE_MORE_PAGES: PageId[] = ['grading', 'wrong', 'devices', 'settings'];

export function BottomNav({
  page,
  go,
  pending,
}: {
  page: PageId;
  go: (p: PageId) => void;
  pending: number;
}) {
  const [moreOpen, setMoreOpen] = useState(false);
  const moreActive = MOBILE_MORE_PAGES.includes(page);
  return (
    <>
      <nav className="bottom-nav" aria-label="主导航">
        {MOBILE_PRIMARY_PAGES.map((id) => {
          const p = pages.find((x) => x.id === id)!;
          return (
            <Button
              key={p.id}
              type="button"
              variant="ghost"
              aria-current={page === p.id ? 'page' : undefined}
              onClick={() => go(p.id)}
            >
              <p.icon />
              <span>{p.short}</span>
            </Button>
          );
        })}
        <Button
          type="button"
          variant="ghost"
          aria-current={moreActive ? 'page' : undefined}
          onClick={() => setMoreOpen(true)}
        >
          <LayoutGrid />
          <span>更多</span>
          {pending > 0 && (
            <Badge className="badge" variant="destructive">
              {pending > 99 ? '99+' : pending}
            </Badge>
          )}
        </Button>
      </nav>
      <Sheet open={moreOpen} onOpenChange={setMoreOpen}>
        <SheetContent side="bottom" className="rounded-t-2xl px-4 pb-6 pt-4">
          <SheetHeader className="pb-3 text-left">
            <SheetTitle className="text-base">更多功能</SheetTitle>
          </SheetHeader>
          <div className="grid grid-cols-2 gap-2.5">
            {MOBILE_MORE_PAGES.map((id) => {
              const p = pages.find((x) => x.id === id)!;
              const active = page === id;
              return (
                <button
                  key={id}
                  type="button"
                  onClick={() => {
                    setMoreOpen(false);
                    go(id);
                  }}
                  className={`flex items-center gap-3 rounded-xl px-3.5 py-3 text-left transition-colors ${
                    active ? 'bg-primary/10 text-primary' : 'bg-muted/50 text-foreground active:bg-muted'
                  }`}
                >
                  <p.icon className="size-[18px] shrink-0" />
                  <span className="min-w-0 flex-1 truncate text-sm font-medium">{p.title}</span>
                  {id === 'grading' && pending > 0 && (
                    <Badge variant="destructive" className="h-5 min-w-5 px-1.5 text-[11px]">
                      {pending > 99 ? '99+' : pending}
                    </Badge>
                  )}
                </button>
              );
            })}
          </div>
        </SheetContent>
      </Sheet>
    </>
  );
}
