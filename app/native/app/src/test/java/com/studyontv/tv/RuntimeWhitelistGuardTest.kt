package com.studyontv.tv

import com.studyontv.host.A11yAction
import com.studyontv.host.A11yWindowEvent
import com.studyontv.host.CountdownInput
import com.studyontv.host.GateTickInput
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.runtime.RuntimeEntryImpl
import com.studyontv.runtime.RuntimeWhitelistVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeWhitelistGuardTest {

    private val selfPkg = "com.studyontv.tv"
    private val wlPkg = "com.course.whitelist"
    private val videoPkg = "com.ktcp.tvvideo"
    private val launcherPkg = "com.mitv.tvhome"

    private fun testBridge(whitelist: List<String>, isTv: Boolean = true): HostBridge {
        val wlJson = whitelist.joinToString(",") { "\"$it\"" }
        return object : HostBridge {
            override val env = HostEnv(if (isTv) "tv" else "mobile", "0.7.7", 86, localOnly = true, debug = false)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = """{"watchWhitelist":[$wlJson]}"""
            override fun isTv(): Boolean = isTv
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
        }
    }

    private fun tickInput(
        pkg: String?,
        whitelistedNow: Boolean,
        reason: String = "",
        free: Boolean = false,
        isTv: Boolean = true
    ) = GateTickInput(
        awake = true,
        monitoring = true,
        ownForeground = false,
        isTv = isTv,
        pkg = pkg,
        ownPackage = selfPkg,
        whitelistedNow = whitelistedNow,
        isExempt = whitelistedNow,
        isExemptNonSettings = whitelistedNow,
        isLauncher = false,
        launcherPlaying = false,
        isTransient = false,
        trafficAssistPlaying = false,
        free = free,
        settingsBlocked = false,
        appRestricted = false,
        reason = reason,
        pendingFeedback = false,
        practiceMode = false,
        hasGate = false
    )

    @Test
    fun usageTrackerCatchesBackgroundedWhitelistAfterGraceWithoutBreakingIntraAppSwitch() {
        val tracker = RuntimeWhitelistVerifier.UsageEventTracker()
        val whitelist = setOf(wlPkg)
        val ignored: (String, String?) -> Boolean = { p, _ -> p == selfPkg || p == "com.android.systemui" }
        val excluded: (String) -> Boolean = { p -> p == selfPkg || p == "com.android.systemui" }
        val isLauncher: (String) -> Boolean = { p -> p == launcherPkg }

        // 1. 打开白名单应用 ActivityA -> 正常免计时
        tracker.onEvent(wlPkg, "$wlPkg.ActivityA", RuntimeWhitelistVerifier.UsageEventKind.RESUMED, 10_000L, 1_000L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            tracker.evaluate(wlPkg, true, whitelist, 1_500L, excluded, isLauncher, audioPlaying = true)
        )

        // 2. 同应用内 ActivityA -> ActivityB 切换，伴随延迟到达的 STOPPED(ActivityA) -> 绝不误判退后台
        tracker.onEvent(wlPkg, "$wlPkg.ActivityA", RuntimeWhitelistVerifier.UsageEventKind.PAUSED, 12_000L, 3_000L, ignored)
        // 防抖窗口内（< 2.5s）不抢先拦截
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            tracker.evaluate(wlPkg, true, whitelist, 4_000L, excluded, isLauncher, audioPlaying = true)
        )
        tracker.onEvent(wlPkg, "$wlPkg.ActivityB", RuntimeWhitelistVerifier.UsageEventKind.RESUMED, 12_080L, 3_080L, ignored)
        tracker.onEvent(wlPkg, "$wlPkg.ActivityA", RuntimeWhitelistVerifier.UsageEventKind.STOPPED, 12_600L, 3_600L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            tracker.evaluate(wlPkg, true, whitelist, 10_000L, excluded, isLauncher, audioPlaying = true)
        )

        // 3. 白名单应用真正转入后台（ActivityB PAUSED），超过 2.5s 防抖后确认失效
        tracker.onEvent(wlPkg, "$wlPkg.ActivityB", RuntimeWhitelistVerifier.UsageEventKind.PAUSED, 20_000L, 11_000L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            tracker.evaluate(wlPkg, true, whitelist, 13_499L, excluded, isLauncher, audioPlaying = false)
        )
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.USAGE_PAUSED_CONFIRMED,
            tracker.evaluate(wlPkg, true, whitelist, 13_500L, excluded, isLauncher, audioPlaying = false)
        )

        // 4. 切回桌面空闲不误计观看；桌面开始播视频立即判为失效
        tracker.onEvent(launcherPkg, "$launcherPkg.Home", RuntimeWhitelistVerifier.UsageEventKind.RESUMED, 25_000L, 16_000L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            tracker.evaluate(wlPkg, true, whitelist, 16_500L, excluded, isLauncher, audioPlaying = false)
        )
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.USAGE_LAUNCHER_PLAYING,
            tracker.evaluate(wlPkg, true, whitelist, 16_500L, excluded, isLauncher, audioPlaying = true)
        )

        // 5. 打开其他视频应用 -> 立刻判为其他应用在前台
        tracker.onEvent(videoPkg, "$videoPkg.Player", RuntimeWhitelistVerifier.UsageEventKind.RESUMED, 28_000L, 19_000L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.USAGE_OTHER_APP_ACTIVE,
            tracker.evaluate(wlPkg, true, whitelist, 19_100L, excluded, isLauncher, audioPlaying = false)
        )

        // 6. 2 秒重叠窗口重放旧时间戳事件不会回退状态
        tracker.onEvent(wlPkg, "$wlPkg.ActivityB", RuntimeWhitelistVerifier.UsageEventKind.RESUMED, 27_500L, 18_500L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.USAGE_OTHER_APP_ACTIVE,
            tracker.evaluate(wlPkg, true, whitelist, 19_500L, excluded, isLauncher, audioPlaying = false)
        )

        // 7. 再次切回白名单应用 -> 恢复免计时
        tracker.onEvent(wlPkg, "$wlPkg.ActivityB", RuntimeWhitelistVerifier.UsageEventKind.RESUMED, 30_000L, 21_000L, ignored)
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            tracker.evaluate(wlPkg, true, whitelist, 21_500L, excluded, isLauncher, audioPlaying = true)
        )
    }

    @Test
    fun visibleWindowVerifierCatchesAbsentWhitelistOverlayHijackAndCoexistingVideo() {
        val whitelist = setOf(wlPkg)
        val excluded: (String) -> Boolean = { p -> p == selfPkg || p == "com.android.systemui" }
        val isLauncher: (String) -> Boolean = { p -> p == launcherPkg }

        // 1. 实时焦点已是视频应用 -> 立刻判定白名单缓存失效
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.ACTIVE_WINDOW_OTHER_APP,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg,
                isTv = true,
                whitelist = whitelist,
                activeWindowPkg = videoPkg,
                activeWindowType = RuntimeWhitelistVerifier.WINDOW_TYPE_APPLICATION,
                windows = emptyList(),
                isExcluded = excluded,
                isLauncher = isLauncher,
                audioPlaying = false
            )
        )

        // 2. 实时焦点在桌面且无音视频播放 -> 不误计；桌面播视频 -> 失效
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg, isTv = true, whitelist = whitelist,
                activeWindowPkg = launcherPkg, activeWindowType = 1,
                windows = listOf(RuntimeWhitelistVerifier.VisibleWindow(launcherPkg, 1, 1, false, 0, 0, 1920, 1080)),
                isExcluded = excluded, isLauncher = isLauncher, audioPlaying = false
            )
        )
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.ACTIVE_LAUNCHER_PLAYING,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg, isTv = true, whitelist = whitelist,
                activeWindowPkg = launcherPkg, activeWindowType = 1,
                windows = listOf(RuntimeWhitelistVerifier.VisibleWindow(launcherPkg, 1, 1, false, 0, 0, 1920, 1080)),
                isExcluded = excluded, isLauncher = isLauncher, audioPlaying = true
            )
        )

        // 3. 焦点为 null 但屏幕可见应用窗口里没有白名单、只有视频应用 -> 失效
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.WHITELIST_ABSENT_FROM_WINDOWS,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg, isTv = true, whitelist = whitelist,
                activeWindowPkg = null, activeWindowType = null,
                windows = listOf(RuntimeWhitelistVerifier.VisibleWindow(videoPkg, 1, 3, false, 0, 0, 1920, 1080)),
                isExcluded = excluded, isLauncher = isLauncher, audioPlaying = false
            )
        )

        // 4. 画中画 / 分屏视频与白名单同屏 -> 判定失效；被白名单全屏严密压在底层的旧窗口 -> 不误判
        val pipWindows = listOf(
            RuntimeWhitelistVerifier.VisibleWindow(wlPkg, 1, 2, false, 0, 0, 1920, 1080),
            RuntimeWhitelistVerifier.VisibleWindow(videoPkg, 1, 5, true, 1200, 600, 1900, 1000)
        )
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.COEXISTING_UNEXEMPT_WINDOW,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg, isTv = true, whitelist = whitelist,
                activeWindowPkg = wlPkg, activeWindowType = 1,
                windows = pipWindows, isExcluded = excluded, isLauncher = isLauncher, audioPlaying = false
            )
        )
        val splitWindows = listOf(
            RuntimeWhitelistVerifier.VisibleWindow(wlPkg, 1, 5, false, 0, 0, 960, 1080),
            RuntimeWhitelistVerifier.VisibleWindow(videoPkg, 1, 3, false, 960, 0, 1920, 1080)
        )
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.COEXISTING_UNEXEMPT_WINDOW,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg, isTv = true, whitelist = whitelist,
                activeWindowPkg = wlPkg, activeWindowType = 1,
                windows = splitWindows, isExcluded = excluded, isLauncher = isLauncher, audioPlaying = false
            )
        )
        val occludedWindows = listOf(
            RuntimeWhitelistVerifier.VisibleWindow(wlPkg, 1, 5, false, 0, 0, 1920, 1080),
            RuntimeWhitelistVerifier.VisibleWindow(videoPkg, 1, 2, false, 0, 0, 1920, 1080)
        )
        assertEquals(
            RuntimeWhitelistVerifier.StaleReason.NONE,
            RuntimeWhitelistVerifier.evaluateVisibleWindows(
                whitelistedPkg = wlPkg, isTv = true, whitelist = whitelist,
                activeWindowPkg = wlPkg, activeWindowType = 1,
                windows = occludedWindows, isExcluded = excluded, isLauncher = isLauncher, audioPlaying = false
            )
        )

        // 5. 后台白名单无应用级窗口却触发事件 -> 识别为后台浮窗劫持
        assertTrue(
            RuntimeWhitelistVerifier.isNonApplicationOverlayEvent(
                pkg = wlPkg,
                className = "com.course.FloatBar",
                activeWindowPkg = videoPkg,
                activeWindowType = 1,
                windows = listOf(RuntimeWhitelistVerifier.VisibleWindow(videoPkg, 1, 3, false, 0, 0, 1920, 1080)),
                isExcluded = excluded
            )
        )
        // 真正切到白名单应用（拥有应用级窗口） -> 不拦截
        assertFalse(
            RuntimeWhitelistVerifier.isNonApplicationOverlayEvent(
                pkg = wlPkg,
                className = "$wlPkg.MainActivity",
                activeWindowPkg = wlPkg,
                activeWindowType = 1,
                windows = listOf(RuntimeWhitelistVerifier.VisibleWindow(wlPkg, 1, 4, false, 0, 0, 1920, 1080)),
                isExcluded = excluded
            )
        )
    }

    @Test
    fun legacyHostApi5ResurrectedPausedWhitelistIsOverriddenByRuntimeGatePolicy() {
        var fakeElapsed = 10_000L
        val prevClock = RuntimeWhitelistVerifier.elapsedMsProvider
        RuntimeWhitelistVerifier.elapsedMsProvider = { fakeElapsed }
        try {
            val entry = RuntimeEntryImpl()
            entry.onStart(testBridge(listOf(wlPkg)))

            // 白名单正常前台使用 -> 免计时、不弹锁
            assertTrue(entry.accessControl.shouldKeepStickyUsage(true, paused = false, playbackActive = true, whitelisted = true, isSettingsPkg = false))
            val normalTick = entry.gate.evaluateTick(tickInput(wlPkg, whitelistedNow = true, reason = ""))
            assertFalse(normalTick.active)
            assertFalse(normalTick.wasUsing)

            // 白名单退到后台：shouldKeepStickyUsage 返回 false，但模拟旧底座 pickRecentUsage 把它复活回 tick
            assertFalse(entry.accessControl.shouldKeepStickyUsage(true, paused = true, playbackActive = true, whitelisted = true, isSettingsPkg = false))
            val inGrace = entry.gate.evaluateTick(tickInput(wlPkg, whitelistedNow = true, reason = ""))
            assertFalse(inGrace.active)

            // 满 2.5 秒后仍处于 paused：evaluateTick 强制推翻复活白名单，恢复计时与角标
            fakeElapsed += 2_500L
            assertFalse(entry.accessControl.shouldKeepStickyUsage(true, paused = true, playbackActive = true, whitelisted = true, isSettingsPkg = false))
            val countingTick = entry.gate.evaluateTick(tickInput(wlPkg, whitelistedNow = true, reason = ""))
            assertTrue(countingTick.active)
            assertTrue(countingTick.wasUsing)
            assertTrue(countingTick.protecting)
            assertTrue(
                entry.gate.shouldShowCountdown(
                    CountdownInput(
                        showCountdown = true, canOverlay = true, awake = true, monitoring = true,
                        ownForeground = false, settingsBlocked = false, pkgExempt = true,
                        active = true, recentlyActive = true, free = false, dailyGoalDone = false,
                        reasonEmpty = true, hasOverride = false, secondsLeft = 300L, hasGate = false
                    )
                )
            )

            // 时间耗尽（reason=timeup）时同样推翻复活白名单并要求弹锁屏
            val lockTick = entry.gate.evaluateTick(tickInput(wlPkg, whitelistedNow = true, reason = "timeup"))
            assertTrue(lockTick.protecting)
            assertTrue(lockTick.gateExpectedNow)
            assertFalse(lockTick.shouldHideGate)

            // 重新切回白名单应用（paused=false）后立即恢复免计时
            fakeElapsed += 1_000L
            assertTrue(entry.accessControl.shouldKeepStickyUsage(true, paused = false, playbackActive = true, whitelisted = true, isSettingsPkg = false))
            val resumedTick = entry.gate.evaluateTick(tickInput(wlPkg, whitelistedNow = true, reason = "timeup"))
            assertFalse(resumedTick.active)
            assertFalse(resumedTick.gateExpectedNow)
            assertTrue(resumedTick.shouldHideGate)
        } finally {
            RuntimeWhitelistVerifier.elapsedMsProvider = prevClock
        }
    }

    @Test
    fun accessibilityPolicyBlocksBackgroundWhitelistBareViewHijackWithoutBlockingForegroundApp() {
        val entry = RuntimeEntryImpl()
        entry.onStart(testBridge(listOf(wlPkg)))

        fun winEvent(pkg: String, cls: String, now: Long) = A11yWindowEvent(
            isWindowsChanged = false, isWindowStateChanged = true,
            pkg = pkg, className = cls, texts = emptyList(),
            isTv = true, isInputMethod = false, hasLearningActivity = false,
            hasResumedActivity = false, hasGate = false,
            selfPackage = selfPkg, selfLabels = setOf("题了个题"),
            nowElapsedMs = now, lastWindowsCheckAt = 0L
        )

        // 当前在前台看视频应用
        assertEquals(A11yAction.UPDATE_FOREGROUND, entry.accessibility.decideWindowEvent(winEvent(videoPkg, "$videoPkg.PlayerActivity", 1_000L)))
        // 后台白名单应用刷新裸 FrameLayout 悬浮视图 -> 拦截，不能劫持前台
        assertEquals(A11yAction.IGNORE, entry.accessibility.decideWindowEvent(winEvent(wlPkg, "android.widget.FrameLayout", 2_000L)))
        // 真正打开白名单应用 Activity -> 放行
        assertEquals(A11yAction.UPDATE_FOREGROUND, entry.accessibility.decideWindowEvent(winEvent(wlPkg, "$wlPkg.MainActivity", 3_000L)))
        // 白名单应用已在前台时，内部播放器控件条 FrameLayout 不误拦
        assertEquals(A11yAction.UPDATE_FOREGROUND, entry.accessibility.decideWindowEvent(winEvent(wlPkg, "android.widget.FrameLayout", 4_000L)))
    }

    @Test
    fun hostAnchorCoexistenceDetectsSplitAndPipOverWhitelistWithoutFalsePositiveOnOccludedWindow() {
        val excluded = setOf("com.mitv.tvhome", "com.android.systemui")
        val split = listOf(
            WatchAccessibilityService.WindowSnapshot(wlPkg, 1, layer = 5, inPictureInPicture = false, width = 960, height = 1080, left = 0, top = 0, right = 960, bottom = 1080),
            WatchAccessibilityService.WindowSnapshot(videoPkg, 1, layer = 3, inPictureInPicture = false, width = 960, height = 1080, left = 960, top = 0, right = 1920, bottom = 1080)
        )
        assertEquals(videoPkg, WatchAccessibilityService.findExposedExternalPackageOverAnchor(split, wlPkg, selfPkg) { it in excluded })

        val occluded = listOf(
            WatchAccessibilityService.WindowSnapshot(wlPkg, 1, layer = 5, inPictureInPicture = false, width = 1920, height = 1080, left = 0, top = 0, right = 1920, bottom = 1080),
            WatchAccessibilityService.WindowSnapshot(videoPkg, 1, layer = 2, inPictureInPicture = false, width = 1920, height = 1080, left = 0, top = 0, right = 1920, bottom = 1080)
        )
        assertNull(WatchAccessibilityService.findExposedExternalPackageOverAnchor(occluded, wlPkg, selfPkg) { it in excluded })
    }
}
