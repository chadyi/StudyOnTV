import { t } from '@/i18n';
import { useEffect, useSyncExternalStore } from 'react';
import { Bot, Info, ShieldCheck, Tv, Users } from 'lucide-react';
import type { PageId } from './AppNav';
import AboutSettings from './components/settings/AboutSettings';
import AiBankSettings from './components/settings/AiBankSettings';
import ChildrenSettings from './components/settings/ChildrenSettings';
import DeviceSettings from './components/settings/DeviceSettings';
import SecuritySettings from './components/settings/SecuritySettings';
import { SettingsFocusContext, SettingsGroup, SettingsRow } from './components/settings/SettingsGroup';
import { Tabs, TabsList, TabsTrigger } from '@/components/ui/tabs';

export type SectionId = 'children' | 'device' | 'ai' | 'security' | 'about';

export const sections: { id: SectionId; title: string; icon: any }[] = [
  { id: 'children', get title() { return t('children.t023'); }, icon: Users },
  { id: 'device', get title() { return t('v4.settingsDevice'); }, icon: Tv },
  { id: 'ai', get title() { return t('v4.settingsAi'); }, icon: Bot },
  { id: 'security', get title() { return t('v4.settingsSecurity'); }, icon: ShieldCheck },
  { id: 'about', get title() { return t('v4.settingsAboutUpdate'); }, icon: Info },
];

// 与全局侧栏出现的 md 断点一致：宽屏顶部分页签，窄屏首页列表下钻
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
  go: (p: PageId, s?: SectionId) => void;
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

export function SettingsPage({ section, go, sessionId, state, device, logout, localOnly, onSwitchHost, focusAnchor, focusSeq, onAnchorFocused }: Props) {
  const isWide = useIsWide();
  const active: SectionId | null = section ?? (isWide ? 'children' : null);

  // 命中锚点时等分区渲染完再平滑滚动过去；折叠行由 SettingsFocusContext 自动展开
  useEffect(() => {
    if (!focusAnchor || !active) return;
    const timer = window.setTimeout(() => {
      document.getElementById(focusAnchor)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      onAnchorFocused?.();
    }, 160);
    return () => window.clearTimeout(timer);
  }, [focusAnchor, focusSeq, active, onAnchorFocused]);

  const preview = (id: SectionId): string => {
    if (id === 'children') return (state?.children || []).find((c: any) => c.id === state?.activeChild || c.active)?.name || '';
    if (id === 'device') return device?.name || '';
    if (id === 'about') return device?.version ? `v${device.version}` : '';
    return '';
  };

  const body = () => {
    switch (active) {
      case 'children':
        return <ChildrenSettings sessionId={sessionId} state={state} />;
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
    return (
      <div className="mx-auto w-full max-w-2xl">
        <SettingsGroup>
          {sections.map(({ id, title, icon: Icon }) => (
            <SettingsRow
              key={id}
              onClick={() => go('settings', id)}
              title={
                <span className="flex items-center gap-3">
                  <Icon className="size-[18px] shrink-0 stroke-[1.75] text-muted-foreground" />
                  {title}
                </span>
              }
            >
              <span className="max-w-40 truncate text-sm text-muted-foreground">{preview(id)}</span>
            </SettingsRow>
          ))}
        </SettingsGroup>
      </div>
    );
  }

  return (
    <SettingsFocusContext.Provider value={focusAnchor ?? ''}>
      <div className="mx-auto w-full max-w-2xl">
        {isWide && (
          <Tabs value={active} onValueChange={value => go('settings', value as SectionId)} className="mb-5">
            <TabsList aria-label={t('v4.navSettings')} className="h-auto w-full flex-nowrap justify-start gap-1 overflow-x-auto bg-transparent p-0">
              {sections.map(({ id, title }) => (
                <TabsTrigger key={id} value={id} className="h-9 flex-none rounded-lg px-3 text-muted-foreground shadow-none data-[state=active]:bg-card data-[state=active]:text-foreground data-[state=active]:shadow-none">
                  {title}
                </TabsTrigger>
              ))}
            </TabsList>
          </Tabs>
        )}
        <div className="min-w-0">{body()}</div>
      </div>
    </SettingsFocusContext.Provider>
  );
}
