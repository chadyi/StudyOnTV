import { t } from '@/i18n';
import { useEffect, useSyncExternalStore } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Bot, Gamepad2, Info, MonitorSmartphone, ShieldCheck, Tv, Users, type LucideIcon } from 'lucide-react';
import { api } from './api';
import type { PageId, SectionId } from './app-route';
import ChildrenPanel from './ChildrenPanel';
import DeviceActionRows from './components/device/DeviceActionRows';
import DeviceStatusRow from './components/device/DeviceStatusRow';
import AboutSettings from './components/settings/AboutSettings';
import AiBankSettings from './components/settings/AiBankSettings';
import DeviceSettings from './components/settings/DeviceSettings';
import SecuritySettings from './components/settings/SecuritySettings';
import { Tabs, TabsList, TabsTrigger } from '@/components/ui/tabs';
import { ListGroup, ListRow, ListFocusContext } from '@/components/ui/list';

type Section = { id: SectionId; title: string; icon: LucideIcon };

const CHILDREN_SECTION: Section = { id: 'children', get title() { return t('children.t023'); }, icon: Users };

/** 设备首页列出的分区；孩子档案从顶栏的孩子菜单进入，不混在设备里。 */
const DEVICE_SECTIONS: Section[] = [
  { id: 'device', get title() { return t('v4.settingsDevice'); }, icon: Tv },
  { id: 'ai', get title() { return t('v4.settingsAi'); }, icon: Bot },
  { id: 'security', get title() { return t('v4.settingsSecurity'); }, icon: ShieldCheck },
  { id: 'about', get title() { return t('v4.settingsAboutUpdate'); }, icon: Info },
];

export const sectionTitle = (id: SectionId) =>
  [CHILDREN_SECTION, ...DEVICE_SECTIONS].find(section => section.id === id)?.title ?? '';

// 与全局侧栏出现的 md 断点一致：宽屏分区之间用顶部分页签直达，窄屏逐级下钻
const WIDE_QUERY = '(min-width: 768px)';

function useIsWide() {
  return useSyncExternalStore(
    callback => {
      const mql = window.matchMedia(WIDE_QUERY);
      mql.addEventListener('change', callback);
      return () => mql.removeEventListener('change', callback);
    },
    () => window.matchMedia(WIDE_QUERY).matches,
    () => false,
  );
}

type Props = {
  section: SectionId | null;
  go: (page: PageId, section?: SectionId, anchor?: string) => void;
  onOpenRemote: () => void;
  sessionId: number;
  state: any;
  device?: any;
  logout: () => void;
  localOnly: boolean;
  onSwitchHost: (host: string, name?: string) => void;
  focusAnchor?: string;
  focusSeq?: number;
  onAnchorFocused?: () => void;
};

export function SettingsPage({ section, go, onOpenRemote, sessionId, state, device, logout, localOnly, onSwitchHost, focusAnchor, focusSeq, onAnchorFocused }: Props) {
  const isWide = useIsWide();
  const active = section;
  // 设备首页要反映电视此刻在做什么，比全局的一次性查询刷新得勤
  const liveDevice = useQuery({
    queryKey: ['device', sessionId],
    queryFn: () => api('/api/device'),
    initialData: device,
    refetchInterval: 5000,
    enabled: !active,
  });

  // 命中锚点时等分区渲染完再平滑滚动过去；折叠行由 ListFocusContext 自动展开
  useEffect(() => {
    if (!focusAnchor || !active) return;
    const timer = window.setTimeout(() => {
      document.getElementById(focusAnchor)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      onAnchorFocused?.();
    }, 160);
    return () => window.clearTimeout(timer);
  }, [focusAnchor, focusSeq, active, onAnchorFocused]);

  const preview = (id: SectionId): string => {
    if (id === 'about') return device?.version ? `v${device.version}` : '';
    return '';
  };

  const body = () => {
    switch (active) {
      case 'children':
        return <ChildrenPanel sessionId={sessionId} />;
      case 'device':
        return <DeviceSettings sessionId={sessionId} device={device} localOnly={localOnly} />;
      case 'ai':
        return <AiBankSettings sessionId={sessionId} />;
      case 'security':
        return (
          <SecuritySettings
            sessionId={sessionId}
            device={device}
            localOnly={localOnly}
            questionCount={state?.questions}
            onPasswordChanged={logout}
            onSwitchHost={onSwitchHost}
          />
        );
      case 'about':
        return <AboutSettings sessionId={sessionId} device={device} localOnly={localOnly} languageSetting={state?.config?.language} />;
      default:
        return null;
    }
  };

  if (!active) {
    const row = ({ id, title, icon }: Pick<Section, 'title' | 'icon'> & { id: string }, onClick: () => void, value = '') => (
      <ListRow key={id} icon={icon} title={title} value={value} onClick={onClick} />
    );
    return (
      <div className="grid gap-5 pb-6 lg:grid-cols-2 lg:items-start lg:gap-6">
        <div className="space-y-5">
          <ListGroup>
            <DeviceStatusRow sessionId={sessionId} device={liveDevice.data ?? device} />
            {row({ id: 'remote', title: t('app.t139'), icon: Gamepad2 }, onOpenRemote)}
            {row({ id: 'devices', title: t('nav.t035'), icon: MonitorSmartphone }, () => go('settings', 'security', 'setting-sync'))}
          </ListGroup>
          <DeviceActionRows logout={logout} />
        </div>
        <ListGroup>
          {DEVICE_SECTIONS.map(item => row(item, () => go('settings', item.id), preview(item.id)))}
        </ListGroup>
      </div>
    );
  }

  return (
    <ListFocusContext.Provider value={focusAnchor ?? ''}>
      <div className="mx-auto w-full max-w-3xl">
        {isWide && active !== 'children' && (
          <Tabs value={active} onValueChange={value => go('settings', value as SectionId)} className="mb-5">
            <TabsList aria-label={t('v4.navSettings')} className="flex w-full flex-nowrap overflow-x-auto">
              {DEVICE_SECTIONS.map(({ id, title }) => (
                <TabsTrigger key={id} value={id} className="flex-1">
                  {title}
                </TabsTrigger>
              ))}
            </TabsList>
          </Tabs>
        )}
        <div className="min-w-0">{body()}</div>
      </div>
    </ListFocusContext.Provider>
  );
}
