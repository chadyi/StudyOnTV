import { t } from '@/i18n';
import { formatHourWindow, type YearSummaryData, type YearSummaryTimeSlot, type YearSummaryTitleId } from '@/lib/year-summary';
import type { HighlightIcon } from '@/lib/year-summary-poster-emblem';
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
  const list: { label: string; value: string; note: string; icon: HighlightIcon }[] = [];
  if (summary.peakDay) {
    list.push({
      label: t('yearSummary.peakDayLabel'),
      value: `${summary.peakDay.answered}${t('common.t009')}`,
      note: summary.peakDay.date,
      icon: 'day',
    });
  }
  if (summary.timeSlot) {
    list.push({
      label: t('yearSummary.timeSlotLabel'),
      value: slotLabel(summary.timeSlot),
      note: formatHourWindow(summary.peakHour) || t('yearSummary.activeDaysShort', { p1: summary.activeDays }),
      icon: 'clock',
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
      icon: 'time',
    });
  }
  if (list.length === 0) {
    list.push({
      label: t('yearSummary.activeDaysLabel'),
      value: `${summary.activeDays}${t('records.t071')}`,
      note: summary.firstActiveDay || String(summary.year),
      icon: 'calendar',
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

export function metricItems(summary: YearSummaryData): YearSummaryPosterOptions['metrics'] {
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
  const peak = peakMonthOf(summary);
  return {
    data: summary,
    brandName: t('brand.name'),
    // 只用了一两个月的家庭不宜称「年度报告」，改用「学习纪念」
    reportTag: memoryMode ? t('yearSummary.memoryTag', { p1: summary.year }) : t('yearSummary.reportTag', { p1: summary.year }),
    childName: displayName,
    subtitleLine: summary.firstActiveDay
      ? t('yearSummary.sinceDate', { p1: summary.firstActiveDay, p2: summary.activeDays })
      : t('yearSummary.activeDaysDesc', { p1: summary.activeDays }),
    titleEyebrow: t('yearSummary.titleEyebrow'),
    titleName: info.name,
    titleDesc: info.desc,
    activeDaysBadge: t('yearSummary.activeRoundsBadge', { p1: summary.activeDays, p2: summary.roundsCompleted }),
    metrics: metricItems(summary),
    monthlyHeading: t('yearSummary.monthlyTitle'),
    monthlyPeakNote: peak.answered > 0 ? t('yearSummary.peakMonthNote', { p1: peak.month, p2: peak.answered }) : '',
    monthLabels: summary.monthly.map(m => t('yearSummary.monthShort', { p1: m.month })),
    journeyHeading: t('yearSummary.journeyTitle'),
    monthRowNotes: summary.monthly.map(monthRowNote),
    subjectsHeading: t('yearSummary.subjectsTitle'),
    subjectsEmpty: t('yearSummary.subjectsEmpty'),
    subjectCountSuffix: t('common.t009'),
    highlights: buildHighlights(summary),
    footerSite: 'chadyi.github.io/StudyOnTV',
  };
}
