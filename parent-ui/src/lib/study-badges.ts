export type MedalTone = 'emerald' | 'bronze' | 'amber' | 'blue' | 'gold' | 'violet';
export type MedalShape = 'rosette' | 'shield' | 'octagon' | 'hexagon' | 'circle';
export type BadgeId =
  | 'community'
  | 'starter'
  | 'streak7'
  | 'accuracy90'
  | 'century'
  | 'wrongClear';

export interface BadgeProgress {
  id: BadgeId;
  tone: MedalTone;
  shape: MedalShape;
  unlocked: boolean;
  current: number;
  target: number;
  /** 达成百分比 0..100 */
  percent: number;
  /** 用于 UI 或海报的短里程碑数字，如 7 / 100 / 90% */
  mark: string;
}

export interface StudyBadgeInput {
  hasCommunityBadge: boolean;
  streakDays?: number;
  todayAnswered?: number;
  weekAnswered?: number;
  totalAnswered?: number;
  masteredCount?: number;
  wrongCount?: number;
  accuracyPercent?: number | null;
  accuracySample?: number;
}

export const COMMUNITY_BADGE_STORAGE_KEY = 'sotv-community-badge-v1';
export const COMMUNITY_PROMPT_SESSION_KEY = 'sotv-community-prompt-snoozed';
export const BADGES_CHANGED_EVENT = 'sotv-badges-changed';

/** 微信交流群二维码多源回退（与仓库 docs/wechat-group-3.png 同步；EU 仅本地版禁用）。 */
export const COMMUNITY_QR_URLS = [
  'https://gitee.com/chadyi/StudyOnTV/raw/main/docs/wechat-group-3.png',
  'https://cdn.jsdelivr.net/gh/chadyi/StudyOnTV@main/docs/wechat-group-3.png',
  'https://raw.githubusercontent.com/chadyi/StudyOnTV/main/docs/wechat-group-3.png',
] as const;

export const PROJECT_HOME_URL = 'https://chadyi.github.io/StudyOnTV/';
export const PROJECT_ISSUES_URL = 'https://github.com/chadyi/StudyOnTV/issues';

type StorageLike = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;

function safeLocalStorage(storage?: StorageLike | null): StorageLike | null {
  if (storage !== undefined) return storage;
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null;
  } catch {
    return null;
  }
}

function safeSessionStorage(storage?: StorageLike | null): StorageLike | null {
  if (storage !== undefined) return storage;
  try {
    return typeof sessionStorage !== 'undefined' ? sessionStorage : null;
  } catch {
    return null;
  }
}

export function hasCommunityBadge(storage?: StorageLike | null): boolean {
  const s = safeLocalStorage(storage);
  if (!s) return false;
  try {
    const raw = s.getItem(COMMUNITY_BADGE_STORAGE_KEY);
    if (!raw) return false;
    if (raw === '1' || raw === 'true') return true;
    const parsed = JSON.parse(raw);
    return Boolean(parsed && (parsed.joined === true || Number(parsed.joinedAt) > 0));
  } catch {
    return false;
  }
}

export function grantCommunityBadge(storage?: StorageLike | null, nowMs = Date.now()): void {
  const s = safeLocalStorage(storage);
  if (s) {
    try {
      s.setItem(COMMUNITY_BADGE_STORAGE_KEY, JSON.stringify({ joined: true, joinedAt: nowMs }));
    } catch {
      /* 隐私模式写存储失败时保持内存态不崩溃 */
    }
  }
  if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
    window.dispatchEvent(new Event(BADGES_CHANGED_EVENT));
  }
}

export function isCommunityPromptSnoozed(storage?: StorageLike | null): boolean {
  const s = safeSessionStorage(storage);
  if (!s) return false;
  try {
    return s.getItem(COMMUNITY_PROMPT_SESSION_KEY) === '1';
  } catch {
    return false;
  }
}

export function snoozeCommunityPrompt(storage?: StorageLike | null): void {
  const s = safeSessionStorage(storage);
  if (!s) return;
  try {
    s.setItem(COMMUNITY_PROMPT_SESSION_KEY, '1');
  } catch {
    /* ignore */
  }
}

