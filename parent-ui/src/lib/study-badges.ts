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
export const COMMUNITY_DISMISSED_STORAGE_KEY = 'sotv-community-prompt-dismissed-v1';
export const COMMUNITY_PROMPT_SESSION_KEY = 'sotv-community-prompt-snoozed';
export const COMMUNITY_COOKIE_NAME = 'sotv_community_state';
export const COMMUNITY_BADGE_API = '/api/runtime-ext/community-badge';
export const BADGES_CHANGED_EVENT = 'sotv-badges-changed';

export interface DeviceCommunityState {
  supported: boolean;
  joined: boolean;
  dismissed: boolean;
  /** 网络超时或 5xx 等临时错误时为 true，避免误触发自动弹窗骚扰 */
  transientError?: boolean;
}

/** 微信交流群二维码多源回退（与仓库 docs/wechat-group-3.png 同步；EU 仅本地版禁用）。 */
export const COMMUNITY_QR_URLS = [
  'https://gitee.com/chadyi/StudyOnTV/raw/main/docs/wechat-group-3.png',
  'https://cdn.jsdelivr.net/gh/chadyi/StudyOnTV@main/docs/wechat-group-3.png',
  'https://raw.githubusercontent.com/chadyi/StudyOnTV/main/docs/wechat-group-3.png',
] as const;

export const PROJECT_HOME_URL = 'https://chadyi.github.io/StudyOnTV/';
export const PROJECT_ISSUES_URL = 'https://github.com/chadyi/StudyOnTV/issues';

type StorageLike = Pick<Storage, 'getItem' | 'setItem' | 'removeItem'>;

function safeStorage(kind: 'local' | 'session', override?: StorageLike | null): StorageLike | null {
  if (override !== undefined) return override;
  try {
    return kind === 'local'
      ? typeof localStorage !== 'undefined' ? localStorage : null
      : typeof sessionStorage !== 'undefined' ? sessionStorage : null;
  } catch {
    return null;
  }
}

function tryGetItem(s: StorageLike | null, key: string): string | null {
  if (!s) return null;
  try { return s.getItem(key); } catch { return null; }
}

function trySetItem(s: StorageLike | null, key: string, val: string): void {
  if (!s) return;
  try { s.setItem(key, val); } catch { /* 隐私模式写存储失败时保持内存态不崩溃 */ }
}

function readCommunityCookie(cookieStr?: string): 'joined' | 'dismissed' | '' {
  const raw = cookieStr ?? (typeof document !== 'undefined' && typeof document.cookie === 'string' ? document.cookie : '');
  if (!raw) return '';
  for (const part of raw.split(';')) {
    const eq = part.indexOf('=');
    if (eq <= 0 || part.slice(0, eq).trim() !== COMMUNITY_COOKIE_NAME) continue;
    const val = part.slice(eq + 1).trim();
    if (val === 'joined' || val === 'dismissed') return val;
  }
  return '';
}

function writeCommunityCookie(value: 'joined' | 'dismissed'): void {
  if (typeof document === 'undefined') return;
  try {
    if (value === 'dismissed' && readCommunityCookie() === 'joined') return;
    // Cookie 按主机隔离而不按端口隔离，可跨家长端远程代理每次随机分配的 127.0.0.1:<port> 持久化
    document.cookie = `${COMMUNITY_COOKIE_NAME}=${value}; Path=/; Max-Age=31536000; SameSite=Lax`;
  } catch { /* ignore */ }
}

export function hasCommunityBadge(storage?: StorageLike | null, cookieStr?: string): boolean {
  const raw = tryGetItem(safeStorage('local', storage), COMMUNITY_BADGE_STORAGE_KEY);
  if (raw) {
    if (raw === '1' || raw === 'true') return true;
    try {
      const parsed = JSON.parse(raw);
      if (parsed && (parsed.joined === true || Number(parsed.joinedAt) > 0)) return true;
    } catch { /* ignore corrupted localStorage */ }
  }
  return (storage === undefined || cookieStr !== undefined) && readCommunityCookie(cookieStr) === 'joined';
}

export function grantCommunityBadge(storage?: StorageLike | null, nowMs = Date.now()): void {
  const s = safeStorage('local', storage);
  trySetItem(s, COMMUNITY_BADGE_STORAGE_KEY, JSON.stringify({ joined: true, joinedAt: nowMs }));
  trySetItem(s, COMMUNITY_DISMISSED_STORAGE_KEY, '1');
  if (storage === undefined) writeCommunityCookie('joined');
  if (typeof window !== 'undefined' && typeof window.dispatchEvent === 'function') {
    window.dispatchEvent(new Event(BADGES_CHANGED_EVENT));
  }
}

export function isCommunityPromptSnoozed(
  storage?: StorageLike | null,
  localOverride?: StorageLike | null,
  cookieStr?: string,
): boolean {
  if (tryGetItem(safeStorage('session', storage), COMMUNITY_PROMPT_SESSION_KEY) === '1') return true;
  const ls = localOverride !== undefined ? localOverride : storage === undefined ? safeStorage('local') : null;
  if (tryGetItem(ls, COMMUNITY_DISMISSED_STORAGE_KEY) === '1') return true;
  if (storage === undefined || cookieStr !== undefined) {
    const c = readCommunityCookie(cookieStr);
    if (c === 'dismissed' || c === 'joined') return true;
  }
  return false;
}

export function snoozeCommunityPrompt(storage?: StorageLike | null, localOverride?: StorageLike | null): void {
  trySetItem(safeStorage('session', storage), COMMUNITY_PROMPT_SESSION_KEY, '1');
  const ls = localOverride !== undefined ? localOverride : storage === undefined ? safeStorage('local') : null;
  trySetItem(ls, COMMUNITY_DISMISSED_STORAGE_KEY, '1');
  if (storage === undefined && localOverride === undefined) writeCommunityCookie('dismissed');
}

export async function fetchDeviceCommunityState(
  apiFn: (path: string, method?: string, body?: unknown) => Promise<any>,
): Promise<DeviceCommunityState> {
  try {
    const res = await apiFn(COMMUNITY_BADGE_API, 'GET');
    if (res && typeof res === 'object') {
      const joined = Boolean(res.joined);
      return { supported: true, joined, dismissed: Boolean(res.dismissed) || joined };
    }
    return { supported: false, joined: false, dismissed: false };
  } catch (err: any) {
    const status = Number(err?.status) || 0;
    const transientError = status !== 404 && status !== 405;
    return { supported: false, joined: false, dismissed: false, ...(transientError ? { transientError: true } : {}) };
  }
}

export async function saveDeviceCommunityState(
  apiFn: (path: string, method?: string, body?: unknown) => Promise<any>,
  patch: { joined?: boolean; dismissed?: boolean },
): Promise<void> {
  try { await apiFn(COMMUNITY_BADGE_API, 'PUT', patch); } catch { /* 旧版电视内核无此接口时降级到本地持久化 */ }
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
