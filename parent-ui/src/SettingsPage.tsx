import { t } from '@/i18n';
import { lazy, Suspense, useEffect, useSyncExternalStore } from 'react';
import {
  Bot,
  ChevronRight,
  Info,
  LoaderCircle,
  Tv,
  Users,
  Volume2,
  Wrench,
} from 'lucide-react';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import type { PageId } from './AppNav';
import ChildrenPanel from './ChildrenPanel';
import AudioDisplaySettings from './components/settings/AudioDisplaySettings';
import AiHubSettings from './components/settings/AiHubSettings';
import DeviceCoreSettings from './components/settings/DeviceCoreSettings';
import AboutUpdateSettings from './components/settings/AboutUpdateSettings';

const AdvancedSettingsPage = lazy(() => import('./components/settings/AdvancedSettingsPage'));

export type SectionId = 'children' | 'audio-display' | 'ai' | 'device' | 'advanced' | 'about';

export const sections: {
  id: SectionId;
  title: string;
  icon: any;
  group: 'daily' | 'advanced';
}[] = [
  { id: 'children', get title() { return t('children.t023'); }, icon: Users, group: 'daily' },
  { id: 'audio-display', get title() { return t('v4.settingsAudioDisplay'); }, icon: Volume2, group: 'daily' },
  { id: 'ai', get title() { return t('v4.settingsAiHub'); }, icon: Bot, group: 'daily' },
  { id: 'device', get title() { return t('v4.settingsDeviceCore'); }, icon: Tv, group: 'daily' },
  { id: 'advanced', get title() { return t('v4.settingsAdvanced'); }, icon: Wrench, group: 'advanced' },
  { id: 'about', get title() { return t('v4.settingsAboutUpdate'); }, icon: Info, group: 'advanced' },
];

const GROUP_ORDER: Array<{ key: 'daily' | 'advanced'; label: string }> = [
  { key: 'daily', get label() { return t('v4.settingsGroupDaily'); } },
  { key: 'advanced', get label() { return t('v4.settingsGroupAdvanced'); } },
];

const DESKTOP_SETTINGS_QUERY = '(min-width: 1280px)';

function useIsDesktopSettings() {
  return useSyncExternalStore(
    (callback) => {
      const mql = window.matchMedia(DESKTOP_SETTINGS_QUERY);
      mql.addEventListener('change', callback);
      return () => mql.removeEventListener('change', callback);
    },
    () => window.matchMedia(DESKTOP_SETTINGS_QUERY).matches,
    () => false,
  );
}

type SettingsBodyProps = {
  activeSection: SectionId;
  sessionId: number;
  state: any;
  device?: any;
  switchingChild?: boolean;
  logout: () => void;
  localOnly: boolean;
  onSwitchHost: (host: string, name?: string) => void;
  focusAnchor?: string;
  focusSeq?: number;
  onAnchorFocused?: () => void;
};

function renderSectionBody({
  activeSection,
  sessionId,
  state,
  device,
  switchingChild,
  logout,
  localOnly,
  onSwitchHost,
  focusAnchor,
  focusSeq,
  onAnchorFocused,
}: SettingsBodyProps) {
  const childKey = `${sessionId}-${state?.activeChild ?? ''}`;
  if (activeSection === 'children') return <ChildrenPanel sessionId={sessionId} />;
  if (activeSection === 'audio-display') {
    return <AudioDisplaySettings key={childKey} sessionId={sessionId} state={state} />;
  }
  if (activeSection === 'ai') return <AiHubSettings sessionId={sessionId} />;
  if (activeSection === 'device') {
    return (
      <DeviceCoreSettings
        sessionId={sessionId}
        device={device}
        localOnly={localOnly}
        onPasswordChanged={logout}
      />
    );
  }
  if (activeSection === 'about') {
    return (
      <AboutUpdateSettings
        sessionId={sessionId}
        device={device}
        localOnly={localOnly}
      />
    );
  }
  return (
    <Suspense
      fallback={
        <div className="flex items-center justify-center gap-2 py-16 text-sm text-muted-foreground">
          <LoaderCircle className="size-4 animate-spin" />
          {t('app.t144')}
        </div>
      }
    >
      <AdvancedSettingsPage
        key={childKey}
        state={state}
        sessionId={sessionId}
        device={device}
        switchingChild={switchingChild}
        localOnly={localOnly}
        onSwitchHost={onSwitchHost}
        focusAnchor={focusAnchor}
        focusSeq={focusSeq}
        onAnchorFocused={onAnchorFocused}
      />
    </Suspense>
  );
}

