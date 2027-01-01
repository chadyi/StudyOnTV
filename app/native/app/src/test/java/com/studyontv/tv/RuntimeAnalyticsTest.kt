package com.studyontv.tv

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.runtime.RuntimeAnalytics
import com.studyontv.runtime.RuntimeEntryImpl
import com.studyontv.runtime.RuntimeScopeMatcher
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder

/**
 * 热更内核侧学情范围隔离与 inScope=1 题库列表过滤不变量测试。
 */
class RuntimeAnalyticsTest {

    @Test
    fun runtimeAnalyticsAggregatesStrictlyWithinActiveChildScope() {
        val bounds = Array(7) { i -> Triple(i * 86_400_000L, (i + 1) * 86_400_000L, "d$i") }
        val rows = listOf(
            RuntimeAnalytics.QuestionRow(
                qid = "q1", stem = "一年级语文1", rawSubject = "语文", level = "一年级", rawBank = "一年级语文",
                type = "single", tip = "", enabled = true, presented = 2, answered = 2, correct = 2,
                lastAt = 800L, lastCorrect = 1, hasProgress = true, intervalDays = 1L, dueAt = 500L
            ),
            RuntimeAnalytics.QuestionRow(
                qid = "q2", stem = "一年级语文2", rawSubject = "语文", level = "一年级", rawBank = "一年级语文",
                type = "single", tip = "", enabled = true, presented = 0, answered = 0, correct = 0,
                lastAt = 0L, lastCorrect = -1, hasProgress = false, intervalDays = 0L, dueAt = 0L
            ),
            // 停用的已掌握题仍在当前孩子范围内（#234）：计入学科与总正确率，不计入活跃分母
            RuntimeAnalytics.QuestionRow(
                qid = "q3", stem = "一年级语文已停用", rawSubject = "语文", level = "一年级", rawBank = "一年级语文",
                type = "single", tip = "", enabled = false, presented = 4, answered = 4, correct = 3,
                lastAt = 900L, lastCorrect = 1, hasProgress = true, intervalDays = 30L, dueAt = 900L
            ),
            // 另一个孩子的题库：不应拉高当前孩子的未做过与分科目分母
            RuntimeAnalytics.QuestionRow(
                qid = "q4", stem = "五年级语文", rawSubject = "语文", level = "五年级", rawBank = "五年级语文",
                type = "single", tip = "", enabled = true, presented = 0, answered = 0, correct = 0,
                lastAt = 0L, lastCorrect = -1, hasProgress = false, intervalDays = 0L, dueAt = 0L
            ),
            RuntimeAnalytics.QuestionRow(
                qid = "q5", stem = "五年级英语", rawSubject = "英语", level = "五年级", rawBank = "五年级英语",
                type = "single", tip = "", enabled = true, presented = 0, answered = 0, correct = 0,
                lastAt = 0L, lastCorrect = -1, hasProgress = false, intervalDays = 0L, dueAt = 0L
            )
        )

        val childCfg = JSONObject().put("quizBanks", JSONArray(listOf("一年级语文")))
        val scoped = RuntimeAnalytics.aggregateQuestions(rows, childCfg, nowMs = 1_000L, forecastBounds = bounds)
        assertNotNull(scoped)
        val ov = scoped!!.getJSONObject("overviewPatch")
        val mat = scoped.getJSONObject("maturity")
        val bySubject = scoped.getJSONArray("bySubject")

        assertEquals(2, ov.getInt("totalQuestions"))
        assertEquals(1, ov.getInt("studiedQuestions"))
        assertEquals(1, ov.getInt("dueNow"))
        assertEquals(6, ov.getInt("totalAnswered"))
        assertEquals(5, ov.getInt("totalCorrect"))
        assertEquals(83, ov.getInt("accuracyPercent"))
        assertEquals(1, mat.getInt("unseen"))
        assertEquals(1, mat.getInt("learning"))
        assertEquals(1, bySubject.length())
        assertEquals("语文", bySubject.getJSONObject(0).getString("subject"))
        assertEquals(2, bySubject.getJSONObject(0).getInt("total"))
        assertEquals(83, bySubject.getJSONObject(0).getInt("accuracy"))

        // 已删除的旧题库回退为不限范围，返回 null 交还宿主结果
        val staleCfg = JSONObject().put("quizBanks", JSONArray(listOf("已删题库")))
        assertNull(RuntimeAnalytics.aggregateQuestions(rows, staleCfg, nowMs = 1_000L, forecastBounds = bounds))
    }

