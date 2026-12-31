import { t } from '@/i18n';
import { formatHourWindow, type YearSummaryData, type YearSummaryTimeSlot, type YearSummaryTitleId } from '@/lib/year-summary';
import type { YearSummaryPosterOptions } from '@/lib/year-summary-poster';

export function titleCopy(id: YearSummaryTitleId): { name: string; desc: string } {
  switch (id) {
    case 'streak_master':
      return { name: t('yearSummary.titleStreakName'), desc: t('yearSummary.titleStreakDesc') };
    case 'precision_star':
      return { name: t('yearSummary.titlePrecisionName'), desc: t('yearSummary.titlePrecisionDesc') };
    case 'wrong_conqueror':
      return { name: t('yearSummary.titleWrongName'), desc: t('yearSummary.titleWrongDesc') };
    case 'quiz_marathon':
      return { name: t('yearSummary.titleMarathonName'), desc: t('yearSummary.titleMarathonDesc') };
    case 'rising_scholar':
      return { name: t('yearSummary.titleRisingName'), desc: t('yearSummary.titleRisingDesc') };
    default:
      return { name: t('yearSummary.titleFreshName'), desc: t('yearSummary.titleFreshDesc') };
  }
}

function slotLabel(slot: YearSummaryTimeSlot): string {
  switch (slot) {
    case 'morning':
      return t('yearSummary.slotMorning');
    case 'afternoon':
      return t('yearSummary.slotAfternoon');
    case 'evening':
      return t('yearSummary.slotEvening');
    case 'night':
      return t('yearSummary.slotNight');
    default:
      return '—';
  }
}

function formatDuration(minutes: number): string {
  if (minutes <= 0) return t('yearSummary.zeroMinutes');
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  if (h > 0 && m > 0) return t('yearSummary.hoursMinutes', { p1: h, p2: m });
  if (h > 0) return t('yearSummary.hoursOnly', { p1: h });
  return t('yearSummary.minutesOnly', { p1: m });
}

export function buildHighlights(summary: YearSummaryData) {
  const list: { label: string; value: string; note: string }[] = [];
  if (summary.peakDay) {
    list.push({
      label: t('yearSummary.peakDayLabel'),
      value: `${summary.peakDay.answered}${t('common.t009')}`,
      note: summary.peakDay.date,
    });
  }
  if (summary.timeSlot) {
    list.push({
      label: t('yearSummary.timeSlotLabel'),
      value: slotLabel(summary.timeSlot),
      note: formatHourWindow(summary.peakHour) || t('yearSummary.activeDaysShort', { p1: summary.activeDays }),
    });
  }
  if (summary.earnedMinutes > 0 || summary.watchMinutes > 0) {
    const useEarned = summary.earnedMinutes > 0;
    list.push({
      label: useEarned ? t('yearSummary.earnedTimeLabel') : t('yearSummary.watchTimeLabel'),
      value: formatDuration(useEarned ? summary.earnedMinutes : summary.watchMinutes),
      note:
        useEarned && summary.watchMinutes > 0
          ? t('yearSummary.watchedSub', { p1: formatDuration(summary.watchMinutes) })
          : t('yearSummary.roundsSub', { p1: summary.roundsCompleted }),
    });
  }
  if (list.length === 0) {
    list.push({
      label: t('yearSummary.activeDaysLabel'),
      value: `${summary.activeDays}${t('records.t071')}`,
      note: summary.firstActiveDay || String(summary.year),
    });
  }
  return list;
}

export function peakMonthOf(summary: YearSummaryData) {
  return summary.monthly.reduce(
    (best, cur) => (cur.answered > best.answered ? cur : best),
    summary.monthly[0] || { month: 1, answered: 0, correct: 0, activeDays: 0 },
  );
}

export function metricItems(summary: YearSummaryData): { label: string; value: string }[] {
  return [
    { label: t('yearSummary.metricAnswered'), value: `${summary.totalAnswered}${t('common.t009')}` },
    { label: t('yearSummary.metricAccuracy'), value: summary.totalAnswered > 0 ? `${summary.accuracy}%` : '—' },
    { label: t('yearSummary.metricStreak'), value: `${summary.longestStreak}${t('records.t071')}` },
    { label: t('yearSummary.metricConquered'), value: `${summary.conqueredWrongCount}${t('common.t009')}` },
  ];
}

export function monthRowNote(m: YearSummaryData['monthly'][number]) {
  const acc = m.answered > 0 ? Math.round((Math.min(m.correct, m.answered) * 100) / m.answered) : 0;
  return t('yearSummary.monthRowNote', { p1: m.activeDays, p2: acc });
}

export function buildYearPosterOptions(summary: YearSummaryData, displayName: string, memoryMode: boolean): YearSummaryPosterOptions {
  const info = titleCopy(summary.titleId);
  const [answered, accuracy, streak, conquered] = metricItems(summary);
  // 只用了一两个月的家庭不宜称「年度报告」，改用「学习纪念」
  const reportTag = memoryMode ? t('yearSummary.memoryTag', { p1: summary.year }) : t('yearSummary.reportTag', { p1: summary.year });
  return {
    data: summary,
    reportTag,
    childName: displayName,
    sinceLine: summary.firstActiveDay
      ? t('yearSummary.sinceDate', { p1: summary.firstActiveDay, p2: summary.activeDays })
      : t('yearSummary.activeDaysDesc', { p1: summary.activeDays }),
    titleEyebrow: t('yearSummary.titleEyebrow'),
    titleName: info.name,
    titleDesc: info.desc,
    cells: [
      { ...answered, note: t('yearSummary.roundsSub', { p1: summary.roundsCompleted }) },
      { ...accuracy, note: t('yearSummary.correctNote', { p1: summary.totalCorrect }) },
      { ...streak, note: t('yearSummary.activeDaysShort', { p1: summary.activeDays }) },
      { ...conquered, note: t('yearSummary.masteredNote', { p1: summary.masteredCount }) },
    ],
    monthlyHeading: t('yearSummary.monthlyTitle'),
    journeyHeading: t('yearSummary.journeyTitle'),
    monthLabels: summary.monthly.map(m => t('yearSummary.monthShort', { p1: m.month })),
    countSuffix: t('common.t009'),
    subjectsHeading: t('yearSummary.subjectsTitle'),
    highlights: buildHighlights(summary),
    footerLine: `${t('brand.name')} · chadyi.github.io/StudyOnTV`,
  };
}
