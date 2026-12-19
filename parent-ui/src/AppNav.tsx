import { t } from '@/i18n';
import type { ReactNode } from 'react';
import {
  ArrowLeft,
  BookOpen,
  ChartColumn,
  ChevronLeft,
  ChevronsUpDown,
  House,
  Settings,
  SlidersHorizontal,
  Tv,
} from 'lucide-react';
import { Button } from '@/components/ui/button';
import { Badge } from '@/components/ui/badge';
import { Separator } from '@/components/ui/separator';
import {
  Sidebar,
  SidebarContent,
  SidebarFooter,
  SidebarGroup,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuBadge,
  SidebarMenuButton,
  SidebarMenuItem,
  SidebarRail,
  SidebarTrigger,
  useSidebar,
} from '@/components/ui/sidebar';
import { getHost } from './api';
import { DeviceMenu, getParentShell, useUnifiedParentTopBar } from './DeviceMenu';
import { useIsMobile } from './hooks/use-mobile';

export { DeviceMenu, getParentShell, useUnifiedParentTopBar };

export type PageId = 'remote' | 'bank' | 'rules' | 'settings' | 'records';

const PRIMARY_PAGES: PageId[] = ['remote', 'bank', 'rules', 'settings'];

export const pages: {
  id: PageId;
  title: string;
  short: string;
  icon: any;
}[] = [
  { id: 'remote', get title() { return t('v4.navToday'); }, get short() { return t('v4.navToday'); }, icon: House },
  { id: 'bank', get title() { return t('v4.navStudy'); }, get short() { return t('v4.navStudy'); }, icon: BookOpen },
  { id: 'rules', get title() { return t('v4.navRules'); }, get short() { return t('v4.navRules'); }, icon: SlidersHorizontal },
  { id: 'settings', get title() { return t('v4.navSettings'); }, get short() { return t('v4.navSettings'); }, icon: Settings },
  { id: 'records', get title() { return t('nav.t011'); }, get short() { return t('nav.t012'); }, icon: ChartColumn },
];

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
  const { isMobile, setOpenMobile } = useSidebar();
  const navPage: PageId = page === 'records' ? 'remote' : page;
  const navigate = (p: PageId) => {
    go(p);
    if (isMobile) setOpenMobile(false);
  };
  return (
    <Sidebar collapsible="icon" variant="sidebar">
      <SidebarHeader>
        <SidebarMenu>
          <SidebarMenuItem>
            <SidebarMenuButton size="lg" onClick={() => navigate('remote')} tooltip={t('brand.name')}>
              <div className="grid flex-1 text-start text-sm leading-tight">
                <span className="truncate font-semibold">{t('brand.name')}</span>
                <span className="truncate text-xs text-muted-foreground">{t('nav.t019')}</span>
              </div>
            </SidebarMenuButton>
          </SidebarMenuItem>
        </SidebarMenu>
      </SidebarHeader>
      <SidebarContent>
        <SidebarGroup>
          <SidebarMenu>
            {PRIMARY_PAGES.map((id) => {
              const p = pages.find((x) => x.id === id)!;
              return (
                <SidebarMenuItem key={id}>
                  <SidebarMenuButton isActive={navPage === id} tooltip={p.title} onClick={() => navigate(id)}>
                    <p.icon />
                    <span>{p.title}</span>
                  </SidebarMenuButton>
                  {id === 'bank' && pending > 0 && (
                    <SidebarMenuBadge>{pending > 99 ? '99+' : pending}</SidebarMenuBadge>
                  )}
                </SidebarMenuItem>
              );
            })}
          </SidebarMenu>
        </SidebarGroup>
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
                  <span className="truncate font-semibold">{device?.name || t('nav.t020')}</span>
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

export function Header({
  title,
  onBack,
  showBackOnDesktop = false,
  children,
}: {
  title: string;
  onBack?: () => void;
  showBackOnDesktop?: boolean;
  children: ReactNode;
}) {
  const isMobile = useIsMobile();
  const shell = getParentShell();
  const hasLeftControl = !!shell?.closeConsole || !isMobile;
  return (
    <header className="app-header sticky top-0 z-30 h-11">
      <div className="app-header-inner relative flex h-full items-center gap-1.5 px-2.5 sm:gap-2 sm:px-3 md:px-5">
        {hasLeftControl && (
          <div className={onBack ? 'hidden items-center gap-2 xl:flex' : 'flex items-center gap-2'}>
            {shell?.closeConsole ? (
              <Button
                variant="ghost"
                size="icon"
                className="size-8 shrink-0"
                aria-label={t('login.backDevices')}
                onClick={() => shell.closeConsole?.()}
              >
                <ArrowLeft className="size-[18px]" />
              </Button>
            ) : (
              <>
                <SidebarTrigger variant="ghost" />
                <Separator orientation="vertical" className="h-5" />
              </>
            )}
          </div>
        )}
        {onBack && (
          <Button
            variant="ghost"
            size="icon"
            className={`size-8 shrink-0 rounded-full bg-secondary/80${showBackOnDesktop ? '' : ' xl:hidden'}`}
            aria-label={t('nav.t021')}
            onClick={onBack}
          >
            <ChevronLeft className="size-[18px]" />
          </Button>
        )}
        <h2 className="min-w-0 flex-1 truncate text-[15px] font-semibold">{title}</h2>
        <div className="ms-auto flex shrink-0 items-center gap-0.5 sm:gap-1">{children}</div>
      </div>
    </header>
  );
}

export function BottomNav({
  page,
  go,
  pending,
}: {
  page: PageId;
  go: (p: PageId) => void;
  pending: number;
}) {
  const navPage: PageId = page === 'records' ? 'remote' : page;
  return (
    <nav className="bottom-nav" aria-label={t('nav.t022')}>
      {PRIMARY_PAGES.map((id) => {
        const p = pages.find((x) => x.id === id)!;
        return (
          <Button
            key={p.id}
            type="button"
            variant="ghost"
            aria-current={navPage === p.id ? 'page' : undefined}
            onClick={() => go(p.id)}
          >
            <p.icon />
            <span>{p.short}</span>
            {p.id === 'bank' && pending > 0 && (
              <Badge className="badge" variant="destructive">
                {pending > 99 ? '99+' : pending}
              </Badge>
            )}
          </Button>
        );
      })}
    </nav>
  );
}
