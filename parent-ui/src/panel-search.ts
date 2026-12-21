import { t } from '@/i18n';
import type { PageId } from './AppNav';
import type { SectionId } from './SettingsPage';
import type { StudyTab } from './StudyPage';
import { scorePanelEntry } from './panel-search-match';

export type SearchEntry = {
  id: string;
  page: PageId;
  section?: SectionId;
  studyTab?: StudyTab;
  anchor?: string;
  hideInLocalOnly?: boolean;
  where: string;
  title: string;
  keywords: string;
};

const whereSettings = (sectionTitleKey: string) => `${t('v4.navSettings')} · ${t(sectionTitleKey)}`;
const whereStudy = (tabTitleKey: string) => `${t('v4.navStudy')} · ${t(tabTitleKey)}`;

export const searchEntries: SearchEntry[] = [
  // 今天与学情
  { id: 'home', page: 'remote', get where() { return t('v4.navToday'); }, get title() { return t('app.t044'); }, get keywords() { return t('app.t045'); } },
  { id: 'home-unlock', page: 'remote', get where() { return t('v4.navToday'); }, get title() { return t('app.t047'); }, get keywords() { return `${t('app.t048')} 立即锁屏 不限时自由用 恢复定时锁屏`; } },
  { id: 'records', page: 'records', get where() { return `${t('v4.navToday')} · ${t('nav.t011')}`; }, get title() { return t('app.t083'); }, get keywords() { return `${t('app.t084')} ${t('app.t051')}`; } },

  // 学什么（题库 / 错题 / 批改）
  { id: 'study-banks', page: 'bank', studyTab: 'banks', get where() { return whereStudy('v4.studyTabBanks'); }, get title() { return t('app.t069'); }, get keywords() { return t('app.t070'); } },
  { id: 'study-import', page: 'bank', studyTab: 'banks', get where() { return whereStudy('v4.studyTabBanks'); }, get title() { return t('app.t072'); }, get keywords() { return t('app.t073'); } },
  { id: 'study-ai', page: 'bank', studyTab: 'banks', get where() { return whereStudy('v4.studyTabBanks'); }, get title() { return t('app.t075'); }, get keywords() { return t('app.t076'); } },
  { id: 'study-wrong', page: 'bank', studyTab: 'wrong', get where() { return whereStudy('v4.studyTabWrong'); }, get title() { return t('app.t079'); }, get keywords() { return t('app.t080'); } },
  { id: 'study-grading', page: 'bank', studyTab: 'grading', get where() { return whereStudy('v4.studyTabGrading'); }, get title() { return t('app.t081'); }, get keywords() { return t('app.t082'); } },

  // 怎么管（日常高频规则）
  { id: 'rules-main', page: 'rules', get where() { return t('v4.navRules'); }, get title() { return `${t('v4.rulesModeEarn')} / ${t('v4.rulesModeGoal')} / ${t('v4.rulesModeStudyOnly')}`; }, get keywords() { return `${t('app.t053')} ${t('app.t056')} ${t('rules.dailyFreeAfterQuestions')} 答题换时长 答题换电视 自由用 自由看 达标 锁屏 答完奖励 过关`; } },
  { id: 'rules-weekend-daily', page: 'rules', anchor: 'setting-weekend-daily', get where() { return t('v4.navRules'); }, get title() { return t('rules.weekendDailyTitle'); }, get keywords() { return `${t('rules.weekendDailyTitle')} 周末 节假日 双休 放假 工作日 每日上限 时长 weekend holiday`; } },
  { id: 'rules-type-mix', page: 'rules', anchor: 'setting-type-mix', get where() { return t('v4.navRules'); }, get title() { return t('rules.typeMixTitle'); }, get keywords() { return `${t('rules.typeMixTitle')} 题型 配比 比例 单选 多选 判断 填空 主观题 question type mix ratio`; } },
  { id: 'rules-rest', page: 'rules', anchor: 'setting-rest', get where() { return t('v4.navRules'); }, get title() { return t('rules.t046'); }, get keywords() { return `${t('rules.t122')} ${t('v4.rulesGuardSection')} 护眼 休息 强制休息 eye care rest`; } },
  { id: 'rules-auto-next', page: 'rules', anchor: 'setting-auto-next', get where() { return t('v4.navRules'); }, get title() { return t('rules.autoNextSeconds'); }, get keywords() { return `${t('rules.autoNextSeconds')} 自动下一题 下一题 切题 auto next`; } },
  { id: 'rules-sound-effects', page: 'rules', anchor: 'setting-sound-effects', get where() { return t('v4.navRules'); }, get title() { return t('rules.soundEffects'); }, get keywords() { return `${t('rules.soundEffects')} 提示音 音效 声音 sound`; } },

  // 设置
  { id: 'set-children', page: 'settings', section: 'children', get where() { return whereSettings('children.t023'); }, get title() { return t('app.t011'); }, get keywords() { return t('app.t012'); } },
  { id: 'set-speech', page: 'settings', section: 'ai', anchor: 'setting-speech', get where() { return whereSettings('v4.settingsAi'); }, get title() { return t('devices.t010'); }, get keywords() { return `${t('app.t014')} ${t('app.t020')} ${t('app.t022')}`; } },
  { id: 'set-speech-auto', page: 'rules', anchor: 'setting-auto-read', get where() { return t('v4.navRules'); }, get title() { return t('app.t015'); }, get keywords() { return `${t('app.t016')} ${t('app.t018')}`; } },
  { id: 'set-countdown', page: 'settings', section: 'children', anchor: 'setting-countdown', get where() { return whereSettings('children.t023'); }, get title() { return `${t('rules.t043')} / ${t('rules.t044')}`; }, get keywords() { return `${t('rules.t043')} ${t('rules.t044')} ${t('rules.t109')} 倒计时 角标 countdown`; } },
  { id: 'set-font', page: 'settings', section: 'children', anchor: 'setting-font-scale', get where() { return whereSettings('children.t023'); }, get title() { return t('rules.t035'); }, get keywords() { return `${t('rules.t035')} 字号 字体 放大 缩小 大小 看不清 font size scale`; } },
  { id: 'set-display', page: 'settings', section: 'children', anchor: 'setting-theme', get where() { return whereSettings('children.t023'); }, get title() { return t('app.t027'); }, get keywords() { return t('app.t028'); } },
  { id: 'set-language', page: 'settings', section: 'about', anchor: 'setting-language', get where() { return whereSettings('v4.settingsAboutUpdate'); }, get title() { return t('settings.language.label'); }, get keywords() { return t('app.searchLanguageKeywords'); } },
  { id: 'set-ai', page: 'settings', section: 'ai', anchor: 'setting-ai', get where() { return whereSettings('v4.settingsAi'); }, get title() { return t('app.t041'); }, get keywords() { return t('app.t042'); } },
  { id: 'set-auto-refill', page: 'settings', section: 'ai', anchor: 'setting-auto-bank', get where() { return whereSettings('v4.settingsAi'); }, get title() { return t('automation.t007'); }, get keywords() { return `${t('app.t078')} ${t('automation.dailyRefill')} 自动补题 每日补题 daily refill`; } },
  { id: 'set-device', page: 'settings', section: 'device', anchor: 'setting-device', get where() { return whereSettings('v4.settingsDevice'); }, get title() { return t('app.t006'); }, get keywords() { return t('app.t007'); } },
  { id: 'set-keepalive', page: 'settings', section: 'device', anchor: 'setting-keepalive', get where() { return whereSettings('v4.settingsDevice'); }, get title() { return t('app.t024'); }, get keywords() { return t('app.t025'); } },
  { id: 'set-security', page: 'settings', section: 'security', anchor: 'setting-security', get where() { return whereSettings('v4.settingsSecurity'); }, get title() { return t('app.t032'); }, get keywords() { return t('app.t033'); } },
  { id: 'set-backup', page: 'settings', section: 'security', anchor: 'setting-backup', get where() { return whereSettings('v4.settingsSecurity'); }, get title() { return t('app.t008'); }, get keywords() { return t('app.t009'); } },
  { id: 'set-update', page: 'settings', section: 'about', anchor: 'setting-update', hideInLocalOnly: true, get where() { return whereSettings('v4.settingsAboutUpdate'); }, get title() { return t('device.t191'); }, get keywords() { return t('app.t030'); } },
  { id: 'set-sources', page: 'settings', section: 'ai', anchor: 'setting-bank-sources', get where() { return whereSettings('v4.settingsAi'); }, get title() { return t('v4.advancedSources'); }, get keywords() { return `${t('app.t078')} 外链 订阅 题源 remote source url`; } },
  { id: 'set-devices', page: 'settings', section: 'security', anchor: 'setting-sync', get where() { return whereSettings('v4.settingsSecurity'); }, get title() { return `${t('v4.advancedSync')} · ${t('app.t088')}`; }, get keywords() { return `${t('app.t086')} ${t('app.t089')} multi device sync`; } },
  { id: 'set-integration', page: 'settings', section: 'security', anchor: 'setting-integration', get where() { return whereSettings('v4.settingsSecurity'); }, get title() { return t('v4.advancedWebhookMcp'); }, get keywords() { return `${t('app.t035')} ${t('app.t036')} ${t('device.t079')} ${t('app.t037')} mcp`; } },
  { id: 'set-logs', page: 'settings', section: 'security', anchor: 'setting-logs', get where() { return whereSettings('v4.settingsSecurity'); }, get title() { return t('v4.advancedLogs'); }, get keywords() { return t('app.t039'); } },

  // 怎么管 · 进阶规则
  { id: 'adv-quiz', page: 'rules', anchor: 'setting-adv-quiz', get where() { return t('v4.navRules'); }, get title() { return t('v4.advancedQuizRules'); }, get keywords() { return `${t('app.t056')} 难度 星级 开机免答 免费时长 错题倒计时`; } },
  { id: 'adv-memory', page: 'rules', anchor: 'setting-adv-memory', get where() { return t('v4.navRules'); }, get title() { return t('app.t064'); }, get keywords() { return `${t('app.t065')} 艾宾浩斯 遗忘曲线 spaced repetition ebbinghaus`; } },
  { id: 'adv-scope', page: 'rules', anchor: 'setting-adv-scope', get where() { return t('v4.navRules'); }, get title() { return t('v4.advancedOrderScope'); }, get keywords() { return `${t('app.t062')} 按年级选学科 grade subjects`; } },
  { id: 'adv-time', page: 'rules', anchor: 'setting-adv-time', get where() { return t('v4.navRules'); }, get title() { return t('v4.advancedSchedule'); }, get keywords() { return `${t('app.t058')} ${t('app.t059')} schedule holiday`; } },
  { id: 'adv-guard', page: 'rules', anchor: 'setting-adv-guard', get where() { return t('v4.navRules'); }, get title() { return t('v4.advancedAppGuard'); }, get keywords() { return `${t('app.t068')} ${t('rules.appAccessLabel')} 白名单 黑名单 应用管控 whitelist blacklist`; } },
  { id: 'adv-rare', page: 'rules', anchor: 'setting-adv-rare', get where() { return t('v4.navRules'); }, get title() { return `${t('rules.t025')} / ${t('v4.advancedRare')}`; }, get keywords() { return `${t('rules.t025')} 闪卡 学习视频 交替学习 memorize flashcard video`; } },];

export function searchHits(query: string, localOnly = false): SearchEntry[] {
  const q = query.trim();
  if (!q) return [];
  return searchEntries
    .filter((entry) => !localOnly || !entry.hideInLocalOnly)
    .map((entry) => ({
      entry,
      score: scorePanelEntry(q, entry.title, entry.keywords, entry.where),
    }))
    .filter((hit) => hit.score > 0)
    .sort((a, b) => b.score - a.score)
    .slice(0, 8)
    .map((hit) => hit.entry);
}
