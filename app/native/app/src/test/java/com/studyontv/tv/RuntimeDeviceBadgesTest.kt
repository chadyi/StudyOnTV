package com.studyontv.tv

import com.studyontv.runtime.RuntimeDeviceBadges
import com.studyontv.runtime.RuntimeDeviceBadges.AnswerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设备端学习徽章聚合不变量测试：累计题量、近 7 天窗口边界与无记录空值处理。
 */
class RuntimeDeviceBadgesTest {

    @Test
    fun summarizesCumulativeAndRollingSevenDayStats() {
        val weekStart = 1_700_000_000_000L
        val rows = listOf(
            AnswerEvent("answer", weekStart - 86_400_000L, correct = false),
            AnswerEvent("quiz", weekStart - 200_000L, legacyTotal = 5, legacyCorrect = 4),
            AnswerEvent("answer", weekStart + 1_000L, correct = true),
            AnswerEvent("flashcard", weekStart + 2_000L, correct = true),
            AnswerEvent("answer", weekStart + 3_000L, correct = false)
        )

        val out = RuntimeDeviceBadges.summarize(rows, weekStart, "kid-1")
        assertEquals("kid-1", out.getString("childId"))
        assertEquals(9, out.getInt("totalAnswered"))
        assertEquals(3, out.getInt("weekAnswered"))
        assertEquals(2, out.getInt("weekCorrect"))
        assertEquals(67, out.getInt("weekAccuracy"))
    }

    @Test
    fun returnsNullWeekAccuracyWhenNoRecentAnswers() {
        val out = RuntimeDeviceBadges.summarize(emptyList(), 1_700_000_000_000L, "")
        assertEquals(0, out.getInt("totalAnswered"))
        assertEquals(0, out.getInt("weekAnswered"))
        assertTrue(out.isNull("weekAccuracy"))
    }
}
