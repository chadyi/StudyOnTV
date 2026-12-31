package com.studyontv.tv

import com.studyontv.runtime.RuntimeYearSummary
import com.studyontv.runtime.RuntimeYearSummary.EventRow
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * 年度学习总结聚合不变量测试：跨年默认选年、连胜计算、错题攻克判定、学科统计与时区隔离。
 */
class RuntimeYearSummaryTest {

    private fun ts(tz: TimeZone, year: Int, month: Int, day: Int, hour: Int = 19): Long =
        Calendar.getInstance(tz).apply {
            set(year, month - 1, day, hour, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun aggregatesAnnualMetricsConqueredWrongsStreakAndDefaultYearOnJanFirst() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val subjects = mapOf("q1" to "数学", "q2" to "数学", "q3" to "英语")
        val rows = listOf(
            // 2026-03-10：q1 先答错，后答对 -> 记入攻克错题
            EventRow("answer", ts(tz, 2026, 3, 10, 19), qid = "q1", correct = false),
            EventRow("answer", ts(tz, 2026, 3, 11, 19), qid = "q1", correct = true),
            // 2026-03-12：连胜第 3 天，最高产日（3 题）
            EventRow("answer", ts(tz, 2026, 3, 12, 20), qid = "q2", correct = true),
            EventRow("answer", ts(tz, 2026, 3, 12, 20), qid = "q3", correct = true),
            EventRow("flashcard", ts(tz, 2026, 3, 12, 20), qid = "q3", correct = false),
            EventRow("quiz_pass", ts(tz, 2026, 3, 12, 20), rewardMinutes = 20.0),
            EventRow("usage", ts(tz, 2026, 3, 12, 21), usageMs = 15 * 60_000L),
            // 2027-01-01：刚跨年仅 1 题 -> 默认应优先展示 2026 年度总结
            EventRow("answer", ts(tz, 2027, 1, 1, 10), qid = "q1", correct = true)
        )

        val summary = RuntimeYearSummary.aggregate(
            rows = rows,
            subjectByQid = subjects,
            childId = "",
            childName = "小明",
            masteredCount = 12,
            timeZone = tz,
            nowMs = ts(tz, 2027, 1, 1, 10),
            requestedYear = null
        )

        assertEquals(2026, summary.getInt("year"))
        assertEquals(5, summary.getInt("totalAnswered"))
        assertEquals(3, summary.getInt("totalCorrect"))
        assertEquals(60, summary.getInt("accuracy"))
        assertEquals(3, summary.getInt("activeDays"))
        assertEquals(3, summary.getInt("longestStreak"))
        assertEquals("2026-03-10", summary.getString("firstActiveDay"))
        assertEquals(1, summary.getInt("conqueredWrongCount"))
        assertEquals(1, summary.getInt("roundsCompleted"))
        assertEquals(20, summary.getInt("earnedMinutes"))
        assertEquals(15, summary.getInt("watchMinutes"))
        assertEquals(20, summary.getInt("peakHour"))
        assertEquals("evening", summary.getString("timeSlot"))
        assertEquals("2026-03-12", summary.getJSONObject("peakDay").getString("date"))
        assertEquals(3, summary.getJSONObject("peakDay").getInt("answered"))

        val topSubject = summary.getJSONArray("subjects").getJSONObject(0)
        assertEquals("数学", topSubject.getString("subject"))
        assertEquals(3, topSubject.getInt("answered"))
        assertEquals(2, topSubject.getInt("correct"))

        val march = summary.getJSONArray("monthly").getJSONObject(2)
        assertEquals(3, march.getInt("month"))
        assertEquals(5, march.getInt("answered"))
        assertEquals(3, march.getInt("activeDays"))
    }

    @Test
    fun picksDistinctTitlesAndHandlesLongestStreakAcrossGaps() {
        assertEquals(4, RuntimeYearSummary.computeLongestStreak(listOf(1, 2, 10, 11, 12, 13, 30)))
        assertEquals("streak_master", RuntimeYearSummary.pickAnnualTitle(40, 80, 15, 14, 2))
        assertEquals("precision_star", RuntimeYearSummary.pickAnnualTitle(80, 92, 10, 5, 3))
        assertEquals("wrong_conqueror", RuntimeYearSummary.pickAnnualTitle(100, 75, 20, 6, 15))
        assertEquals("quiz_marathon", RuntimeYearSummary.pickAnnualTitle(350, 80, 30, 8, 5))
        assertEquals("rising_scholar", RuntimeYearSummary.pickAnnualTitle(25, 70, 5, 2, 1))
        assertEquals("fresh_start", RuntimeYearSummary.pickAnnualTitle(5, 80, 2, 1, 0))
    }
}
