import type { BadgeId, MedalShape, MedalTone } from './study-badges';

export type YearSummaryTitleId =
  | 'streak_master' | 'precision_star' | 'wrong_conqueror'
  | 'quiz_marathon' | 'rising_scholar' | 'fresh_start';
export type YearSummaryTimeSlot = 'morning' | 'afternoon' | 'evening' | 'night' | '';
export interface YearSummaryMonth { month: number; answered: number; correct: number; activeDays: number }
export interface YearSummarySubject { subject: string; answered: number; correct: number; accuracy: number }
export interface YearSummaryPeakDay { date: string; answered: number; correct: number }
export interface AnnualMedalVisual { badgeId: BadgeId; tone: MedalTone; shape: MedalShape; mark: string }

export interface YearSummaryData {
  year: number;
  availableYears: number[];
  childId: string;
  childName: string;
  activeDays: number;
  firstActiveDay: string;
  totalAnswered: number;
  totalCorrect: number;
  accuracy: number;
  roundsCompleted: number;
  longestStreak: number;
  masteredCount: number;
  conqueredWrongCount: number;
  earnedMinutes: number;
  watchMinutes: number;
  peakDay: YearSummaryPeakDay | null;
  peakHour: number;
  timeSlot: YearSummaryTimeSlot;
  titleId: YearSummaryTitleId;
  monthly: YearSummaryMonth[];
  subjects: YearSummarySubject[];
  fallback: boolean;
}

const VALID_TITLES = new Set<YearSummaryTitleId>([
  'streak_master', 'precision_star', 'wrong_conqueror', 'quiz_marathon', 'rising_scholar', 'fresh_start',
]);
const VALID_SLOTS = new Set<YearSummaryTimeSlot>(['morning', 'afternoon', 'evening', 'night', '']);
const nonNegInt = (v: unknown) => (Number.isFinite(Number(v)) && Number(v) > 0 ? Math.round(Number(v)) : 0);
const clampPct = (v: unknown) => (Number.isFinite(Number(v)) ? Math.min(100, Math.max(0, Math.round(Number(v)))) : 0);

export function pickAnnualTitle(s: {
  totalAnswered: number; accuracy: number; activeDays: number; longestStreak: number; conqueredWrongCount: number;
}): YearSummaryTitleId {
  if (s.longestStreak >= 14 || s.activeDays >= 60) return 'streak_master';
  if (s.totalAnswered >= 50 && s.accuracy >= 90) return 'precision_star';
  if (s.conqueredWrongCount >= 15) return 'wrong_conqueror';
  if (s.totalAnswered >= 300) return 'quiz_marathon';
  if (s.totalAnswered >= 20) return 'rising_scholar';
  return 'fresh_start';
}

export function yearSummaryMedal(data: YearSummaryData): AnnualMedalVisual {
  switch (data.titleId) {
    case 'streak_master':
      return { badgeId: 'streak7', tone: 'amber', shape: 'hexagon', mark: `${data.longestStreak || data.activeDays}D` };
    case 'precision_star':
      return { badgeId: 'accuracy90', tone: 'blue', shape: 'circle', mark: `${data.accuracy}%` };
    case 'wrong_conqueror':
      return { badgeId: 'wrongClear', tone: 'violet', shape: 'rosette', mark: `+${data.conqueredWrongCount}` };
    case 'quiz_marathon':
      return {
        badgeId: 'century', tone: 'gold', shape: 'shield',
        mark: data.totalAnswered >= 1000 ? `${(data.totalAnswered / 1000).toFixed(1)}k` : String(data.totalAnswered),
      };
    case 'rising_scholar':
      return { badgeId: 'starter', tone: 'emerald', shape: 'octagon', mark: String(data.totalAnswered) };
    default:
      return { badgeId: 'starter', tone: 'emerald', shape: 'circle', mark: String(data.year).slice(-2) };
  }
}

// 多数家庭只用了一两个月，活跃月不超过这个数时改画「相伴足迹」，不铺 12 根空柱
export const JOURNEY_MAX_MONTHS = 3;

/** 实际活跃月份与首尾活跃月之间的连续区间，长图与弹窗共用同一判定。 */
export function activeMonthSpan(data: YearSummaryData) {
  const active = data.monthly.filter(m => m.answered > 0);
  if (active.length === 0) return { active, range: active, journey: true };
  const first = active[0].month;
  const last = active[active.length - 1].month;
  return {
    active,
    range: data.monthly.filter(m => m.month >= first && m.month <= last),
    journey: active.length <= JOURNEY_MAX_MONTHS,
  };
}