/**
 * 弹窗逻辑守卫：
 * - 用户未拥有交流群徽章（且非 EU 本地隐私版、本会话尚未手动关闭）时弹出「加入」提示；
 * - 一旦用户已拥有该徽章，永久不再自动弹出。
 */
export function shouldAutoPromptCommunityJoin(opts: {
  hasBadge: boolean;
  localOnly: boolean;
  snoozedInSession: boolean;
}): boolean {
  if (opts.localOnly) return false;
  if (opts.hasBadge) return false;
  if (opts.snoozedInSession) return false;
  return true;
}

function clampInt(value: unknown): number {
  const n = Number(value);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0;
}

function pct(cur: number, target: number): number {
  if (target <= 0) return cur > 0 ? 100 : 0;
  return Math.min(100, Math.max(0, Math.round((cur / target) * 100)));
}

/** 基于本地学习数据与交流群状态，计算 6 枚运动奖牌风学习徽章。 */
export function evaluateStudyBadges(input: StudyBadgeInput): BadgeProgress[] {
  const streak = clampInt(input.streakDays);
  const today = clampInt(input.todayAnswered);
  const week = clampInt(input.weekAnswered);
  const total = Math.max(clampInt(input.totalAnswered), week, today);
  const mastered = clampInt(input.masteredCount);
  const wrong = clampInt(input.wrongCount);
  const accSample = Math.max(clampInt(input.accuracySample), total);
  const acc =
    input.accuracyPercent !== null &&
    input.accuracyPercent !== undefined &&
    Number.isFinite(Number(input.accuracyPercent))
      ? Math.min(100, Math.max(0, Math.round(Number(input.accuracyPercent))))
      : 0;

  const starterUnlocked = total >= 10;
  const streakUnlocked = streak >= 7;
  const accUnlocked = accSample >= 10 && acc >= 90;
  const centuryCur = Math.max(total, mastered * 2);
  const centuryUnlocked = total >= 100 || mastered >= 50;
  const wrongClearUnlocked = total >= 5 && wrong === 0;

  return [
    {
      id: 'community',
      tone: 'emerald',
      shape: 'rosette',
      unlocked: input.hasCommunityBadge,
      current: input.hasCommunityBadge ? 1 : 0,
      target: 1,
      percent: input.hasCommunityBadge ? 100 : 0,
      mark: '∞',
    },
    {
      id: 'starter',
      tone: 'bronze',
      shape: 'octagon',
      unlocked: starterUnlocked,
      current: Math.min(total, 10),
      target: 10,
      percent: pct(total, 10),
      mark: '10',
    },
    {
      id: 'streak7',
      tone: 'amber',
      shape: 'hexagon',
      unlocked: streakUnlocked,
      current: Math.min(streak, 7),
      target: 7,
      percent: pct(streak, 7),
      mark: '7D',
    },
    {
      id: 'accuracy90',
      tone: 'blue',
      shape: 'circle',
      unlocked: accUnlocked,
      current: accSample >= 10 ? Math.min(acc, 90) : 0,
      target: 90,
      percent: accSample >= 10 ? pct(acc, 90) : pct(accSample, 10) * 0.5,
      mark: '90%',
    },
    {
      id: 'century',
      tone: 'gold',
      shape: 'shield',
      unlocked: centuryUnlocked,
      current: Math.min(centuryCur, 100),
      target: 100,
      percent: centuryUnlocked ? 100 : pct(centuryCur, 100),
      mark: '100',
    },
    {
      id: 'wrongClear',
      tone: 'violet',
      shape: 'hexagon',
      unlocked: wrongClearUnlocked,
      current: wrongClearUnlocked ? 1 : 0,
      target: 1,
      percent: wrongClearUnlocked ? 100 : total >= 5 ? 50 : pct(total, 5) * 0.5,
      mark: '✓',
    },
  ];
}

export function pickHeroBadge(badges: BadgeProgress[]): BadgeProgress {
  const priority: BadgeId[] = ['century', 'streak7', 'accuracy90', 'wrongClear', 'starter', 'community'];
  for (const id of priority) {
    const found = badges.find(b => b.id === id && b.unlocked);
    if (found) return found;
  }
  return badges[0];
}
