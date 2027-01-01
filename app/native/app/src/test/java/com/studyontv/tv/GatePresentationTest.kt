package com.studyontv.tv

import com.studyontv.host.FullscreenAction
import com.studyontv.host.GateTickInput
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.runtime.RuntimeEntryImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GatePresentationTest {

    @Test
    fun fullscreenDecisionWaitsDuringCooldownWithoutOverlayBreakthrough() {
        val t0 = 10_000L
        // 首次触发（lastFullscreenAt == 0）直接拉起全屏学习页
        assertEquals(
            GatePresentation.FullscreenDecision.LAUNCH_FULLSCREEN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0,
                lastGateAt = 0L,
                lastFullscreenAt = 0L
            )
        )
        // T0 + 2s：已超过 VISIBLE_RETRY_MS(1.8s) 但仍在 FULLSCREEN_COOLDOWN_MS(5s) 冷却期内，严禁穿透到悬浮窗
        assertEquals(
            GatePresentation.FullscreenDecision.WAIT_COOLDOWN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + 2_000L,
                lastGateAt = t0,
                lastFullscreenAt = t0
            )
        )
        // 恰好 5s 边界仍在冷却期内
        assertEquals(
            GatePresentation.FullscreenDecision.WAIT_COOLDOWN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + GatePresentation.FULLSCREEN_COOLDOWN_MS,
                lastGateAt = t0,
                lastFullscreenAt = t0
            )
        )
        // 超过 5s 后允许再次拉起全屏学习页
        assertEquals(
            GatePresentation.FullscreenDecision.LAUNCH_FULLSCREEN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + GatePresentation.FULLSCREEN_COOLDOWN_MS + 1L,
                lastGateAt = t0,
                lastFullscreenAt = t0
            )
        )
    }

    @Test
    fun fullscreenDecisionRelaunchesPromptlyAfterConfirmedEscapeAndUsesShorterMobileRetry() {
        val t0 = 20_000L
        // 全屏学习页确认上屏后若被手势划走：400ms 防抖下限内等待，满 400ms 立刻拉回，不再白等 5 秒冷却
        assertEquals(
            GatePresentation.FullscreenDecision.WAIT_COOLDOWN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + 399L,
                lastGateAt = 0L,
                lastFullscreenAt = t0,
                fullscreenConfirmed = true,
                cooldownMs = 5_000L
            )
        )
        assertEquals(
            GatePresentation.FullscreenDecision.LAUNCH_FULLSCREEN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + 400L,
                lastGateAt = t0,
                lastFullscreenAt = t0,
                fullscreenConfirmed = true,
                cooldownMs = 5_000L
            )
        )

        // 手机端拉起竞争落空（未确认上屏）时使用 2 秒短冷却，电视端维持 5 秒
        assertEquals(5_000L, GatePresentation.fullscreenCooldownMs(isTv = true))
        assertEquals(2_000L, GatePresentation.fullscreenCooldownMs(isTv = false))
        assertEquals(
            GatePresentation.FullscreenDecision.WAIT_COOLDOWN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + 2_000L,
                lastGateAt = t0,
                lastFullscreenAt = t0,
                fullscreenConfirmed = false,
                cooldownMs = 2_000L
            )
        )
        assertEquals(
            GatePresentation.FullscreenDecision.LAUNCH_FULLSCREEN,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = true,
                now = t0 + 2_001L,
                lastGateAt = t0,
                lastFullscreenAt = t0,
                fullscreenConfirmed = false,
                cooldownMs = 2_000L
            )
        )
    }

    @Test
    fun resetGateRetryOnHideAppliesOnlyToHealthyVisibleGate() {
        assertTrue(GatePresentation.shouldResetGateRetryOnHide(wasShowing = true, gateFailures = 0))
        assertFalse(GatePresentation.shouldResetGateRetryOnHide(wasShowing = false, gateFailures = 0))
        assertFalse(GatePresentation.shouldResetGateRetryOnHide(wasShowing = true, gateFailures = 1))
    }

    @Test
    fun fullscreenDecisionUsesOverlayWhenNotPreferredOrNotShowing() {
        assertEquals(
            GatePresentation.FullscreenDecision.USE_OVERLAY,
            GatePresentation.fullscreenDecision(
                preferFullscreen = false,
                shouldShow = true,
                now = 20_000L,
                lastGateAt = 10_000L,
                lastFullscreenAt = 10_000L
            )
        )
        assertEquals(
            GatePresentation.FullscreenDecision.USE_OVERLAY,
            GatePresentation.fullscreenDecision(
                preferFullscreen = true,
                shouldShow = false,
                now = 20_000L,
                lastGateAt = 10_000L,
                lastFullscreenAt = 10_000L
            )
        )
    }

    @Test
    fun destroyMuteReleaseClearsAllOnlyWhenNoLearningActivity() {
        assertTrue(GatePresentation.shouldReleaseAllMuteOnDestroy(hasLearningActivity = false))
        assertFalse(GatePresentation.shouldReleaseAllMuteOnDestroy(hasLearningActivity = true))
    }

    @Test
    fun fullscreenLaunchBlockedDuringPowerExitGraceOrShutdown() {
        val t0 = 50_000L
        val exitUntil = t0 + GatePresentation.POWER_EXIT_GRACE_MS
        // 正常状态允许拉起
        assertTrue(GatePresentation.fullscreenLaunchAllowed(interactive = true, screenOn = true, shuttingDown = false, now = t0, powerExitUntil = 0L))
        // 电源键退出宽限期内禁止重拉
        assertFalse(GatePresentation.fullscreenLaunchAllowed(interactive = true, screenOn = true, shuttingDown = false, now = t0 + 1_000L, powerExitUntil = exitUntil))
        // 宽限期结束后恢复允许
        assertTrue(GatePresentation.fullscreenLaunchAllowed(interactive = true, screenOn = true, shuttingDown = false, now = exitUntil, powerExitUntil = exitUntil))
        // 收到关机广播或非交互/熄屏时一律禁止
        assertFalse(GatePresentation.fullscreenLaunchAllowed(interactive = true, screenOn = true, shuttingDown = true, now = exitUntil + 1_000L, powerExitUntil = 0L))
        assertFalse(GatePresentation.fullscreenLaunchAllowed(interactive = false, screenOn = true, shuttingDown = false, now = t0, powerExitUntil = 0L))
        assertFalse(GatePresentation.fullscreenLaunchAllowed(interactive = true, screenOn = false, shuttingDown = false, now = t0, powerExitUntil = 0L))
    }

    @Test
    fun overlayPermissionAlertActionTracksRevokeAndRecovery() {
        // 首次未授权时不误报
        assertEquals(
            GatePresentation.OverlayAlertAction.NONE,
            GatePresentation.overlayPermissionAlertAction(supervisionEnabled = true, wasGranted = false, nowGranted = false)
        )
        // 曾授权后运行期被撤回 -> 触发告警通知 1003
        assertEquals(
            GatePresentation.OverlayAlertAction.NOTIFY_REVOKED,
            GatePresentation.overlayPermissionAlertAction(supervisionEnabled = true, wasGranted = true, nowGranted = false)
        )
        // 重新授权 -> 取消旧告警通知 1003
        assertEquals(
            GatePresentation.OverlayAlertAction.CANCEL_ALERT,
            GatePresentation.overlayPermissionAlertAction(supervisionEnabled = true, wasGranted = false, nowGranted = true)
        )
        // 总管控关闭 -> 取消告警，不误报
        assertEquals(
            GatePresentation.OverlayAlertAction.CANCEL_ALERT,
            GatePresentation.overlayPermissionAlertAction(supervisionEnabled = false, wasGranted = true, nowGranted = false)
        )
    }

    @Test
    fun trimHiddenOverlayNeverDestroysVisibleOrInputPendingGate() {
        // 正在显示的锁屏或挂起等待填空输入时，即使收到最高级低内存也绝不可销毁
        assertFalse(GateService.shouldTrimHiddenOverlay(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE, overlayShowing = true, inputActive = false))
        assertFalse(GateService.shouldTrimHiddenOverlay(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE, overlayShowing = false, inputActive = true))
        // 轻度内存提示不销毁
        assertFalse(GateService.shouldTrimHiddenOverlay(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, overlayShowing = false, inputActive = false))
        // 隐藏且空闲时，从 RUNNING_LOW 起立即释放缓存 WebView
        assertTrue(GateService.shouldTrimHiddenOverlay(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, overlayShowing = false, inputActive = false))
        assertTrue(GateService.shouldTrimHiddenOverlay(android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE, overlayShowing = false, inputActive = false))
    }

    @Test
    fun fullscreenFallsBackToOverlayAfterTwoUnconfirmedLaunchesAndGuardsNonTvProbe() {
        fun bridgeFor(isTv: Boolean): HostBridge = object : HostBridge {
            override val env = HostEnv(if (isTv) "tv" else "mobile", "0.7.5", 84, localOnly = true, debug = false)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = "{}"
            override fun isTv(): Boolean = isTv
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
        }

        // 1. 手机/平板端不因「探针权限 + 有音频」强切全屏；电视端保留该兼容逻辑
        val mobileEntry = RuntimeEntryImpl().apply { onStart(bridgeFor(isTv = false)) }
        assertFalse(mobileEntry.gate.preferFullscreen(forced = false, overlayProbeOnly = true, hadAudioAtPause = true))
        assertTrue(mobileEntry.gate.preferFullscreen(forced = true, overlayProbeOnly = false, hadAudioAtPause = false))

        val tvEntry = RuntimeEntryImpl().apply { onStart(bridgeFor(isTv = true)) }
        assertTrue(tvEntry.gate.preferFullscreen(forced = false, overlayProbeOnly = true, hadAudioAtPause = true))

        // 2. 连续两次拉起全屏都未被系统放行到前台（如小米 HyperOS 静默拦截）-> 自动熔断降级回悬浮层
        val t0 = 100_000L
        assertEquals(
            FullscreenAction.LAUNCH_FULLSCREEN,
            mobileEntry.gate.fullscreenDecision(true, true, t0, 0L, 0L, false, 2_000L)
        )
        assertEquals(
            FullscreenAction.WAIT_COOLDOWN,
            mobileEntry.gate.fullscreenDecision(true, true, t0 + 1_000L, t0, t0, false, 2_000L)
        )
        // 第 2 次尝试（仍允许一次重试）
        val t1 = t0 + 2_100L
        assertEquals(
            FullscreenAction.LAUNCH_FULLSCREEN,
            mobileEntry.gate.fullscreenDecision(true, true, t1, t0, t0, false, 2_000L)
        )
        // 第 2 次拉起后过冷却期仍未确认上屏 -> 降级为 USE_OVERLAY
        val t2 = t1 + 2_100L
        assertEquals(
            FullscreenAction.USE_OVERLAY,
            mobileEntry.gate.fullscreenDecision(true, true, t2, t1, t1, false, 2_000L)
        )
        // 降级后即使超过 5 分钟保持期，只要悬浮层仍在展示（hasGate=true）绝不中途拆窗重拉全屏
        mobileEntry.gate.evaluateTick(
            GateTickInput(
                awake = true, monitoring = true, ownForeground = false, isTv = false,
                pkg = "com.netease.party", ownPackage = "com.studyontv.mobile",
                whitelistedNow = false, isExempt = false, isExemptNonSettings = false,
                isLauncher = false, launcherPlaying = false, isTransient = false,
                trafficAssistPlaying = false, free = false, settingsBlocked = false,
                appRestricted = false, reason = "timeup", pendingFeedback = false,
                practiceMode = false, hasGate = true
            )
        )
        assertEquals(
            FullscreenAction.USE_OVERLAY,
            mobileEntry.gate.fullscreenDecision(true, true, t2 + 400_000L, t2, t1, false, 2_000L)
        )
        // 悬浮层关闭且超过 5 分钟后，允许重新探测一次全屏（用户可能已在系统里打开后台弹出权限）
        mobileEntry.gate.evaluateTick(
            GateTickInput(
                awake = true, monitoring = true, ownForeground = false, isTv = false,
                pkg = "com.netease.party", ownPackage = "com.studyontv.mobile",
                whitelistedNow = false, isExempt = false, isExemptNonSettings = false,
                isLauncher = false, launcherPlaying = false, isTransient = false,
                trafficAssistPlaying = false, free = false, settingsBlocked = false,
                appRestricted = false, reason = "timeup", pendingFeedback = false,
                practiceMode = false, hasGate = false
            )
        )
        assertEquals(
            FullscreenAction.LAUNCH_FULLSCREEN,
            mobileEntry.gate.fullscreenDecision(true, true, t2 + 401_000L, t2, t1, false, 2_000L)
        )
    }

    @Test
    fun `lock screen audio policy counts playback while locked and pauses audio on timeup`() {
        // 开启且非电视、锁屏且正在播音频、仍有额度 -> 继续扣时
        assertEquals(
            LockedAudioAction.COUNT,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = false, whitelisted = false,
                statusReason = "", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        // 锁屏播放期间额度用完 / 触发限时 -> 直接停播音频，不弹锁屏 UI
        assertEquals(
            LockedAudioAction.PAUSE_AUDIO,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = false, whitelisted = false,
                statusReason = "timeup", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        assertEquals(
            LockedAudioAction.PAUSE_AUDIO,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = false, whitelisted = false,
                statusReason = "", appRestricted = true, pendingFeedback = false, practiceMode = false
            )
        )
        // 关闭开关 / 电视端 / 亮屏 / 无音频 / 白名单 / 自由放行 / 关机 -> 不介入
        assertEquals(
            LockedAudioAction.NONE,
            LockScreenAudioPolicy.decide(
                enabled = false, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = false, whitelisted = false,
                statusReason = "", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        assertEquals(
            LockedAudioAction.NONE,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = true, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = false, whitelisted = false,
                statusReason = "", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        assertEquals(
            LockedAudioAction.NONE,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = false, free = false, whitelisted = false,
                statusReason = "", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        assertEquals(
            LockedAudioAction.NONE,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = false, whitelisted = true,
                statusReason = "timeup", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        assertEquals(
            LockedAudioAction.NONE,
            LockScreenAudioPolicy.decide(
                enabled = true, isTv = false, awake = false, shuttingDown = false,
                monitoring = true, audioPlaying = true, free = true, whitelisted = false,
                statusReason = "", appRestricted = false, pendingFeedback = false, practiceMode = false
            )
        )
        // 锁屏后前台掉到桌面或 null，仍保留锁屏前最近一个非桌面应用用于白名单判定
        assertEquals(
            "cn.com.langeasy.LangEasyLexis",
            LockScreenAudioPolicy.resolveAudioPackage(null, false, false, "cn.com.langeasy.LangEasyLexis")
        )
        assertEquals(
            "cn.com.langeasy.LangEasyLexis",
            LockScreenAudioPolicy.resolveAudioPackage("com.huawei.android.launcher", true, false, "cn.com.langeasy.LangEasyLexis")
        )
        assertEquals(
            "com.trim.music",
            LockScreenAudioPolicy.resolveAudioPackage("com.trim.music", false, false, "cn.com.langeasy.LangEasyLexis")
        )
        // 锁屏播放期间进程重启补算门限
        assertTrue(LockScreenAudioPolicy.allowWatchGapRecovery(false, isTv = false, lockScreenAudioEnabled = true, audioPlaying = true))
        assertFalse(LockScreenAudioPolicy.allowWatchGapRecovery(false, isTv = false, lockScreenAudioEnabled = false, audioPlaying = true))
        assertFalse(LockScreenAudioPolicy.allowWatchGapRecovery(false, isTv = false, lockScreenAudioEnabled = true, audioPlaying = false))
        assertFalse(LockScreenAudioPolicy.allowWatchGapRecovery(false, isTv = true, lockScreenAudioEnabled = true, audioPlaying = true))
    }

    @Test
    fun multiWindowLearningActivityDoesNotBypassGateAndDetectsSplitPeer() {
        // 分屏或自由小窗里的 MainActivity 只占部分屏幕，不能视为已全屏覆盖
        assertTrue(Foreground.isOwnFullscreenLearning(isMainActivity = true, isMultiWindow = false))
        assertFalse(Foreground.isOwnFullscreenLearning(isMainActivity = true, isMultiWindow = true))
        assertFalse(Foreground.isOwnFullscreenLearning(isMainActivity = false, isMultiWindow = false))
        assertFalse(
            GatePresentation.gateVisible(
                accessibilityGate = false,
                overlayPresenting = false,
                learningActivity = false,
                gateExpected = true
            )
        )

        // 分屏并排窗口（对方图层不高于自家且非画中画）必须被识别出来并计入拦截
        val splitWindows = listOf(
            WatchAccessibilityService.WindowSnapshot("com.studyontv.mobile", 1, layer = 5, inPictureInPicture = false, width = 1280, height = 1600),
            WatchAccessibilityService.WindowSnapshot("com.tencent.mm", 1, layer = 3, inPictureInPicture = false, width = 1280, height = 1600),
            WatchAccessibilityService.WindowSnapshot("com.miui.home", 1, layer = 1, inPictureInPicture = false, width = 2560, height = 1600)
        )
        val excluded = setOf("com.miui.home", "com.android.systemui", "com.whitelisted.course")
        assertEquals(
            "com.tencent.mm",
            WatchAccessibilityService.findCoexistingExternalPackage(splitWindows, "com.studyontv.mobile") { it in excluded }
        )

        // 另一半仅为桌面、系统栏、白名单网课或 0 尺寸窗口时不误报
        val safeWindows = listOf(
            WatchAccessibilityService.WindowSnapshot("com.studyontv.mobile", 1, layer = 5, inPictureInPicture = false, width = 1280, height = 1600),
            WatchAccessibilityService.WindowSnapshot("com.whitelisted.course", 1, layer = 4, inPictureInPicture = false, width = 1280, height = 1600),
            WatchAccessibilityService.WindowSnapshot("com.tencent.mm", 1, layer = 6, inPictureInPicture = false, width = 0, height = 0),
            WatchAccessibilityService.WindowSnapshot("com.android.systemui", 2, layer = 9, inPictureInPicture = false, width = 2560, height = 80)
        )
        assertEquals(
            null,
            WatchAccessibilityService.findCoexistingExternalPackage(safeWindows, "com.studyontv.mobile") { it in excluded }
        )
    }

    @Test
    fun parentLaunchGraceAndOverlayAdminFallbackInvariants() {
        val t0 = 80_000L
        val until = t0 + GateService.PARENT_LAUNCH_GRACE_MS
        assertTrue(GateService.isParentLaunchGraceActive(t0, until))
        assertTrue(GateService.isParentLaunchGraceActive(until - 1L, until))
        assertFalse(GateService.isParentLaunchGraceActive(until, until))
        assertFalse(GateService.isParentLaunchGraceActive(t0, 0L))

        // 仅当悬浮层仍在屏且 ParentActivity 未进入前台时才回落到悬浮层 /admin/
        assertTrue(GateParentHandoff.shouldFallbackToOverlayAdmin(overlayAttached = true, parentResumed = false))
        assertFalse(GateParentHandoff.shouldFallbackToOverlayAdmin(overlayAttached = true, parentResumed = true))
        assertFalse(GateParentHandoff.shouldFallbackToOverlayAdmin(overlayAttached = false, parentResumed = false))

        // 曾加载过 /admin/ 的悬浮窗收起时必须立即销毁，绝不进入 60 秒缓存池复用
        assertTrue(GateParentHandoff.shouldDestroyOnHide(inOverlayAdmin = true, lastErrorKind = "", pageReady = true))
        assertFalse(GateParentHandoff.shouldDestroyOnHide(inOverlayAdmin = false, lastErrorKind = "", pageReady = true))
        assertTrue(GateParentHandoff.shouldDestroyOnHide(inOverlayAdmin = false, lastErrorKind = "page-blank", pageReady = true))
        assertTrue(GateParentHandoff.shouldDestroyOnHide(inOverlayAdmin = false, lastErrorKind = "", pageReady = false))

        // 悬浮层处于 /admin/ 时不把方向键/回车劫持给 RemoteKeys，返回键优先后退否则退回锁屏页
        assertEquals(
            GateParentHandoff.AdminKeyAction.DELEGATE_LOCK,
            GateParentHandoff.decideAdminKey(false, android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.ACTION_DOWN, 0, false)
        )
        assertEquals(
            GateParentHandoff.AdminKeyAction.GO_BACK,
            GateParentHandoff.decideAdminKey(true, android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.ACTION_DOWN, 0, true)
        )
        assertEquals(
            GateParentHandoff.AdminKeyAction.EXIT_ADMIN,
            GateParentHandoff.decideAdminKey(true, android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.ACTION_DOWN, 0, false)
        )
        assertEquals(
            GateParentHandoff.AdminKeyAction.CONSUME,
            GateParentHandoff.decideAdminKey(true, android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.ACTION_DOWN, 1, false)
        )
        assertEquals(
            GateParentHandoff.AdminKeyAction.CONSUME,
            GateParentHandoff.decideAdminKey(true, android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.ACTION_UP, 0, false)
        )
        assertEquals(
            GateParentHandoff.AdminKeyAction.PASS_TO_WEB,
            GateParentHandoff.decideAdminKey(true, android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.ACTION_DOWN, 0, false)
        )
    }

    @Test
    fun tvKeyboardKeySummonAndImeSummaryInvariants() {
        assertTrue(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.ACTION_UP, false))
        assertTrue(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.ACTION_UP, true))
        assertFalse(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_DPAD_CENTER, android.view.KeyEvent.ACTION_DOWN, false))
        assertTrue(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.ACTION_UP, false))
        assertFalse(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_ENTER, android.view.KeyEvent.ACTION_UP, true))
        assertTrue(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_NUMPAD_ENTER, android.view.KeyEvent.ACTION_UP, false))
        assertFalse(GateOverlayInput.shouldSummonKeyboardOnKey(android.view.KeyEvent.KEYCODE_BACK, android.view.KeyEvent.ACTION_UP, false))

        assertEquals("none", GateOverlayInput.formatImeSummary(emptyList()))
        assertEquals("2[com.a,com.b]", GateOverlayInput.formatImeSummary(listOf("com.a", "com.b")))
        assertEquals("5[a,b,c,d]", GateOverlayInput.formatImeSummary(listOf("a", "b", "c", "d", "e")))
    }

    @Test
    fun runtimeParentGraceOverlayAdminAndTvTextInputInvariants() {
        val entry = RuntimeEntryImpl()
        val bridge = object : HostBridge {
            override val env = HostEnv("mobile", "0.7.9", 88, localOnly = false, debug = false)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = "{}"
            override fun isTv(): Boolean = false
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
        }
        entry.onStart(bridge)

        fun tick(ownForeground: Boolean = false, hasGate: Boolean = true, free: Boolean = false, awake: Boolean = true) =
            entry.gate.evaluateTick(
                GateTickInput(
                    awake = awake, monitoring = true, ownForeground = ownForeground, isTv = false,
                    pkg = "com.tencent.mm", ownPackage = "com.studyontv.mobile",
                    whitelistedNow = false, isExempt = false, isExemptNonSettings = false,
                    isLauncher = false, launcherPlaying = false, isTransient = false,
                    trafficAssistPlaying = false, free = free, settingsBlocked = false,
                    appRestricted = false, reason = if (free) "" else "daily_limit",
                    pendingFeedback = false, practiceMode = false, hasGate = hasGate
                )
            )

        // 1. 进入悬浮层 /admin/ 兜底后：保持悬浮层不被收起、不触发强制全屏覆盖；解锁后立即放行收起
        assertEquals("""{"ok":true}""", entry.handleBridge("enterOverlayAdmin", ""))
        val duringAdmin = tick(ownForeground = false, hasGate = true, free = false)
        assertFalse(duringAdmin.shouldHideGate)
        assertEquals(
            FullscreenAction.USE_OVERLAY,
            entry.gate.fullscreenDecision(true, true, 50_000L, 0L, 0L, false, 2_000L)
        )
        val afterUnlock = tick(ownForeground = false, hasGate = true, free = true)
        assertTrue(afterUnlock.shouldHideGate)

        // 2. 电视软键盘代理页路由：v0.7.8/v0.7.9 全部走 runtime；v0.7.10+ 悬浮层走宿主内嵌、全屏页走 runtime
        assertTrue(com.studyontv.runtime.RuntimeTvTextInput.shouldUseRuntimeInput(88, isTv = true, hasGateOverlay = true, hasKernel = true))
        assertTrue(com.studyontv.runtime.RuntimeTvTextInput.shouldUseRuntimeInput(87, isTv = true, hasGateOverlay = false, hasKernel = true))
        assertFalse(com.studyontv.runtime.RuntimeTvTextInput.shouldUseRuntimeInput(89, isTv = true, hasGateOverlay = true, hasKernel = true))
        assertTrue(com.studyontv.runtime.RuntimeTvTextInput.shouldUseRuntimeInput(89, isTv = true, hasGateOverlay = false, hasKernel = true))
        assertFalse(com.studyontv.runtime.RuntimeTvTextInput.shouldUseRuntimeInput(88, isTv = false, hasGateOverlay = false, hasKernel = true))

        // 3. 结果回传一次性消费不变量
        com.studyontv.runtime.RuntimeTvTextInput.complete("req_test_1", accepted = true, text = "42", nowMs = 1_000L)
        val first = org.json.JSONObject(entry.handleBridge("takeTextInputResult", "req_test_1")!!)
        assertTrue(first.getBoolean("ready"))
        assertTrue(first.getBoolean("accepted"))
        assertEquals("42", first.getString("text"))
        val second = org.json.JSONObject(entry.handleBridge("takeTextInputResult", "req_test_1")!!)
        assertFalse(second.getBoolean("ready"))

        // 4. openParent 入口路由与任务栈隔离不变量：前台 Activity 交还原生压栈，悬浮窗须带 MULTIPLE_TASK 防复用旧 MainActivity 任务
        assertTrue(RuntimeEntryImpl.shouldDelegateOpenParentToActivity("""{"overlay":false}"""))
        assertFalse(RuntimeEntryImpl.shouldDelegateOpenParentToActivity("""{"overlay":true}"""))
        assertFalse(RuntimeEntryImpl.shouldDelegateOpenParentToActivity(""))
        val flags = RuntimeEntryImpl.parentLaunchIntentFlags()
        assertTrue((flags and android.content.Intent.FLAG_ACTIVITY_NEW_TASK) != 0)
        assertTrue((flags and android.content.Intent.FLAG_ACTIVITY_MULTIPLE_TASK) != 0)

        // 5. 全屏受限/设置拦截页静音不变量：即使自由时段仍需维持静音，分屏或普通学习页除外
        assertTrue(GatePresentation.isFullscreenRestrictedGate(isGateActivity = true, isMultiWindow = false, launchReason = "app_restricted"))
        assertTrue(GatePresentation.isFullscreenRestrictedGate(isGateActivity = true, isMultiWindow = false, launchReason = "settings"))
        assertFalse(GatePresentation.isFullscreenRestrictedGate(isGateActivity = true, isMultiWindow = true, launchReason = "app_restricted"))
        assertFalse(GatePresentation.isFullscreenRestrictedGate(isGateActivity = true, isMultiWindow = false, launchReason = "timeup"))
        assertFalse(GatePresentation.isFullscreenRestrictedGate(isGateActivity = false, isMultiWindow = false, launchReason = "app_restricted"))

        // 6. 旧底座（v0.7.8/v0.7.9）悬浮层填空代理页返回时，非密码答题必须接力 GateActivity 防掉回电视死循环
        assertTrue(com.studyontv.runtime.RuntimeTvTextInput.shouldHandOffToGateActivity(fromOverlay = true, passwordMode = false))
        assertFalse(com.studyontv.runtime.RuntimeTvTextInput.shouldHandOffToGateActivity(fromOverlay = true, passwordMode = true))
        assertFalse(com.studyontv.runtime.RuntimeTvTextInput.shouldHandOffToGateActivity(fromOverlay = false, passwordMode = false))
    }

    @Test
    fun pauseWhenNotPlayingPausesCountdownAfterDebounceWithoutBypassingLocks() {
        var nowMs = 10_000L
        var mediaPlaying = false
        var configJson = """{"ext":{"pauseWhenNotPlaying":false}}"""
        val prevClock = com.studyontv.runtime.RuntimeWhitelistVerifier.elapsedMsProvider
        com.studyontv.runtime.RuntimeWhitelistVerifier.elapsedMsProvider = { nowMs }
        com.studyontv.runtime.RuntimeOsController.mediaPlaybackProbeForTest = { mediaPlaying }
        val bridge = object : HostBridge {
            override val env = HostEnv("tv", "0.7.10", 89, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = configJson
            override fun isTv(): Boolean = true
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
        }
        val entry = RuntimeEntryImpl()
        try {
            entry.onStart(bridge)
            fun makeInput(reason: String = "", appRestricted: Boolean = false) = GateTickInput(
                awake = true, monitoring = true, ownForeground = false, isTv = true,
                pkg = "com.ktcp.video", ownPackage = "com.studyontv.tv",
                whitelistedNow = false, isExempt = false, isExemptNonSettings = false,
                isLauncher = false, launcherPlaying = false, isTransient = false,
                trafficAssistPlaying = false, free = false, settingsBlocked = false,
                appRestricted = appRestricted, reason = reason,
                pendingFeedback = false, practiceMode = false, hasGate = false
            )

            // 开关关闭（默认）：即便没有视频在播也照常计时
            val offTick = entry.gate.evaluateTick(makeInput())
            assertTrue(offTick.active)
            assertTrue(offTick.wasUsing)

            // 开启开关且尚未开始播放：直接暂停计时
            configJson = """{"ext":{"pauseWhenNotPlaying":true}}"""
            val coldIdle = entry.gate.evaluateTick(makeInput())
            assertFalse(coldIdle.active)
            assertFalse(coldIdle.wasUsing)
            assertTrue(coldIdle.protecting)

            // 开始播放视频：立即恢复计时
            mediaPlaying = true
            val playing = entry.gate.evaluateTick(makeInput())
            assertTrue(playing.active)
            assertTrue(playing.wasUsing)

            // 暂停视频 3 秒内（缓冲防抖期）：继续计时防抖动
            mediaPlaying = false
            nowMs += 3_000L
            val buffering = entry.gate.evaluateTick(makeInput())
            assertTrue(buffering.active)
            assertTrue(buffering.wasUsing)

            // 暂停满 6 秒后：停止扣时
            nowMs += 4_000L
            val paused = entry.gate.evaluateTick(makeInput())
            assertFalse(paused.active)
            assertFalse(paused.wasUsing)
            assertTrue(paused.protecting)

            // 已到时锁屏（timeup）或单应用限时锁定：暂停视频绝不得放行锁屏
            val lockedTimeup = entry.gate.evaluateTick(makeInput(reason = "timeup"))
            assertTrue(lockedTimeup.protecting)
            assertTrue(lockedTimeup.gateExpectedNow)
            assertFalse(lockedTimeup.shouldHideGate)

            val lockedApp = entry.gate.evaluateTick(makeInput(appRestricted = true))
            assertTrue(lockedApp.protecting)
            assertTrue(lockedApp.gateExpectedNow)
            assertFalse(lockedApp.shouldHideGate)

            // 恢复播放：立刻继续计时
            mediaPlaying = true
            nowMs += 1_000L
            val resumed = entry.gate.evaluateTick(makeInput())
            assertTrue(resumed.active)
            assertTrue(resumed.wasUsing)
        } finally {
            entry.onStop()
            com.studyontv.runtime.RuntimeOsController.mediaPlaybackProbeForTest = null
            com.studyontv.runtime.RuntimeWhitelistVerifier.elapsedMsProvider = prevClock
        }
    }
}
