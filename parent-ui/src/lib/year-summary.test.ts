import assert from 'node:assert/strict';
import {
  buildFallbackYearSummary,
  fetchYearSummary,
  formatHourWindow,
  normalizeYearSummary,
  pickAnnualTitle,
  yearSummaryMedal,
} from './year-summary.ts';

// 1. 服务端年度数据归一化与边界裁剪
{
  const data = normalizeYearSummary(
    {
      year: 2026,
      availableYears: [2025, 2026],
      childId: 'c1',
      childName: '小明',
      activeDays: 72,
      firstActiveDay: '2026-02-01',
      totalAnswered: 1280,
      totalCorrect: 1120,
      accuracy: 88,
      roundsCompleted: 140,
      longestStreak: 19,
      masteredCount: 410,
      conqueredWrongCount: 42,
      earnedMinutes: 1400,
      watchMinutes: 980,
      peakDay: { date: '2026-10-03', answered: 64, correct: 59 },
      peakHour: 20,
      timeSlot: 'evening',
      titleId: 'streak_master',
      monthly: [{ month: 10, answered: 220, correct: 200, activeDays: 24 }],
      subjects: [{ subject: '数学', answered: 520, correct: 468, accuracy: 90 }],
    },
    '默认',
  );
  assert.equal(data.year, 2026);
  assert.deepEqual(data.availableYears, [2026, 2025]);
  assert.equal(data.monthly.length, 12);
  assert.equal(data.monthly[9].answered, 220);
  assert.equal(data.monthly[0].answered, 0);
  assert.equal(data.fallback, false);
  assert.deepEqual(yearSummaryMedal(data), { badgeId: 'streak7', tone: 'amber', shape: 'hexagon', mark: '19D' });
}

// 2. 旧版设备降级聚合（90 天历史 + 学科分析）
{
  const fallback = buildFallbackYearSummary({
    year: 2026,
    childName: '小红',
    analytics: {
      overview: { totalAnswered: 120, accuracyPercent: 92, streakDays: 4, masteredQuestions: 65 },
      bySubject: [
        { subject: '英语', answered: 50, accuracy: 94 },
        { subject: '数学', answered: 70, accuracy: 90 },
      ],
    },
    historyItems: [
      { date: '2026-12-04', answered: 25, accuracy: 92, watch: 30, rounds: 3 },
      { date: '2026-12-03', answered: 15, accuracy: 87, watch: 20, rounds: 2 },
      { date: '2026-12-02', answered: 0, accuracy: 0, watch: 10, rounds: 0 },
      { date: '2026-12-01', answered: 10, accuracy: 90, watch: 15, rounds: 1 },
    ],
  });
  assert.equal(fallback.fallback, true);
  assert.equal(fallback.childName, '小红');
  assert.equal(fallback.activeDays, 3);
  assert.equal(fallback.firstActiveDay, '2026-12-01');
  assert.equal(fallback.peakDay?.date, '2026-12-04');
  assert.equal(fallback.peakDay?.answered, 25);
  assert.equal(fallback.monthly[11].answered, 50);
  assert.equal(fallback.subjects[0].subject, '数学');
  assert.equal(fallback.watchMinutes, 75);
  assert.equal(fallback.roundsCompleted, 6);
  assert.equal(fallback.titleId, 'precision_star');
}

// 3. fetchYearSummary 在 404 时无缝降级到旧接口
{
  const data = await fetchYearSummary(async (path: string) => {
    if (path.startsWith('/api/runtime-ext/year-summary')) throw new Error('404');
    if (path.startsWith('/api/analytics')) return { overview: { totalAnswered: 40, accuracyPercent: 85, streakDays: 3 }, bySubject: [{ subject: '语文', answered: 40, accuracy: 85 }] };
    if (path.startsWith('/api/history')) return { items: [{ date: '2026-11-20', answered: 40, accuracy: 85, watch: 25, rounds: 2 }] };
    return { activeChild: '', study: { streakDays: 3, masteredCount: 20 } };
  }, 2026, '果果');
  assert.equal(data.fallback, true);
  assert.equal(data.totalAnswered, 40);
  assert.equal(data.subjects[0].subject, '语文');
}

// 4. 称号分级与时段格式化边界
{
  assert.equal(
    pickAnnualTitle({ totalAnswered: 60, accuracy: 91, activeDays: 10, longestStreak: 4, conqueredWrongCount: 2 }),
    'precision_star',
  );
  assert.equal(
    pickAnnualTitle({ totalAnswered: 80, accuracy: 78, activeDays: 18, longestStreak: 5, conqueredWrongCount: 18 }),
    'wrong_conqueror',
  );
  assert.equal(formatHourWindow(20), '20:00–21:00');
  assert.equal(formatHourWindow(23), '23:00–00:00');
  assert.equal(formatHourWindow(-1), '');
}

console.log('PASS year-summary');