export function formatHourWindow(hour: number): string {
  if (!Number.isInteger(hour) || hour < 0 || hour > 23) return '';
  return `${String(hour).padStart(2, '0')}:00–${String((hour + 1) % 24).padStart(2, '0')}:00`;
}

export function normalizeYearSummary(raw: any, fallbackChildName = ''): YearSummaryData {
  const yNum = Number(raw?.year);
  const year = Number.isInteger(yNum) && yNum >= 2020 && yNum <= 2100 ? yNum : new Date().getFullYear();
  const years = Array.isArray(raw?.availableYears)
    ? raw.availableYears.map(Number).filter((y: number) => Number.isInteger(y) && y >= 2020 && y <= 2100)
    : [year];
  if (!years.includes(year)) years.push(year);
  const availableYears = Array.from(new Set<number>(years)).sort((a, b) => b - a);

  const monthMap = new Map<number, YearSummaryMonth>();
  if (Array.isArray(raw?.monthly)) {
    for (const item of raw.monthly) {
      const m = Number(item?.month);
      if (Number.isInteger(m) && m >= 1 && m <= 12) {
        monthMap.set(m, { month: m, answered: nonNegInt(item?.answered), correct: nonNegInt(item?.correct), activeDays: nonNegInt(item?.activeDays) });
      }
    }
  }
  const monthly = Array.from({ length: 12 }, (_, i) => monthMap.get(i + 1) || { month: i + 1, answered: 0, correct: 0, activeDays: 0 });

  const subjects: YearSummarySubject[] = Array.isArray(raw?.subjects)
    ? raw.subjects
        .map((item: any) => {
          const answered = nonNegInt(item?.answered);
          const correct = Math.min(answered, nonNegInt(item?.correct));
          const accuracy = item?.accuracy != null ? clampPct(item.accuracy) : answered > 0 ? Math.round((correct * 100) / answered) : 0;
          return { subject: String(item?.subject || '').trim(), answered, correct, accuracy };
        })
        .filter((item: YearSummarySubject) => item.subject && item.answered > 0)
        .slice(0, 6)
    : [];

  const totalAnswered = nonNegInt(raw?.totalAnswered);
  const totalCorrect = Math.min(totalAnswered, nonNegInt(raw?.totalCorrect));
  const accuracy = raw?.accuracy != null ? clampPct(raw.accuracy) : totalAnswered > 0 ? Math.round((totalCorrect * 100) / totalAnswered) : 0;
  const activeDays = nonNegInt(raw?.activeDays);
  const longestStreak = nonNegInt(raw?.longestStreak);
  const conqueredWrongCount = nonNegInt(raw?.conqueredWrongCount);
  const rawTitle = String(raw?.titleId || '') as YearSummaryTitleId;
  const titleId = VALID_TITLES.has(rawTitle) ? rawTitle : pickAnnualTitle({ totalAnswered, accuracy, activeDays, longestStreak, conqueredWrongCount });
  const rawSlot = String(raw?.timeSlot || '') as YearSummaryTimeSlot;
  const timeSlot: YearSummaryTimeSlot = VALID_SLOTS.has(rawSlot) ? rawSlot : '';
  const peakHour = Number.isInteger(Number(raw?.peakHour)) && Number(raw.peakHour) >= 0 && Number(raw.peakHour) <= 23 ? Number(raw.peakHour) : -1;
  const p = raw?.peakDay;
  const peakDay: YearSummaryPeakDay | null =
    p && typeof p === 'object' && nonNegInt(p.answered) > 0
      ? { date: String(p.date || ''), answered: nonNegInt(p.answered), correct: nonNegInt(p.correct) }
      : null;

  return {
    year, availableYears, childId: String(raw?.childId || ''), childName: String(raw?.childName || '').trim() || fallbackChildName,
    activeDays, firstActiveDay: String(raw?.firstActiveDay || ''), totalAnswered, totalCorrect, accuracy,
    roundsCompleted: nonNegInt(raw?.roundsCompleted), longestStreak, masteredCount: nonNegInt(raw?.masteredCount),
    conqueredWrongCount, earnedMinutes: nonNegInt(raw?.earnedMinutes), watchMinutes: nonNegInt(raw?.watchMinutes),
    peakDay, peakHour, timeSlot, titleId, monthly, subjects, fallback: Boolean(raw?.fallback),
  };
}