    @Test
    fun runtimeScopeMatcherSupportsDefaultBankAndGradeSubjects() {
        val cfg = JSONObject()
            .put("quizBanks", JSONArray(listOf("默认题库")))
            .put("gradeSubjects", JSONObject().put("二年级", JSONArray(listOf("数学"))))
        val spec = RuntimeScopeMatcher.fromConfig(cfg, setOf("默认题库", "五年级英语"))
        assertFalse(spec.isUnrestricted)
        assertTrue(spec.matches("", "数学", "二年级"))
        assertTrue(spec.matches("默认题库", "数学", "二年级"))
        assertFalse(spec.matches("", "语文", "二年级"))
        assertFalse(spec.matches("五年级英语", "数学", "二年级"))
    }

    @Test
    fun runtimeQuestionFilterEnforcesInScopeOnLegacyHost() {
        val entry = RuntimeEntryImpl()
        val questions = listOf(
            JSONObject().put("id", "q1").put("subject", "语文").put("level", "一年级").put("bank", "一年级语文").put("enabled", true),
            JSONObject().put("id", "q2").put("subject", "语文").put("level", "五年级").put("bank", "五年级语文").put("enabled", true),
            JSONObject().put("id", "q3").put("subject", "语文").put("level", "一年级").put("bank", "一年级语文").put("enabled", true)
        )
        val fakeBridge = object : HostBridge {
            override val env = HostEnv("tv", "0.7.8", 87, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = JSONObject().put("quizBanks", JSONArray(listOf("一年级语文"))).toString()
            override fun isTv(): Boolean = true
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
            override fun localApi(
                method: String,
                path: String,
                bodyJson: String,
                asParent: Boolean,
                bypassIntercept: Boolean
            ): String {
                if (method == "GET" && path == "/api/questions/meta") {
                    val body = JSONObject().put("banks", JSONArray(listOf("一年级语文", "五年级语文"))).toString()
                    return JSONObject().put("status", 200).put("body", body).toString()
                }
                if (method == "GET" && path.startsWith("/api/questions?")) {
                    val qs = path.substringAfter("?").split("&").associate {
                        val kv = it.split("=", limit = 2)
                        URLDecoder.decode(kv[0], "UTF-8") to URLDecoder.decode(kv.getOrElse(1) { "" }, "UTF-8")
                    }
                    val subj = qs["subject"].orEmpty()
                    val filtered = questions.filter { subj.isEmpty() || it.optString("subject") == subj }
                    // 模拟旧宿主忽略 inScope 参数（不返回 scopeFiltered）
                    val body = JSONObject()
                        .put("items", JSONArray(filtered))
                        .put("total", filtered.size)
                        .put("offset", 0)
                        .put("limit", 500)
                        .put("activeChild", "c1")
                        .toString()
                    return JSONObject().put("status", 200).put("body", body).toString()
                }
                return JSONObject().put("status", 404).put("body", "{}").toString()
            }
        }
        entry.onStart(fakeBridge)

        val resp = entry.lan.interceptApi(
            RuntimeApiRequest(
                "GET",
                "/api/questions",
                mapOf("subject" to "语文", "inScope" to "1", "limit" to "30", "offset" to "0"),
                "",
                isParent = true,
                isDevice = false,
                isLocal = true
            )
        )
        assertNotNull(resp)
        val body = JSONObject(resp!!.jsonBody)
        assertTrue(body.optBoolean("scopeFiltered", false))
        assertEquals(2, body.getInt("total"))
        val items = body.getJSONArray("items")
        assertEquals(2, items.length())
        assertEquals("q1", items.getJSONObject(0).getString("id"))
        assertEquals("q3", items.getJSONObject(1).getString("id"))

        // 旧宿主不支持 GET /api/questions?id=... 时由热更内核兜底精确定位单题供错题本原位编辑
        val byIdResp = entry.lan.interceptApi(
            RuntimeApiRequest(
                "GET",
                "/api/questions",
                mapOf("id" to "q2", "bank" to "五年级语文"),
                "",
                isParent = true,
                isDevice = false,
                isLocal = true
            )
        )
        assertNotNull(byIdResp)
        val byIdBody = JSONObject(byIdResp!!.jsonBody)
        assertTrue(byIdBody.optBoolean("byId", false))
        assertEquals(1, byIdBody.getInt("total"))
        assertEquals("q2", byIdBody.getJSONArray("items").getJSONObject(0).getString("id"))
    }
}