export function SettingsPage({
  section,
  go,
  sessionId,
  state,
  device,
  switchingChild,
  logout,
  localOnly,
  onSwitchHost,
  focusAnchor,
  focusSeq,
  onAnchorFocused,
}: {
  section: SectionId | null;
  go: (p: PageId, s?: SectionId) => void;
  sessionId: number;
  state: any;
  device?: any;
  switchingChild?: boolean;
  logout: () => void;
  localOnly: boolean;
  onSwitchHost: (host: string, name?: string) => void;
  focusAnchor?: string;
  focusSeq?: number;
  onAnchorFocused?: () => void;
}) {
  const isDesktop = useIsDesktopSettings();
  const resolvedSection: SectionId = section ?? 'children';

  // 非高级设置子页（如设备保活/更新、声音与画面角标）命中锚点时自动平滑滚动定位
  useEffect(() => {
    if (!focusAnchor || resolvedSection === 'advanced') return;
    if (!isDesktop && section === null) return;
    const timer = window.setTimeout(() => {
      document.getElementById(focusAnchor)?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      onAnchorFocused?.();
    }, 120);
    return () => window.clearTimeout(timer);
  }, [focusAnchor, focusSeq, resolvedSection, isDesktop, section, onAnchorFocused]);

  const previewText = (id: SectionId): string => {
    if (id === 'device') return device?.name || '';
    if (id === 'about') return device?.version ? `v${device.version}` : '';
    return '';
  };

  const bodyProps: SettingsBodyProps = {
    activeSection: resolvedSection,
    sessionId,
    state,
    device,
    switchingChild,
    logout,
    localOnly,
    onSwitchHost,
    focusAnchor,
    focusSeq,
    onAnchorFocused,
  };

  if (isDesktop) {
    return (
      /* 宽屏桌面端：左侧分组导航 + 右侧限宽内容区（按断点单份渲染，避免同 ID DOM 冲突） */
      <Tabs
        value={resolvedSection}
        orientation="vertical"
        onValueChange={(value) => go('settings', value as SectionId)}
        className="grid grid-cols-[13.5rem_minmax(0,1fr)] items-start gap-8"
      >
        <TabsList
          aria-label={t('settings.t007')}
          className="sticky top-14 block h-auto w-full space-y-4 bg-transparent p-0"
        >
          {GROUP_ORDER.map(({ key, label }) => {
            const items = sections.filter((s) => s.group === key);
            if (!items.length) return null;
            return (
              <div key={key} className="space-y-0.5">
                <p className="px-2.5 pb-1 text-2xs font-semibold tracking-wider text-muted-foreground uppercase">
                  {label}
                </p>
                {items.map((s) => (
                  <TabsTrigger
                    key={s.id}
                    value={s.id}
                    className="flex w-full justify-start gap-2.5 rounded-md px-2.5 py-2 text-[13px] font-normal text-muted-foreground shadow-none transition-colors hover:bg-accent hover:text-foreground data-[state=active]:bg-accent data-[state=active]:font-medium data-[state=active]:text-foreground data-[state=active]:shadow-none"
                  >
                    <s.icon className="size-4 stroke-[1.75]" />
                    <span className="truncate">{s.title}</span>
                  </TabsTrigger>
                ))}
              </div>
            );
          })}
        </TabsList>
        <TabsContent value={resolvedSection} className="m-0 w-full min-w-0 max-w-3xl">
          {renderSectionBody(bodyProps)}
        </TabsContent>
      </Tabs>
    );
  }

  return (
    /* 移动端与平板：采用分组圆角列表，点选进入对应二级设置页 */
    <div>
      {section === null ? (
        <div className="space-y-4">
          {GROUP_ORDER.map(({ key, label }) => {
            const items = sections.filter((s) => s.group === key);
            if (!items.length) return null;
            return (
              <div key={key} className="space-y-1.5">
                <p className="px-1 text-xs font-medium text-muted-foreground">{label}</p>
                <div className="overflow-hidden rounded-2xl bg-card dark:border dark:border-border">
                  {items.map((s, idx) => {
                    const meta = previewText(s.id);
                    return (
                      <div key={s.id}>
                        {idx > 0 && <div className="ms-13 h-px bg-border/80" />}
                        <button
                          type="button"
                          onClick={() => go('settings', s.id)}
                          className="flex w-full items-center gap-3.5 px-4 py-3.5 text-left transition-colors active:bg-accent"
                        >
                          <s.icon className="size-[19px] shrink-0 stroke-[1.75] text-foreground/75" />
                          <span className="min-w-0 flex-1 truncate text-[15px] font-normal text-foreground">
                            {s.title}
                          </span>
                          {meta && (
                            <span className="max-w-[40%] truncate text-sm text-muted-foreground">
                              {meta}
                            </span>
                          )}
                          <ChevronRight className="size-4 shrink-0 text-muted-foreground/60" />
                        </button>
                      </div>
                    );
                  })}
                </div>
              </div>
            );
          })}
        </div>
      ) : (
        <div className="min-w-0">{renderSectionBody(bodyProps)}</div>
      )}
    </div>
  );
}
