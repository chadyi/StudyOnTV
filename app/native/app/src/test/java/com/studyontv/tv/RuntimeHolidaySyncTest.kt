package com.studyontv.tv

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.HostWebSocket
import com.studyontv.host.HostWebSocketListener
import com.studyontv.runtime.RuntimeHolidaySync
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 法定节假日自动同步器不变量测试：
 * 1. EU 仅本地隐私版绝不触发同步；
 * 2. 缓存为空或停留在旧年份（如 2026）时自动拉取当年节假日并刷新门禁；
 * 3. 缓存已是当年有效数据时直接跳过，避免重复网络请求。
 */
class RuntimeHolidaySyncTest {

    @After
    fun tearDown() {
        RuntimeHolidaySync.resetForTest()
    }

    @Test
    fun needsSyncDetectsEmptyStaleAndFreshHolidayCaches() {
        assertTrue(RuntimeHolidaySync.needsSync("{}", 2027))
        assertTrue(RuntimeHolidaySync.needsSync("""{"year":2026,"count":28}""", 2027))
        assertTrue(RuntimeHolidaySync.needsSync("""{"year":2027,"count":0}""", 2027))
        assertFalse(RuntimeHolidaySync.needsSync("""{"year":2027,"count":29}""", 2027))
    }

    @Test
    fun skipsLocalOnlyBuildCompletely() {
        var apiCalls = 0
        val bridge = fakeBridge(localOnly = true, onLocalApi = { _, _ -> apiCalls++; """{"status":200,"body":"{}"}""" })
        assertTrue(RuntimeHolidaySync.runSyncOnce(bridge, targetYearHint = 2027))
        assertEquals(0, apiCalls)
    }

    @Test
    fun syncsStaleYearAndRefreshesGateImmediately() {
        val calls = ArrayList<String>()
        var refreshed = 0
        val bridge = fakeBridge(
            localOnly = false,
            onRefresh = { refreshed++ },
            onLocalApi = { method, path ->
                calls.add("$method $path")
                when {
                    method == "GET" && path == "/api/holidays" ->
                        """{"status":200,"body":"{\"year\":2026,\"count\":28}"}"""
                    method == "POST" && path.startsWith("/api/holidays/sync") ->
                        """{"status":200,"body":"{\"year\":2027,\"count\":29,\"source\":\"jiejiari\"}"}"""
                    else -> """{"status":404,"body":"{}"}"""
                }
            }
        )

        assertTrue(RuntimeHolidaySync.runSyncOnce(bridge, targetYearHint = 2027))
        assertEquals(listOf("GET /api/holidays", "POST /api/holidays/sync?year=2027"), calls)
        assertEquals(1, refreshed)
    }

    @Test
    fun skipsPostWhenCurrentYearAlreadyCached() {
        val calls = ArrayList<String>()
        var refreshed = 0
        val bridge = fakeBridge(
            localOnly = false,
            onRefresh = { refreshed++ },
            onLocalApi = { method, path ->
                calls.add("$method $path")
                """{"status":200,"body":"{\"year\":2027,\"count\":29}"}"""
            }
        )

        assertTrue(RuntimeHolidaySync.runSyncOnce(bridge, targetYearHint = 2027))
        assertEquals(listOf("GET /api/holidays"), calls)
        assertEquals(0, refreshed)
    }

    @Test
    fun returnsFalseOnSyncErrorSoCallerCanRetry() {
        var refreshed = 0
        val bridge = fakeBridge(
            localOnly = false,
            onRefresh = { refreshed++ },
            onLocalApi = { method, _ ->
                if (method == "GET") """{"status":200,"body":"{\"year\":0,\"count\":0}"}"""
                else """{"status":200,"body":"{\"error\":\"holiday_failed\",\"message\":\"timeout\"}"}"""
            }
        )

        assertFalse(RuntimeHolidaySync.runSyncOnce(bridge, targetYearHint = 2027))
        assertEquals(0, refreshed)
    }

    private fun fakeBridge(
        localOnly: Boolean,
        onRefresh: () -> Unit = {},
        onLocalApi: (String, String) -> String
    ): HostBridge = object : HostBridge {
        override val env = HostEnv("tv", "0.7.9", 88, localOnly = localOnly, debug = true)
        override fun log(level: String, tag: String, message: String) {}
        override fun configJson(): String = "{}"
        override fun isTv(): Boolean = true
        override fun showGate(reason: String): Boolean = false
        override fun hideGates() {}
        override fun refreshGateNow() { onRefresh() }
        override fun kvGet(key: String, childScoped: Boolean): String = ""
        override fun kvSet(key: String, value: String, childScoped: Boolean): Boolean = true
        override fun localApi(
            method: String,
            path: String,
            bodyJson: String,
            asParent: Boolean,
            bypassIntercept: Boolean
        ): String = onLocalApi(method, path)
        override fun openWebSocket(url: String, headersJson: String, listener: HostWebSocketListener): HostWebSocket? = null
    }
}
