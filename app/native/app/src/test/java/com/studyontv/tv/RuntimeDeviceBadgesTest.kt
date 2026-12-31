package com.studyontv.tv

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.HostWebSocket
import com.studyontv.host.HostWebSocketListener
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.runtime.RuntimeDeviceBadges
import com.studyontv.runtime.RuntimeDeviceBadges.AnswerEvent
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设备端学习徽章聚合与交流群徽章持久化不变量测试：
 * 累计题量、近 7 天窗口边界、权限隔离与已加入状态不可回退。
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

    @Test
    fun communityBadgePersistsMonotonicallyAndRequiresParentAuth() {
        val kv = HashMap<String, String>()
        val bridge = object : HostBridge {
            override val env = HostEnv("tv", "0.7.9", 88, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = "{}"
            override fun isTv(): Boolean = true
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
            override fun kvGet(key: String, childScoped: Boolean): String = kv[key].orEmpty()
            override fun kvSet(key: String, value: String, childScoped: Boolean): Boolean {
                kv[key] = value
                return true
            }
            override fun openWebSocket(url: String, headersJson: String, listener: HostWebSocketListener): HostWebSocket? = null
        }

        val forbidden = RuntimeDeviceBadges.handleCommunityBadgeApi(
            RuntimeApiRequest("GET", RuntimeDeviceBadges.COMMUNITY_ROUTE, emptyMap(), "", isParent = false, isDevice = true, isLocal = true),
            bridge
        )
        assertEquals(403, forbidden?.statusCode)

        val initial = RuntimeDeviceBadges.handleCommunityBadgeApi(
            RuntimeApiRequest("GET", RuntimeDeviceBadges.COMMUNITY_ROUTE, emptyMap(), "", isParent = true, isDevice = false, isLocal = true),
            bridge
        )!!
        assertEquals(200, initial.statusCode)
        val initJson = JSONObject(initial.jsonBody)
        assertFalse(initJson.getBoolean("joined"))
        assertFalse(initJson.getBoolean("dismissed"))

        val dismissedResp = RuntimeDeviceBadges.handleCommunityBadgeApi(
            RuntimeApiRequest("PUT", RuntimeDeviceBadges.COMMUNITY_ROUTE, emptyMap(), """{"dismissed":true}""", isParent = true, isDevice = false, isLocal = true),
            bridge,
            nowMs = 1_700_000_001_000L
        )!!
        assertEquals(200, dismissedResp.statusCode)
        val dismissedJson = JSONObject(dismissedResp.jsonBody)
        assertFalse(dismissedJson.getBoolean("joined"))
        assertTrue(dismissedJson.getBoolean("dismissed"))
        assertEquals(1_700_000_001_000L, dismissedJson.getLong("dismissedAt"))

        val joinedResp = RuntimeDeviceBadges.handleCommunityBadgeApi(
            RuntimeApiRequest("PUT", RuntimeDeviceBadges.COMMUNITY_ROUTE, emptyMap(), """{"joined":true}""", isParent = true, isDevice = false, isLocal = true),
            bridge,
            nowMs = 1_700_000_002_000L
        )!!
        assertEquals(200, joinedResp.statusCode)
        val joinedJson = JSONObject(joinedResp.jsonBody)
        assertTrue(joinedJson.getBoolean("joined"))
        assertTrue(joinedJson.getBoolean("dismissed"))
        assertEquals(1_700_000_002_000L, joinedJson.getLong("joinedAt"))

        // 后续误传 false 不可清空已点亮状态
        val afterFalse = RuntimeDeviceBadges.handleCommunityBadgeApi(
            RuntimeApiRequest("PUT", RuntimeDeviceBadges.COMMUNITY_ROUTE, emptyMap(), """{"joined":false,"dismissed":false}""", isParent = true, isDevice = false, isLocal = true),
            bridge,
            nowMs = 1_700_000_003_000L
        )!!
        val afterJson = JSONObject(afterFalse.jsonBody)
        assertTrue(afterJson.getBoolean("joined"))
        assertTrue(afterJson.getBoolean("dismissed"))
        assertEquals(1_700_000_002_000L, afterJson.getLong("joinedAt"))
    }
}
