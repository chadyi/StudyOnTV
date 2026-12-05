import {
  Bot,
  CloudDownload,
  FileText,
  KeyRound,
  Palette,
  RadioTower,
  ShieldCheck,
  Tv,
  Users,
  Volume2,
} from 'lucide-react';
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs';
import type { PageId } from './AppNav';
import DevicePanel from './DevicePanel';
import SpeechSettings from './SpeechSettings';
import KeepAlivePanel from './KeepAlivePanel';
import LogsPage from './LogsPage';
import AiSettings from './AiSettings';
import ChildrenPanel from './ChildrenPanel';
import FeedbackPanel from './FeedbackPanel';

export type SectionId =
  | 'device'
  | 'children'
  | 'keepalive'
  | 'display'
  | 'update'
  | 'security'
  | 'integration'
  | 'logs'
  | 'ai'
  | 'speech';

export const sections: {
  id: SectionId;
  title: string;
  icon: any;
  group: 'common' | 'more';
}[] = [
  { id: 'device', title: '设备', icon: Tv, group: 'common' },
  { id: 'children', title: '孩子', icon: Users, group: 'common' },
  { id: 'speech', title: '朗读', icon: Volume2, group: 'common' },
  { id: 'display', title: '界面与反馈', icon: Palette, group: 'common' },
  { id: 'keepalive', title: '后台保活', icon: ShieldCheck, group: 'common' },
  { id: 'security', title: '管理密码', icon: KeyRound, group: 'more' },
  { id: 'update', title: '版本更新', icon: CloudDownload, group: 'more' },
  { id: 'ai', title: '模型 API', icon: Bot, group: 'more' },
  { id: 'integration', title: '推送与集成', icon: RadioTower, group: 'more' },
  { id: 'logs', title: '诊断日志', icon: FileText, group: 'more' },
];

export function SettingsPage({
  section,
  go,
  sessionId,
  state,
  logout,
  localOnly,
}: {
  section: SectionId;
  go: (p: PageId, s: SectionId) => void;
  sessionId: number;
  state: any;
  logout: () => void;
  localOnly: boolean;
}) {
  const visibleSections = localOnly ? sections.filter((s) => s.id !== 'update') : sections;
  const commonSections = visibleSections.filter((s) => s.group === 'common');
  const moreSections = visibleSections.filter((s) => s.group === 'more');
  const activeSection: SectionId = localOnly && section === 'update' ? 'device' : section;
  return (
    <Tabs
      value={activeSection}
      orientation="vertical"
      onValueChange={(value) => go('settings', value as SectionId)}
      className="gap-4 xl:grid xl:grid-cols-[13.5rem_minmax(0,1fr)] xl:items-start xl:gap-6"
    >
      <TabsList
        aria-label="设置分区"
        className="sticky top-10 z-20 -mx-4 flex w-[calc(100%+2rem)] flex-nowrap justify-start gap-1 overflow-x-auto bg-background/95 px-3 py-2 backdrop-blur xl:sticky xl:top-14 xl:mx-0 xl:block xl:w-full xl:space-y-1 xl:overflow-visible xl:bg-transparent xl:px-0 xl:py-0 xl:backdrop-blur-none"
      >
        <p className="hidden px-3 pb-1 text-[11px] font-medium text-muted-foreground xl:block">常用</p>
        {commonSections.map((s) => (
          <TabsTrigger
            key={s.id}
            value={s.id}
            className="shrink-0 justify-start gap-2 whitespace-nowrap px-3 max-[520px]:px-2.5 max-[520px]:text-xs xl:flex xl:w-full xl:justify-start"
          >
            <s.icon />
            {s.title}
          </TabsTrigger>
        ))}
        <span aria-hidden className="mx-1 my-auto h-4 w-px shrink-0 bg-border xl:hidden" />
        <p className="hidden px-3 pb-1 pt-4 text-[11px] font-medium text-muted-foreground xl:block">更多设置</p>
        {moreSections.map((s) => (
          <TabsTrigger
            key={s.id}
            value={s.id}
            className="shrink-0 justify-start gap-2 whitespace-nowrap px-3 max-[520px]:px-2.5 max-[520px]:text-xs xl:flex xl:w-full xl:justify-start"
          >
            <s.icon />
            {s.title}
          </TabsTrigger>
        ))}
      </TabsList>
      <TabsContent value={activeSection} className="m-0 w-full min-w-0">
        {activeSection === 'children' ? (
          <ChildrenPanel sessionId={sessionId} />
        ) : activeSection === 'speech' ? (
          <SpeechSettings sessionId={sessionId} />
        ) : activeSection === 'keepalive' ? (
          <KeepAlivePanel sessionId={sessionId} />
        ) : activeSection === 'display' ? (
          <FeedbackPanel state={state} sessionId={sessionId} />
        ) : activeSection === 'logs' ? (
          <LogsPage sessionId={sessionId} />
        ) : activeSection === 'ai' ? (
          <AiSettings sessionId={sessionId} />
        ) : (
          <DevicePanel
            sessionId={sessionId}
            only={activeSection}
            onPasswordChanged={logout}
            onOpenKeepAlive={() => go('settings', 'keepalive')}
          />
        )}
      </TabsContent>
    </Tabs>
  );
}
