package com.studyontv.tv

import com.studyontv.host.GateTickInput
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.runtime.RuntimeAppDailyLimits
import com.studyontv.runtime.RuntimeEntryImpl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class RuntimeAppDailyLimitsTest {

    private class FakeBridge(
        private val hostSupportsLimits: Boolean = true
    ) : HostBridge {
        override val env = HostEnv("mobile", "0.7.5", 84, localOnly = true, debug = false)
        var activeChild = "child-a"
        val kv = mutableMapOf<String, String>()
        var hostConfig = JSONObject().put("timezone", "Asia/Shanghai").put("version", 1)
        var restrictedApp: JSONObject? = null
        var learningState: JSONObject = JSONObject().put("reason", "")
        var installedApps: JSONArray = JSONArray()
        val launchedApps = mutableListOf<String>()
        var hideGatesCount = 0
        var refreshCount = 0

        override fun log(level: String, tag: String, message: String) {}
        override fun configJson(): String = hostConfig.toString()
        override fun isTv(): Boolean = false
        override fun showGate(reason: String): Boolean = false
        override fun hideGates() { hideGatesCount++ }
        override fun refreshGateNow() { refreshCount++ }
        override fun installedAppsJson(): String = installedApps.toString()
        override fun performControlAction(action: String, payloadJson: String): String {
            if (action == "launch_app") {
                val pkg = JSONObject(payloadJson).optString("packageName")
                if (pkg.isNotEmpty()) {
                    launchedApps.add(pkg)
                    return JSONObject().put("ok", true).toString()
                }
            }
            return JSONObject().put("ok", false).toString()
        }

        override fun kvGet(key: String, childScoped: Boolean): String {
            if (!isValidRuntimeKvKey(key)) return ""
            return kv[if (childScoped) "$activeChild:$key" else key].orEmpty()
        }

        override fun kvSet(key: String, value: String, childScoped: Boolean): Boolean {
            if (!isValidRuntimeKvKey(key)) return false
            kv[if (childScoped) "$activeChild:$key" else key] = value
            return true
        }

        override fun kvRemove(key: String, childScoped: Boolean): Boolean {
            if (!isValidRuntimeKvKey(key)) return false
            kv.remove(if (childScoped) "$activeChild:$key" else key)
            return true
        }

        override fun localApi(
            method: String,
            path: String,
            bodyJson: String,
            asParent: Boolean,
            bypassIntercept: Boolean
        ): String {
            assertTrue(bypassIntercept)
            if (method == "PUT" && path == "/api/config") {
                val input = JSONObject(bodyJson)
                hostConfig.put("version", hostConfig.optInt("version", 1) + 1)
                if (hostSupportsLimits && input.has("appDailyLimits")) {
                    hostConfig.put("appDailyLimits", input.getJSONObject("appDailyLimits"))
                }
                return JSONObject()
                    .put("status", 200)
                    .put("body", JSONObject().put("config", JSONObject(hostConfig.toString())).toString())
                    .toString()
            }
            if (method == "GET" && (path.startsWith("/api/state") || path.startsWith("/api/learning/state"))) {
                val resp = JSONObject()
                    .put("config", JSONObject(hostConfig.toString()))
                    .put("learning", JSONObject(learningState.toString()))
                restrictedApp?.let { resp.put("restrictedApp", JSONObject(it.toString())) }
                return JSONObject().put("status", 200).put("body", resp.toString()).toString()
            }
            return JSONObject().put("status", 404).put("body", "{}").toString()
        }
    }

    private var fakeElapsed = 1_000_000L
    // 2026-12-23 12:00:00 UTC = 2026-12-23 20:00:00 Asia/Shanghai
    private var fakeWall = 1_798_027_200_000L

    @Before
    fun setUp() {
        RuntimeAppDailyLimits.resetInMemoryState()
        RuntimeAppDailyLimits.elapsedMsProvider = { fakeElapsed }
        RuntimeAppDailyLimits.wallMsProvider = { fakeWall }
    }

    @After
    fun tearDown() {
        RuntimeAppDailyLimits.resetInMemoryState()
        RuntimeAppDailyLimits.elapsedMsProvider = {
            try { android.os.SystemClock.elapsedRealtime() } catch (_: Throwable) { System.currentTimeMillis() }
        }
        RuntimeAppDailyLimits.wallMsProvider = { System.currentTimeMillis() }
    }

    private fun tickInput(
        pkg: String?,
        awake: Boolean = true,
        ownForeground: Boolean = false,
        whitelisted: Boolean = false,
        appRestricted: Boolean = false,
        reason: String = "",
        hasGate: Boolean = false
    ) = GateTickInput(
        awake = awake,
        monitoring = true,
        ownForeground = ownForeground,
        isTv = false,
        pkg = pkg,
        ownPackage = "com.studyontv.mobile",
        whitelistedNow = whitelisted,
        isExempt = false,
        isExemptNonSettings = false,
        isLauncher = false,
        launcherPlaying = false,
        isTransient = false,
        trafficAssistPlaying = false,
        free = false,
        settingsBlocked = false,
        appRestricted = appRestricted,
        reason = reason,
        pendingFeedback = false,
        practiceMode = false,
        hasGate = hasGate
    )

    private fun checkBlocked(
        entry: RuntimeEntryImpl,
        pkg: String,
        unlimited: Boolean = false,
        inExemptWindow: Boolean = false,
        recentlyVerified: Boolean = false,
        watchWhitelist: Set<String> = emptySet(),
        mode: String = "none",
        restrictedApps: Set<String> = emptySet()
    ): Boolean = entry.accessControl.isAppBlocked(
        mode = mode,
        restrictedApps = restrictedApps,
        watchWhitelist = watchWhitelist,
        pkg = pkg,
        ownPackage = "com.studyontv.mobile",
        supervisionEnabled = true,
        unlimited = unlimited,
        inExemptWindow = inExemptWindow,
        recentlyVerified = recentlyVerified,
        isSystemExempt = false,
        hasLauncherActivity = true
    )

    @Test
    fun blocksAtDailyLimitAndRespectsGateScreenAndParentBypasses() {
        val bridge = FakeBridge(hostSupportsLimits = true)
        bridge.hostConfig.put("appDailyLimits", JSONObject().put("com.netease.party", 2))
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        // 首 tick 建立计时起点
        assertFalse(checkBlocked(entry, "com.netease.party"))
        entry.gate.evaluateTick(tickInput("com.netease.party"))

        // 活跃 110 秒（11 次 × 10s 上限）：仍未满 2 分钟
        repeat(11) {
            fakeElapsed += 10_000L
            assertFalse(checkBlocked(entry, "com.netease.party"))
            entry.gate.evaluateTick(tickInput("com.netease.party"))
        }

        // 答题页弹出期间（hasGate=true 或 reason=timeup）绝不计入应用时长
        fakeElapsed += 10_000L
        assertFalse(checkBlocked(entry, "com.netease.party"))
        entry.gate.evaluateTick(tickInput("com.netease.party", hasGate = true, reason = "timeup"))

        // 家长无限解锁期间既不拦截也不计时
        fakeElapsed += 10_000L
        assertFalse(checkBlocked(entry, "com.netease.party", unlimited = true))
        entry.gate.evaluateTick(tickInput("com.netease.party"))

        // 息屏后唤醒不把息屏时长计入
        entry.onEvent("screen_changed", """{"awake":false}""")
        fakeElapsed += 600_000L
        assertFalse(checkBlocked(entry, "com.netease.party"))
        entry.gate.evaluateTick(tickInput("com.netease.party")) // 重新锚定起点

        // 再用 10 秒：累计满 120 秒 -> 下一次判定立即拦截
        fakeElapsed += 10_000L
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        assertTrue(checkBlocked(entry, "com.netease.party"))
        // 其它未限时应用不受影响
        assertFalse(checkBlocked(entry, "com.example.other"))
        // 家长无限解锁 / 大人豁免 / 免计时白名单放行；刚验完密码（2 分钟宽限）绝不跳过每日限时
        assertFalse(checkBlocked(entry, "com.netease.party", unlimited = true))
        assertFalse(checkBlocked(entry, "com.netease.party", inExemptWindow = true))
        assertTrue(checkBlocked(entry, "com.netease.party", recentlyVerified = true))
        assertFalse(checkBlocked(entry, "com.netease.party", watchWhitelist = setOf("com.netease.party")))

        // 刚验完密码的 2 分钟内，每日限时同样须正常累加前台时长
        bridge.hostConfig.put("appDailyLimits", JSONObject().put("com.netease.party", 5))
        assertFalse(checkBlocked(entry, "com.netease.party", recentlyVerified = true))
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        fakeElapsed += 10_000L
        assertFalse(checkBlocked(entry, "com.netease.party", recentlyVerified = true))
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        assertEquals(130L, RuntimeAppDailyLimits.usageSecondsSnapshot(bridge).getLong("com.netease.party"))
    }

    @Test
    fun isolatesUsagePerChildResetsNextDayAndSurvivesClockRollback() {
        val bridge = FakeBridge(hostSupportsLimits = true)
        bridge.hostConfig.put("appDailyLimits", JSONObject().put("com.netease.party", 1))
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        // 孩子 A 跑满 60 秒
        assertFalse(checkBlocked(entry, "com.netease.party"))
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        repeat(6) {
            fakeElapsed += 10_000L
            entry.gate.evaluateTick(tickInput("com.netease.party"))
        }
        assertTrue(checkBlocked(entry, "com.netease.party"))

        // 切到孩子 B：各自独立账本，孩子 B 仍有完整 1 分钟
        bridge.activeChild = "child-b"
        assertFalse(checkBlocked(entry, "com.netease.party"))

        // 切回孩子 A：遭遇时钟回拨（退回昨天）不能清零今日已用记录
        bridge.activeChild = "child-a"
        fakeWall -= 24L * 3600_000L
        assertTrue(checkBlocked(entry, "com.netease.party"))

        // 恢复到次日：自动跨日清零，重新放行
        fakeWall += 48L * 3600_000L
        assertFalse(checkBlocked(entry, "com.netease.party"))
    }

    @Test
    fun legacyHostCompatPersistsLimitsAndEnrichesStateAndRestrictedApp() {
        val bridge = FakeBridge(hostSupportsLimits = false)
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        // 非法包名 / 越界分钟数被 400 拒绝
        val badPkg = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"appDailyLimits":{"bad pkg":10}}""", isParent = true, isDevice = false, isLocal = true)
        )
        assertEquals(400, badPkg?.statusCode)
        val badMin = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"appDailyLimits":{"com.netease.party":0}}""", isParent = true, isDevice = false, isLocal = true)
        )
        assertEquals(400, badMin?.statusCode)

        // 老宿主保存成功，回填 config.appDailyLimits 并刷新门卫
        val put = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"appDailyLimits":{"com.netease.party":1}}""", isParent = true, isDevice = false, isLocal = true)
        )!!
        assertEquals(200, put.statusCode)
        assertEquals(1, JSONObject(put.jsonBody).getJSONObject("config").getJSONObject("appDailyLimits").getInt("com.netease.party"))
        assertTrue(bridge.refreshCount >= 1)

        // 用满 1 分钟后，/api/learning/state 补全 daily_limit 详情，/api/state 带回 appUsageToday
        assertFalse(checkBlocked(entry, "com.netease.party"))
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        repeat(6) {
            fakeElapsed += 10_000L
            entry.gate.evaluateTick(tickInput("com.netease.party"))
        }
        assertTrue(checkBlocked(entry, "com.netease.party"))

        bridge.restrictedApp = JSONObject().put("package", "com.netease.party").put("name", "蛋仔派对")
        val learningState = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        val ra = JSONObject(learningState.jsonBody).getJSONObject("restrictedApp")
        assertEquals("daily_limit", ra.getString("reason"))
        assertEquals(1, ra.getInt("limitMinutes"))
        assertEquals(60, ra.getInt("usedSeconds"))

        val parentState = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/state", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
        )!!
        assertEquals(60, JSONObject(parentState.jsonBody).getJSONObject("appUsageToday").getInt("com.netease.party"))

        // 若全屏 GateActivity 占前台清空了宿主 restrictedApp，携带 restricted=1 查询仍须返回 daily_limit 详情
        bridge.restrictedApp = null
        val fullscreenState = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/state", mapOf("restricted" to "1"), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        val fsRa = JSONObject(fullscreenState.jsonBody).getJSONObject("restrictedApp")
        assertEquals("com.netease.party", fsRa.getString("package"))
        assertEquals("daily_limit", fsRa.getString("reason"))
        assertEquals(1, fsRa.getInt("limitMinutes"))

        // 家长提高限额后，restricted=1 自动不再返回受限信息，允许全屏拦截页退出
        val raisePut = entry.lan.interceptApi(
            RuntimeApiRequest("PUT", "/api/config", emptyMap(), """{"appDailyLimits":{"com.netease.party":5}}""", isParent = true, isDevice = false, isLocal = true)
        )!!
        assertEquals(200, raisePut.statusCode)
        val afterRaise = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/state", mapOf("restricted" to "1"), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        assertFalse(JSONObject(afterRaise.jsonBody).has("restrictedApp"))

        // 若该应用同时也在黑名单内，黑名单优先，不误标为 daily_limit
        bridge.restrictedApp = JSONObject().put("package", "com.netease.party").put("name", "蛋仔派对")
        bridge.hostConfig.put("appAccessMode", "blacklist").put("restrictedApps", JSONArray().put("com.netease.party"))
        val blacklistState = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        assertFalse(JSONObject(blacklistState.jsonBody).getJSONObject("restrictedApp").has("reason"))
    }

    @Test
    fun nativeNormalizeDailyLimitsValidatesBoundsAndSanitizesCorruptEntries() {
        val clean = AppAccessPolicy.normalizeDailyLimits(
            JSONObject().put(" com.netease.party ", 10).put("bad", 5).put("com.example.zero", 0),
            strict = false
        )
        assertEquals(1, clean.length())
        assertEquals(10, clean.getInt("com.netease.party"))

        try {
            AppAccessPolicy.normalizeDailyLimits(JSONObject().put("com.netease.party", 481), strict = true)
            fail("Expected out-of-range minutes to throw")
        } catch (_: IllegalArgumentException) { }
    }

    @Test
    fun parentTemporaryUnlockBypassesAllowlistBlacklistDailyLimitAndClearsRestrictedState() {
        val bridge = FakeBridge(hostSupportsLimits = true)
        bridge.hostConfig
            .put("appAccessMode", "allowlist")
            .put("restrictedApps", JSONArray().put("com.allowed.video"))
            .put("appDailyLimits", JSONObject().put("com.netease.party", 1))
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        // 1. 白名单模式下未授权应用直接拦截；家长验证解锁（override.mode = unlock）后须全程放行，不受 2 分钟验密宽限结束影响
        assertTrue(checkBlocked(entry, "com.vendor.appmanager", mode = "allowlist", restrictedApps = setOf("com.allowed.video")))
        bridge.learningState = JSONObject()
            .put("reason", "")
            .put("free", true)
            .put("override", JSONObject().put("mode", "unlock").put("remainingSeconds", 1800))
        entry.handleBridge("notifyParentUnlock", "")
        assertFalse(checkBlocked(entry, "com.vendor.appmanager", mode = "allowlist", restrictedApps = setOf("com.allowed.video")))
        assertFalse(checkBlocked(entry, "com.netease.party", mode = "blacklist", restrictedApps = setOf("com.netease.party")))

        // 2. 临时解锁期间即使宿主刚来不及刷新 restrictedApp，/api/state?restricted=1 也不得再回传受限弹窗状态
        bridge.restrictedApp = JSONObject().put("package", "com.vendor.appmanager").put("name", "应用管家")
        val unlockedState = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/state", mapOf("restricted" to "1"), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        assertFalse(JSONObject(unlockedState.jsonBody).has("restrictedApp"))

        // 3. 临时解锁期间不扣单应用每日限时额度；取消解锁（POST /api/remote）后立即恢复拦截
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        fakeElapsed += 10_000L
        assertFalse(checkBlocked(entry, "com.netease.party"))
        entry.gate.evaluateTick(tickInput("com.netease.party"))
        assertEquals(0L, RuntimeAppDailyLimits.usageSecondsSnapshot(bridge).getLong("com.netease.party"))

        bridge.learningState = JSONObject().put("reason", "").put("free", false)
        entry.lan.interceptApi(
            RuntimeApiRequest("POST", "/api/remote", emptyMap(), """{"action":"cancel"}""", isParent = true, isDevice = false, isLocal = true)
        )
        assertTrue(checkBlocked(entry, "com.vendor.appmanager", mode = "allowlist", restrictedApps = setOf("com.allowed.video")))
    }

    @Test
    fun lockScreenExemptAppsExposeOnlyLaunchableWhitelistedAppsAndEnforceSecurityBoundaries() {
        val bridge = FakeBridge(hostSupportsLimits = true)
        bridge.hostConfig.put(
            "watchWhitelist",
            JSONArray().put("com.study.class").put("com.android.settings").put("com.missing.app")
        )
        bridge.installedApps = JSONArray()
            .put(JSONObject().put("packageName", "com.study.class").put("label", "网课课堂"))
            .put(JSONObject().put("packageName", "com.android.settings").put("label", "系统设置"))
            .put(JSONObject().put("packageName", "com.game.blocked").put("label", "游戏"))
        bridge.learningState = JSONObject().put("reason", "timeup").put("free", false)
        val entry = RuntimeEntryImpl()
        entry.onStart(bridge)

        // 1. 状态接口只暴露白名单中已安装、可启动且非系统设置的应用
        val st = entry.lan.interceptApi(
            RuntimeApiRequest("GET", "/api/learning/state", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
        )!!
        val exemptApps = JSONObject(st.jsonBody).getJSONArray("exemptApps")
        assertEquals(1, exemptApps.length())
        assertEquals("com.study.class", exemptApps.getJSONObject(0).getString("packageName"))
        assertEquals("网课课堂", exemptApps.getJSONObject(0).getString("label"))

        // 2. 禁止启动非白名单应用与系统设置
        assertFalse(JSONObject(entry.handleBridge("launchExemptApp", """{"packageName":"com.game.blocked"}""")!!).getBoolean("ok"))
        assertFalse(JSONObject(entry.handleBridge("launchExemptApp", """{"packageName":"com.android.settings"}""")!!).getBoolean("ok"))

        // 3. 强制护眼休息（rest）与家长手动暂停（locked）期间禁止借锁屏页启动任何外部应用
        bridge.learningState = JSONObject().put("reason", "rest").put("free", false)
        assertFalse(JSONObject(entry.handleBridge("launchExemptApp", """{"packageName":"com.study.class"}""")!!).getBoolean("ok"))
        bridge.learningState = JSONObject().put("reason", "locked").put("free", false)
        assertFalse(JSONObject(entry.handleBridge("launchExemptApp", """{"packageName":"com.study.class"}""")!!).getBoolean("ok"))
        assertTrue(bridge.launchedApps.isEmpty())

        // 4. 普通到时/限额锁屏下允许拉起白名单应用，并给予短过渡期；过渡期内切去非白名单应用立刻收回放行
        bridge.learningState = JSONObject().put("reason", "timeup").put("free", false)
        val launchRes = JSONObject(entry.handleBridge("launchExemptApp", """{"packageName":"com.study.class"}""")!!)
        assertTrue(launchRes.getBoolean("ok"))
        assertEquals(listOf("com.study.class"), bridge.launchedApps)
        assertTrue(bridge.hideGatesCount >= 1)

        val transitioning = entry.gate.evaluateTick(tickInput("com.android.launcher", reason = "timeup").copy(isLauncher = true))
        assertTrue(transitioning.shouldHideGate)
        assertFalse(transitioning.gateExpectedNow)

        val hijacked = entry.gate.evaluateTick(tickInput("com.game.blocked", reason = "timeup"))
        assertTrue(hijacked.gateExpectedNow)
        assertFalse(hijacked.shouldHideGate)
    }
}