/** 旧版电视未升级 :runtime 时，基于 60/90 天基础统计接口降级拼装年度摘要。 */
export function buildFallbackYearSummary(opts: {
  analytics?: any; historyItems?: any[]; state?: any; childName?: string; year?: number; now?: Date;
}): YearSummaryData {
  const year = opts.year || (opts.now || new Date()).getFullYear();
  const items = Array.isArray(opts.historyItems) ? opts.historyItems : [];
  const overview = opts.analytics?.overview || {};
  const study = opts.state?.study || {};
  const monthly: YearSummaryMonth[] = Array.from({ length: 12 }, (_, i) => ({ month: i + 1, answered: 0, correct: 0, activeDays: 0 }));

  let histAnswered = 0; let histCorrect = 0; let activeDays = 0; let roundsCompleted = 0;
  let watchMinutes = 0; let curStreak = 0; let bestStreak = 0; let firstActiveDay = '';
  let peakDay: YearSummaryPeakDay | null = null;

  for (const item of items.slice().reverse()) {
    const dateStr = String(item?.date || item?.label || '');
    const mMatch = dateStr.match(/^(\d{4})-(\d{2})-\d{2}$/);
    if (mMatch && Number(mMatch[1]) !== year) continue;
    const ans = nonNegInt(item?.answered);
    const cor = Math.min(ans, Math.round((ans * clampPct(item?.accuracy)) / 100));
    watchMinutes += nonNegInt(item?.watch);
    roundsCompleted += nonNegInt(item?.rounds);
    if (ans > 0) {
      histAnswered += ans; histCorrect += cor; activeDays++; curStreak++;
      if (curStreak > bestStreak) bestStreak = curStreak;
      if (!firstActiveDay && dateStr) firstActiveDay = dateStr;
      if (!peakDay || ans >= peakDay.answered) peakDay = { date: dateStr, answered: ans, correct: cor };
      if (mMatch) {
        const m = Number(mMatch[2]);
        if (m >= 1 && m <= 12) { monthly[m - 1].answered += ans; monthly[m - 1].correct += cor; monthly[m - 1].activeDays += 1; }
      }
    } else {
      curStreak = 0;
    }
  }

  const totalAnswered = Math.max(histAnswered, nonNegInt(overview.totalAnswered ?? overview.answered));
  const accuracy = histAnswered > 0 ? Math.round((histCorrect * 100) / histAnswered) : clampPct(overview.accuracyPercent ?? overview.accuracy);
  const subjects: YearSummarySubject[] = Array.isArray(opts.analytics?.bySubject)
    ? opts.analytics.bySubject
        .map((s: any) => {
          const answered = nonNegInt(s?.answered);
          const acc = clampPct(s?.accuracy);
          return { subject: String(s?.subject || '').trim(), answered, correct: Math.round((answered * acc) / 100), accuracy: acc };
        })
        .filter((s: YearSummarySubject) => s.subject && s.answered > 0)
        .sort((a: YearSummarySubject, b: YearSummarySubject) => b.answered - a.answered)
        .slice(0, 6)
    : [];

  return normalizeYearSummary({
    year, availableYears: [year], childId: String(opts.state?.activeChild || ''), childName: opts.childName || '',
    activeDays, firstActiveDay, totalAnswered, totalCorrect: histAnswered > 0 ? histCorrect : Math.round((totalAnswered * accuracy) / 100),
    accuracy, roundsCompleted, longestStreak: Math.max(bestStreak, nonNegInt(overview.streakDays ?? study.streakDays)),
    masteredCount: nonNegInt(overview.masteredQuestions ?? study.masteredCount), conqueredWrongCount: 0,
    earnedMinutes: 0, watchMinutes, peakDay, peakHour: -1, timeSlot: '', monthly, subjects, fallback: true,
  }, opts.childName || '');
}

export async function fetchYearSummary(
  requestApi: (path: string) => Promise<any>, year?: number, fallbackChildName = '',
): Promise<YearSummaryData> {
  const query = year ? `?year=${encodeURIComponent(String(year))}` : '';
  try {
    const raw = await requestApi(`/api/runtime-ext/year-summary${query}`);
    if (raw && raw.ok !== false && Number(raw.year) >= 2020) return normalizeYearSummary(raw, fallbackChildName);
  } catch { /* 旧版设备尚未升级 :runtime 时自动降级 */ }
  const settle = <T,>(p: Promise<T>) =>
    p.then(
      value => ({ status: 'fulfilled' as const, value }),
      reason => ({ status: 'rejected' as const, reason }),
    );
  const [analyticsRes, historyRes, stateRes] = await Promise.all([
    settle(requestApi('/api/analytics?days=60')),
    settle(requestApi('/api/history?days=90')),
    settle(requestApi('/api/state')),
  ]);
  return buildFallbackYearSummary({
    analytics: analyticsRes.status === 'fulfilled' ? analyticsRes.value : undefined,
    historyItems: historyRes.status === 'fulfilled' ? historyRes.value?.items : undefined,
    state: stateRes.status === 'fulfilled' ? stateRes.value : undefined,
    childName: fallbackChildName, year,
  });
}

