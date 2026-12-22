import { t } from '@/i18n';
import type { ReactNode } from 'react';
import {
  ArrowLeft,
  BookOpen,
  ChartColumn,
  ChevronLeft,
  ChevronRight,
  House,
  SlidersHorizontal,
  Smartphone,
  Tv,
  type LucideIcon,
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
import { getParentShell } from './parent-shell';
import { useIsMobile } from './hooks/use-mobile';
import type { PageId } from './app-route';

export type DeviceLinkState = 'online' | 'reconnecting' | 'offline';

/** 主导航只放围绕孩子的四件事；设备本身的状态与设置从设备名进入，不占页签。 */
const NAV_ITEMS: { id: PageId; title: () => string; icon: LucideIcon }[] = [
  { id: 'remote', title: () => t('v4.navToday'), icon: House },
  { id: 'records', title: () => t('nav.t012'), icon: ChartColumn },
  { id: 'bank', title: () => t('v4.navStudy'), icon: BookOpen },
  { id: 'rules', title: () => t('v4.navRules'), icon: SlidersHorizontal },
];

export const navTitle = (page: PageId) => NAV_ITEMS.find(item => item.id === page)?.title() ?? t('v4.navSettings');

const linkText = (link: DeviceLinkState) =>
  link === 'online' ? t('devices.t035') : link === 'reconnecting' ? t('app.t137') : t('app.t138');

function LinkDot({ link }: { link: DeviceLinkState }) {
  return (
    <span
      aria-hidden="true"
      className={`inline-block size-2 shrink-0 rounded-full ${link === 'online' ? 'bg-status-success' : 'bg-status-warning'}`}
    />
  );
}

/** 手机顶栏的设备入口：圆点说明连接状态，点进去是设备首页；宽屏由侧栏底部承担。 */
export function DeviceEntry({ device, link, onOpen }: { device: any; link: DeviceLinkState; onOpen: () => void }) {
  const DeviceIcon = device?.flavor === 'mobile' ? Smartphone : Tv;
  const name = device?.name || t('nav.t020');
  return (
    <Button
      type="button"
      variant="ghost"
      size="sm"
      className="h-8 min-w-0 gap-1.5 rounded-full px-2.5 text-[13px] font-medium md:hidden"
      aria-label={`${name} · ${linkText(link)}`}
      onClick={onOpen}
    >
      <DeviceIcon className="size-4 shrink-0" />
      <span className="max-w-28 truncate">{name}</span>
      <LinkDot link={link} />
    </Button>
  );
}

export function AppSidebar({
  page,
  go,
  pending,
  device,
  link,
}: {
  page: PageId;
  go: (p: PageId) => void;
  pending: number;
  device: any;
  link: DeviceLinkState;
}) {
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
            {NAV_ITEMS.map(({ id, title, icon: Icon }) => (
              <SidebarMenuItem key={id}>
                <SidebarMenuButton isActive={page === id} tooltip={title()} onClick={() => navigate(id)}>
                  <Icon />
                  <span>{title()}</span>
                </SidebarMenuButton>
                {id === 'records' && pending > 0 && (
                  <SidebarMenuBadge>{pending > 99 ? '99+' : pending}</SidebarMenuBadge>
                )}
              </SidebarMenuItem>
            ))}
          </SidebarMenu>
        </SidebarGroup>
      </SidebarContent>
      <SidebarFooter>
        <SidebarMenu>
          <SidebarMenuItem>
            <SidebarMenuButton
              size="lg"
              isActive={page === 'settings'}
              tooltip={device?.name || t('nav.t020')}
              onClick={() => navigate('settings')}
            >
              <span className="flex size-6 shrink-0 items-center justify-center text-muted-foreground">
                <Tv className="size-[18px]" />
              </span>
              <div className="grid min-w-0 flex-1 text-start text-sm leading-tight">
                <span className="truncate font-semibold">{device?.name || t('nav.t020')}</span>
                <span className="flex min-w-0 items-center gap-1.5 text-xs text-muted-foreground">
                  <LinkDot link={link} />
                  <span className="truncate" title={getHost()}>{linkText(link)} · {getHost()}</span>
                </span>
              </div>
              <ChevronRight className="ms-auto size-4" />
            </SidebarMenuButton>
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
  childMenu,
  childMenuNamed = false,
  children,
}: {
  title: string;
  onBack?: () => void;
  childMenu?: ReactNode;
  /** 孩子菜单带名字时，手机上由它占住标题位置；当前页已由底部导航标明。 */
  childMenuNamed?: boolean;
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
            className="size-8 shrink-0 rounded-full bg-secondary/80"
            aria-label={t('nav.t021')}
            onClick={onBack}
          >
            <ChevronLeft className="size-[18px]" />
          </Button>
        )}
        <h2 className={`min-w-0 truncate text-[15px] font-semibold ${childMenuNamed ? 'sr-only md:not-sr-only' : ''}`}>{title}</h2>
        {childMenu}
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
  return (
    <nav className="bottom-nav" aria-label={t('nav.t022')}>
      {NAV_ITEMS.map(({ id, title, icon: Icon }) => (
        <Button
          key={id}
          type="button"
          variant="ghost"
          aria-current={page === id ? 'page' : undefined}
          onClick={() => go(id)}
        >
          <Icon />
          <span>{title()}</span>
          {id === 'records' && pending > 0 && (
            <Badge className="badge" variant="destructive">
              {pending > 99 ? '99+' : pending}
            </Badge>
          )}
        </Button>
      ))}
    </nav>
  );
}
