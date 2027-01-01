package com.studyontv.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class LocalStoreAnalyticsTest {

    @Test
    fun inSpacedScopeMatchesWrongOnlyAndAllSemantics() {
        // spacedScope = "all" (wrongOnly = false): every studied question is in scope
        assertTrue(LocalStore.inSpacedScope(wrongOnly = false, lastCorrect = 1, answered = 5, correct = 5))
        assertTrue(LocalStore.inSpacedScope(wrongOnly = false, lastCorrect = -1, answered = 0, correct = 0))

        // spacedScope = "wrong_only" (wrongOnly = true):
        // Never missed (lastCorrect = 1, answered == correct) => excluded
        assertFalse(LocalStore.inSpacedScope(wrongOnly = true, lastCorrect = 1, answered = 5, correct = 5))
        // Unanswered flashcard-only without wrong => excluded
        assertFalse(LocalStore.inSpacedScope(wrongOnly = true, lastCorrect = -1, answered = 0, correct = 0))
        // Last answer was wrong => included
        assertTrue(LocalStore.inSpacedScope(wrongOnly = true, lastCorrect = 0, answered = 1, correct = 0))
        // Currently right, but has historical wrong (answered > correct) => included
        assertTrue(LocalStore.inSpacedScope(wrongOnly = true, lastCorrect = 1, answered = 3, correct = 2))
    }

    @Test
    fun resolveTimeZoneAndStartOfDayRespectPerChildZone() {
        val shanghai = LocalStore.resolveTimeZone("Asia/Shanghai")
        val newYork = LocalStore.resolveTimeZone("America/New_York")
        assertEquals("Asia/Shanghai", shanghai.id)
        assertEquals("America/New_York", newYork.id)

        // Invalid timezone falls back to device default rather than silently shifting to GMT
        assertEquals(TimeZone.getDefault().id, LocalStore.resolveTimeZone("Invalid/Zone_XYZ").id)
        assertEquals("UTC", LocalStore.resolveTimeZone("UTC").id)

        // 2026-06-15T18:00:00Z: Shanghai is 2026-06-16 02:00, New York is 2026-06-15 14:00
        val instantMs = 1781546400000L
        val shanghaiStart = LocalStore.startOfDayMillis(instantMs, shanghai)
        val nyStart = LocalStore.startOfDayMillis(instantMs, newYork)
        assertNotEquals(shanghaiStart, nyStart)
        // Shanghai midnight (2026-06-16 00:00+08 = 2026-06-15 16:00Z) is 12h after NY midnight (2026-06-15 00:00-04 = 2026-06-15 04:00Z)
        assertEquals(12L * 3600_000L, shanghaiStart - nyStart)
    }

    @Test
    fun questionOrderNewFirstPrioritizesUnansweredAndRespectsSpacedWrongOnly() {
        val nowMs = 1_700_000_000_000L
        val sql = buildQuestionOrderSql(
            nowMs = nowMs,
            spaced = true,
            spacedWrongOnly = true,
            sortBy = "random",
            wrongFirst = false,
            coverageFirst = true,
            newFirst = true
        )
        val newTier = "CASE WHEN COALESCE(stats.answered,0)=0 AND COALESCE(stats.presented,0)=0 THEN 0 WHEN COALESCE(stats.answered,0)=0 THEN 1 ELSE 2 END"
        val coverageTier = "CASE WHEN COALESCE(stats.correct,0)=0 THEN 0 ELSE 1 END"
        val spacedWrongDue = "progress.due_at<=$nowMs AND (stats.last_correct=0 OR COALESCE(stats.answered,0)>COALESCE(stats.correct,0))"

        val newIdx = sql.indexOf(newTier)
        val covIdx = sql.indexOf(coverageTier)
        val dueIdx = sql.indexOf(spacedWrongDue)
        assertTrue("newFirst tier missing: $sql", newIdx == 0)
        assertTrue("coverageFirst must follow newFirst: $sql", covIdx > newIdx)
        assertTrue("spaced wrong_only due clause must follow newFirst/coverageFirst: $sql", dueIdx > covIdx)

        val allSpaced = buildQuestionOrderSql(
            nowMs = nowMs,
            spaced = true,
            spacedWrongOnly = false,
            sortBy = "random",
            wrongFirst = false,
            coverageFirst = false,
            newFirst = false
        )
        assertTrue("spaced all mode should not restrict due_at to missed questions: $allSpaced", allSpaced.contains("CASE WHEN progress.due_at<=$nowMs THEN 0"))
        assertFalse(allSpaced.contains("COALESCE(stats.answered,0)>COALESCE(stats.correct,0)"))
    }

    @Test
    fun analyticsOverviewAccuracyIncludesPausedMasteredQuestions() {
        // #234: 答对即掌握把题目置为 enabled=0 后，总正确率与学科正确率仍应纳入历史作答，而活跃题池计数仅算启用题
        val bounds = Array(7) { i -> Triple(i * 86_400_000L, (i + 1) * 86_400_000L, "d$i") }
        val acc = AnalyticsQuestionAccumulator(nowMs = 1_000L, wrongOnly = false, forecastBounds = bounds)

        // 活跃启用题：62 次作答 0 次答对（全在错题里）
        acc.add(
            qid = "active-1", stem = "1+1=?", rawSubject = "数学", level = "一年级", rawBank = "口算",
            type = "single", tip = "", enabled = true, presented = 62, answered = 62, correct = 0,
            lastAt = 500L, lastCorrect = 0, hasProgress = true, intervalDays = 1L, dueAt = 500L
        )
        // 已掌握并自动停用的题：501 次作答 421 次答对
        acc.add(
            qid = "paused-1", stem = "2+2=?", rawSubject = "数学", level = "一年级", rawBank = "口算",
            type = "single", tip = "", enabled = false, presented = 501, answered = 501, correct = 421,
            lastAt = 900L, lastCorrect = 1, hasProgress = true, intervalDays = 30L, dueAt = 900L
        )

        assertEquals(1, acc.totalQuestions)
        assertEquals(1, acc.wrongCount)
        assertEquals(1, acc.hardCandidates.size)
        assertEquals(563, acc.totalAnswered)
        assertEquals(421, acc.totalCorrect)
        assertEquals(75, acc.accuracyPercent)
        assertEquals(75, acc.subjects["数学"]?.accuracy)
        assertEquals(1, acc.subjects["数学"]?.total)
        assertEquals(75, acc.banks["口算"]?.accuracy)
    }

    @Test
    fun analyticsAccumulatorAndScopeSpecIsolateOtherChildQuestions() {
        val bounds = Array(7) { i -> Triple(i * 86_400_000L, (i + 1) * 86_400_000L, "d$i") }
        val scope = QuestionScopeSpec(
            banks = listOf("一年级语文", "默认题库"),
            gradeSubjects = mapOf("一年级" to listOf("语文"))
        )
        assertTrue(scope.matches("一年级语文", "语文", "一年级"))
        assertTrue(scope.matches("", "语文", "一年级"))
        assertFalse(scope.matches("五年级语文", "语文", "五年级"))
        assertFalse(scope.matches("一年级语文", "数学", "一年级"))

        val acc = AnalyticsQuestionAccumulator(nowMs = 1_000L, wrongOnly = false, forecastBounds = bounds)
        // 当前孩子范围内：1 道初学 + 1 道未做过
        acc.add(
            qid = "c1-1", stem = "识字1", rawSubject = "语文", level = "一年级", rawBank = "一年级语文",
            type = "single", tip = "", enabled = true, presented = 2, answered = 2, correct = 2,
            lastAt = 800L, lastCorrect = 1, hasProgress = true, intervalDays = 1L, dueAt = 500L,
            inScope = scope.matches("一年级语文", "语文", "一年级")
        )
        acc.add(
            qid = "c1-2", stem = "识字2", rawSubject = "语文", level = "一年级", rawBank = "",
            type = "single", tip = "", enabled = true, presented = 0, answered = 0, correct = 0,
            lastAt = 0L, lastCorrect = -1, hasProgress = false, intervalDays = 0L, dueAt = 0L,
            inScope = scope.matches("", "语文", "一年级")
        )
        // 另一个孩子题库的未做题：绝不能计入当前孩子的总题数、未做数与语文分母
        acc.add(
            qid = "c2-1", stem = "五年级阅读", rawSubject = "语文", level = "五年级", rawBank = "五年级语文",
            type = "single", tip = "", enabled = true, presented = 0, answered = 0, correct = 0,
            lastAt = 0L, lastCorrect = -1, hasProgress = false, intervalDays = 0L, dueAt = 0L,
            inScope = scope.matches("五年级语文", "语文", "五年级")
        )
        // 当前孩子曾经答过但后来移出范围的旧题：保留总答题数与正确率，但不污染当前掌握进度分母
        acc.add(
            qid = "old-1", stem = "旧口算", rawSubject = "数学", level = "一年级", rawBank = "旧口算",
            type = "single", tip = "", enabled = true, presented = 4, answered = 4, correct = 3,
            lastAt = 700L, lastCorrect = 1, hasProgress = true, intervalDays = 30L, dueAt = 2_000L,
            inScope = scope.matches("旧口算", "数学", "一年级")
        )

        assertEquals(2, acc.totalQuestions)
        assertEquals(1, acc.unseen)
        assertEquals(1, acc.learning)
        assertEquals(0, acc.mature)
        assertEquals(2, acc.subjects["语文"]?.total)
        assertEquals(null, acc.subjects["数学"])
        assertEquals(6, acc.totalAnswered)
        assertEquals(5, acc.totalCorrect)
        assertEquals(83, acc.accuracyPercent)
    }
}