/** 开发预览模拟响应。 */
export function handlePreviewYearSummary(route: string, path: string, activeChild: string, childName: string, masteredCount: number) {
  if (route !== '/api/runtime-ext/year-summary') return null;
  const reqYear = Number(new URLSearchParams(path.split('?')[1] || '').get('year'));
  if (reqYear === 2027) {
    return {
      ok: true, year: 2027, availableYears: [2027, 2026, 2025], childId: activeChild, childName,
      activeDays: 1, firstActiveDay: '2027-01-01', totalAnswered: 18, totalCorrect: 16, accuracy: 89,
      roundsCompleted: 2, longestStreak: 1, masteredCount, conqueredWrongCount: 2, earnedMinutes: 25, watchMinutes: 18,
      peakDay: { date: '2027-01-01', answered: 18, correct: 16 }, peakHour: 19, timeSlot: 'evening', titleId: 'fresh_start',
      monthly: Array.from({ length: 12 }, (_, i) => ({ month: i + 1, answered: i === 0 ? 18 : 0, correct: i === 0 ? 16 : 0, activeDays: i === 0 ? 1 : 0 })),
      subjects: [{ subject: '数学', answered: 10, correct: 9, accuracy: 90 }, { subject: '语文', answered: 8, correct: 7, accuracy: 88 }],
    };
  }
  if (reqYear === 2025) {
    // 样张 B：下半年开始使用的多月家庭，验证月度曲线
    const counts = [0, 0, 0, 0, 0, 0, 96, 148, 172, 158, 204, 236];
    return {
      ok: true, year: 2025, availableYears: [2027, 2026, 2025], childId: activeChild, childName,
      activeDays: 132, firstActiveDay: '2025-07-03', totalAnswered: 1014, totalCorrect: 903, accuracy: 89,
      roundsCompleted: 118, longestStreak: 23, masteredCount: Math.max(masteredCount, 352), conqueredWrongCount: 41,
      earnedMinutes: 1460, watchMinutes: 1120, peakDay: { date: '2025-12-20', answered: 54, correct: 50 }, peakHour: 20,
      timeSlot: 'evening', titleId: 'streak_master',
      monthly: counts.map((ans, i) => ({ month: i + 1, answered: ans, correct: Math.round(ans * 0.89), activeDays: Math.min(27, Math.round(ans / 8)) })),
      subjects: [
        { subject: '数学', answered: 452, correct: 398, accuracy: 88 },
        { subject: '语文', answered: 318, correct: 293, accuracy: 92 },
        { subject: '英语', answered: 244, correct: 212, accuracy: 87 },
      ],
    };
  }
  // 样张 A（默认）：11 月中旬才开始用、只有两个月记录的典型家庭
  return {
    ok: true, year: 2026, availableYears: [2027, 2026, 2025], childId: activeChild, childName,
    activeDays: 41, firstActiveDay: '2026-11-14', totalAnswered: 648, totalCorrect: 575, accuracy: 89,
    roundsCompleted: 52, longestStreak: 12, masteredCount: Math.max(masteredCount, 186), conqueredWrongCount: 23,
    earnedMinutes: 620, watchMinutes: 455, peakDay: { date: '2026-12-20', answered: 46, correct: 42 }, peakHour: 20,
    timeSlot: 'evening', titleId: 'wrong_conqueror',
    monthly: Array.from({ length: 12 }, (_, i) => ({
      month: i + 1,
      answered: i === 10 ? 236 : i === 11 ? 412 : 0,
      correct: i === 10 ? 207 : i === 11 ? 368 : 0,
      activeDays: i === 10 ? 14 : i === 11 ? 27 : 0,
    })),
    subjects: [
      { subject: '数学', answered: 286, correct: 252, accuracy: 88 },
      { subject: '英语', answered: 214, correct: 195, accuracy: 91 },
      { subject: '语文', answered: 148, correct: 128, accuracy: 87 },
    ],
  };
}
