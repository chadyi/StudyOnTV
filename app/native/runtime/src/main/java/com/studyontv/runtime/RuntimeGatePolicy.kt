package com.studyontv.runtime

import android.app.Service
import android.os.SystemClock
import com.studyontv.host.CountdownInput
import com.studyontv.host.FullscreenAction
import com.studyontv.host.GatePolicy
import com.studyontv.host.GateTickDecision
import com.studyontv.host.GateTickInput
import com.studyontv.host.HostBridge
import com.studyontv.host.OverlayAlertKind
import org.json.JSONObject

/**
 * 锁屏展示、手势防切出冷却、重试退避与静音一致性策略，随 runtime-v* 热更生效。
 */
internal class RuntimeGatePolicy(
    private val bridgeProvider: () -> HostBridge? = { null },
    private val stickyWhitelistPausedProvider: () -> Boolean = { false },
    private val staleWhitelistVerifier: (String, Boolean, Set<String>) -> RuntimeWhitelistVerifier.StaleReason = { _, _, _ ->
        RuntimeWhitelistVerifier.StaleReason.NONE
    },
    private val standbyVerifier: (String?, Boolean) -> Boolean = { _, _ -> false },
    private val onStandbyChanged: (Boolean) -> Unit = { },
    private val mediaPlaybackActiveProvider: () -> Boolean = { true },
    private val onTempUnlockObserved: () -> Unit = { },
    private val gateServiceProvider: () -> Service? = { null }
) : GatePolicy {

    companion object {
        private const val VISIBLE_RETRY_MS = 1_800L
        private const val VISIBILITY_GRACE_MS = 3_200L
        private const val FULLSCREEN_COOLDOWN_MS = 5_000L
        private const val MOBILE_FULLSCREEN_COOLDOWN_MS = 2_000L
        private const val FULLSCREEN_RELAUNCH_MIN_MS = 400L
        private const val MAX_FAILURE_RETRY_MS = 10_000L
        private const val FULLSCREEN_UNCONFIRMED_FALLBACK_LIMIT = 2
        private const val FULLSCREEN_FALLBACK_HOLD_MS = 300_000L
        private const val FULLSCREEN_STALE_GAP_MS = 30_000L
        internal const val MEDIA_PAUSE_DEBOUNCE_MS = 6_000L
    }

    /** 锁屏期间互斥的临时放行窗口，用单一不可变快照替代零散时间戳字段，防止跨线程半更新与窗口串台。 */
    private sealed interface GateAllowance {
        object None : GateAllowance
        data class ParentLaunch(val untilMs: Long) : GateAllowance
        data class TextInput(val untilMs: Long) : GateAllowance
        data class ExemptAppLaunch(val pkg: String, val untilMs: Long) : GateAllowance
        data class PhotoCapture(
            val token: String,
            val allowedPackages: Set<String>,
            val untilMs: Long,
            val launchGraceUntilMs: Long,
            val sawExternalCamera: Boolean = false
        ) : GateAllowance
    }

    @Volatile private var lastTickIsTv: Boolean? = null
    @Volatile private var lastTickHasGate: Boolean = false
    @Volatile private var lastTickFree: Boolean = false
    @Volatile private var lastTickStaleWhitelist: Boolean = false
    @Volatile private var lastTickStandbyForeground: Boolean = false
    @Volatile private var lastLoggedStaleKey: String = ""
    @Volatile private var lastLoggedStandbyKey: String = ""
    @Volatile private var lastRemoteStateSig: String = ""
    @Volatile private var unconfirmedFullscreenStreak: Int = 0
    @Volatile private var lastIssuedLaunchAt: Long = -1L
    @Volatile private var lastCountedFullscreenAt: Long = -1L
    @Volatile private var fallbackUntilElapsed: Long = 0L
    @Volatile private var allowance: GateAllowance = GateAllowance.None
    @Volatile private var overlayAdminActive: Boolean = false
    @Volatile private var cachedConfigRaw: String = ""
    @Volatile private var cachedPauseWhenNotPlaying: Boolean = false
    @Volatile private var cachedCountdownPrefs: RuntimeCountdownOverlay.Prefs = RuntimeCountdownOverlay.Prefs()
    @Volatile private var lastMediaPlayingAtMs: Long = -1L
    @Volatile private var lastMediaPauseLogPkg: String = ""
    private val jvmStartNano: Long = System.nanoTime()

    internal fun nowElapsedMs(): Long {
        val elapsed = try { RuntimeWhitelistVerifier.elapsedMsProvider() } catch (_: Throwable) { 0L }
        return if (elapsed > 0L) elapsed else ((System.nanoTime() - jvmStartNano) / 1_000_000L) + 1_000L
    }

    internal fun beginParentLaunchGrace(nowMs: Long = nowElapsedMs(), graceMs: Long = 3_000L) {
        if (graceMs > 0L) {
            allowance = GateAllowance.ParentLaunch(nowMs + graceMs)
        } else if (allowance is GateAllowance.ParentLaunch) {
            allowance = GateAllowance.None
        }
    }

    internal fun beginTextInputGrace(nowMs: Long = nowElapsedMs(), graceMs: Long = 2_000L) {
        if (graceMs > 0L) {
            allowance = GateAllowance.TextInput(nowMs + graceMs)
        } else if (allowance is GateAllowance.TextInput) {
            allowance = GateAllowance.None
        }
    }

    internal fun beginExemptAppLaunchGrace(pkg: String, nowMs: Long = nowElapsedMs(), graceMs: Long = 4_000L) {
        val trimmed = pkg.trim()
        if (trimmed.isNotEmpty() && graceMs > 0L) {
            allowance = GateAllowance.ExemptAppLaunch(trimmed, nowMs + graceMs)
        } else if (allowance is GateAllowance.ExemptAppLaunch) {
            allowance = GateAllowance.None
        }
    }

    internal fun clearExemptAppLaunchGrace() {
        if (allowance is GateAllowance.ExemptAppLaunch) allowance = GateAllowance.None
    }

    internal fun beginPhotoCapture(
        token: String,
        allowedPackages: Set<String>,
        nowMs: Long = nowElapsedMs(),
        maxDurationMs: Long = 180_000L,
        launchGraceMs: Long = 4_000L
    ) {
        allowance = GateAllowance.PhotoCapture(
            token = token,
            allowedPackages = allowedPackages,
            untilMs = nowMs + maxDurationMs.coerceAtLeast(0L),
            launchGraceUntilMs = nowMs + launchGraceMs.coerceAtLeast(0L),
            sawExternalCamera = false
        )
    }

    internal fun extendPhotoLaunchGrace(token: String, nowMs: Long = nowElapsedMs(), launchGraceMs: Long = 3_000L) {
        val cur = allowance as? GateAllowance.PhotoCapture ?: return
        if (token.isEmpty() || token != cur.token || cur.untilMs <= nowMs) return
        allowance = cur.copy(launchGraceUntilMs = maxOf(cur.launchGraceUntilMs, nowMs + launchGraceMs.coerceAtLeast(0L)))
    }

    internal fun endPhotoCapture(token: String? = null, nowMs: Long = nowElapsedMs(), returnGraceMs: Long = 0L): Boolean {
        val cur = allowance as? GateAllowance.PhotoCapture
        if (token != null && cur?.token != token) return false
        allowance = if (returnGraceMs > 0L) GateAllowance.TextInput(nowMs + returnGraceMs) else GateAllowance.None
        return true
    }

    internal fun isPhotoCaptureActive(nowMs: Long = nowElapsedMs()): Boolean =
        (allowance as? GateAllowance.PhotoCapture)?.let { it.untilMs > nowMs } == true

    internal fun setOverlayAdminActive(active: Boolean) {
        overlayAdminActive = active
        if (allowance is GateAllowance.ParentLaunch) allowance = GateAllowance.None
    }

    internal fun isParentLaunchGraceActive(nowMs: Long = nowElapsedMs()): Boolean =
        (allowance as? GateAllowance.ParentLaunch)?.let { it.untilMs > nowMs } == true

    internal fun isTextInputGraceActive(nowMs: Long = nowElapsedMs()): Boolean =
        (allowance as? GateAllowance.TextInput)?.let { it.untilMs > nowMs } == true

    internal fun isOverlayAdminActive(): Boolean = overlayAdminActive
    internal fun lastTickHasGateOverlay(): Boolean = lastTickHasGate

    internal fun resetState() {
        lastTickIsTv = null
        lastTickHasGate = false
        lastTickFree = false
        lastTickStaleWhitelist = false
        lastTickStandbyForeground = false
        lastLoggedStaleKey = ""
        lastLoggedStandbyKey = ""
        lastRemoteStateSig = ""
        unconfirmedFullscreenStreak = 0
        lastIssuedLaunchAt = -1L
        lastCountedFullscreenAt = -1L
        fallbackUntilElapsed = 0L
        allowance = GateAllowance.None
        overlayAdminActive = false
        cachedConfigRaw = ""
        cachedPauseWhenNotPlaying = false
        cachedCountdownPrefs = RuntimeCountdownOverlay.Prefs()
        lastMediaPlayingAtMs = -1L
        lastMediaPauseLogPkg = ""
    }

    private fun refreshConfigCache(bridge: HostBridge?) {
        val raw = try { bridge?.configJson().orEmpty() } catch (_: Throwable) { "" }
        if (raw == cachedConfigRaw) return
        val pauseWhenNotPlaying = try {
            if (raw.isEmpty()) false
            else JSONObject(raw).optJSONObject("ext")?.optBoolean("pauseWhenNotPlaying", false) == true
        } catch (_: Throwable) {
            false
        }
        val countdownPrefs = RuntimeCountdownOverlay.parsePrefs(raw)
        cachedPauseWhenNotPlaying = pauseWhenNotPlaying
        cachedCountdownPrefs = countdownPrefs
        cachedConfigRaw = raw
    }

    private fun isPauseWhenNotPlayingEnabled(bridge: HostBridge?): Boolean {
        refreshConfigCache(bridge)
        return cachedPauseWhenNotPlaying
    }

    private fun isMediaRecentlyPlaying(nowMs: Long): Boolean {
        val playingNow = try { mediaPlaybackActiveProvider() } catch (_: Throwable) { true }
        if (playingNow) {
            lastMediaPlayingAtMs = nowMs
            return true
        }
        val last = lastMediaPlayingAtMs
        if (last < 0L || nowMs < last) return false
        return nowMs - last < MEDIA_PAUSE_DEBOUNCE_MS
    }

    private fun isOverrideModeUnlock(bridge: HostBridge?): Boolean {
        if (bridge == null) return false
        return try {
            val raw = bridge.localApi("GET", "/api/learning/state", "", asParent = false, bypassIntercept = true)
            val env = JSONObject(raw)
            if (env.optInt("status", 0) !in 200..299) {
                false
            } else {
                val body = JSONObject(env.optString("body"))
                body.optJSONObject("learning")?.optJSONObject("override")?.optString("mode") == "unlock"
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun isTvDevice(): Boolean = bridgeProvider()?.isTv() ?: lastTickIsTv ?: true

    override fun fullscreenCooldownMs(isTv: Boolean): Long =
        if (isTv) FULLSCREEN_COOLDOWN_MS else MOBILE_FULLSCREEN_COOLDOWN_MS

    override fun shouldResetGateRetryOnHide(wasShowing: Boolean, gateFailures: Int): Boolean =
        wasShowing && gateFailures == 0

    override fun fullscreenLaunchAllowed(
        interactive: Boolean,
        screenOn: Boolean,
        shuttingDown: Boolean,
        now: Long,
        powerExitUntil: Long
    ): Boolean = interactive && screenOn && !shuttingDown && (powerExitUntil <= 0L || now >= powerExitUntil)

    override fun fullscreenDecision(
        preferFullscreen: Boolean,
        shouldShow: Boolean,
        now: Long,
        lastGateAt: Long,
        lastFullscreenAt: Long,
        fullscreenConfirmed: Boolean,
        cooldownMs: Long
    ): FullscreenAction {
        if (!preferFullscreen || !shouldShow || overlayAdminActive) {
            lastIssuedLaunchAt = -1L
            unconfirmedFullscreenStreak = 0
            return FullscreenAction.USE_OVERLAY
        }
        if (now < lastIssuedLaunchAt || (fallbackUntilElapsed > 0L && now < fallbackUntilElapsed - FULLSCREEN_FALLBACK_HOLD_MS)) {
            unconfirmedFullscreenStreak = 0
            lastIssuedLaunchAt = -1L
            lastCountedFullscreenAt = -1L
            fallbackUntilElapsed = 0L
        }
        if (fullscreenConfirmed) {
            unconfirmedFullscreenStreak = 0
            lastIssuedLaunchAt = -1L
            lastCountedFullscreenAt = -1L
            fallbackUntilElapsed = 0L
            val relaunchReady = lastFullscreenAt <= 0L || now - lastFullscreenAt >= FULLSCREEN_RELAUNCH_MIN_MS
            if (relaunchReady) {
                lastIssuedLaunchAt = now
                return FullscreenAction.LAUNCH_FULLSCREEN
            }
            return FullscreenAction.WAIT_COOLDOWN
        }
        if (fallbackUntilElapsed > 0L) {
            if (now < fallbackUntilElapsed || lastTickHasGate) {
                return FullscreenAction.USE_OVERLAY
            }
            fallbackUntilElapsed = 0L
            unconfirmedFullscreenStreak = 0
            lastIssuedLaunchAt = -1L
            lastCountedFullscreenAt = -1L
        }
        if (lastFullscreenAt <= 0L) {
            unconfirmedFullscreenStreak = 0
            lastCountedFullscreenAt = -1L
        }
        val gateReady = lastGateAt <= 0L || now - lastGateAt > VISIBLE_RETRY_MS
        val fullscreenReady = lastFullscreenAt <= 0L || now - lastFullscreenAt > cooldownMs
        if (!gateReady || !fullscreenReady) return FullscreenAction.WAIT_COOLDOWN

        // 同一轮连续拉起全屏后超过冷却期仍未确认上屏，说明后台弹出被系统静默拦截（如小米 HyperOS），自动降级回悬浮层
        if (lastFullscreenAt > 0L && lastFullscreenAt == lastIssuedLaunchAt && lastFullscreenAt != lastCountedFullscreenAt) {
            lastCountedFullscreenAt = lastFullscreenAt
            val staleGap = maxOf(cooldownMs * 4L, FULLSCREEN_STALE_GAP_MS)
            if (now - lastFullscreenAt <= staleGap) {
                unconfirmedFullscreenStreak++
                if (unconfirmedFullscreenStreak >= FULLSCREEN_UNCONFIRMED_FALLBACK_LIMIT) {
                    fallbackUntilElapsed = now + FULLSCREEN_FALLBACK_HOLD_MS
                    unconfirmedFullscreenStreak = 0
                    lastIssuedLaunchAt = -1L
                    bridgeProvider()?.log("warn", "Gate", "全屏学习页连续 $FULLSCREEN_UNCONFIRMED_FALLBACK_LIMIT 次未上屏，自动降级为悬浮层")
                    return FullscreenAction.USE_OVERLAY
                }
            } else {
                unconfirmedFullscreenStreak = 0
            }
        }
        lastIssuedLaunchAt = now
        return FullscreenAction.LAUNCH_FULLSCREEN
    }

    override fun shouldReleaseAllMuteOnDestroy(hasLearningActivity: Boolean): Boolean = !hasLearningActivity

    override fun overlayPermissionAlertAction(
        supervisionEnabled: Boolean,
        wasGranted: Boolean,
        nowGranted: Boolean
    ): OverlayAlertKind = when {
        !supervisionEnabled || nowGranted -> OverlayAlertKind.CANCEL_ALERT
        wasGranted -> OverlayAlertKind.NOTIFY_REVOKED
        else -> OverlayAlertKind.NONE
    }

    override fun failureRetryDelayMs(failures: Int): Long = when {
        failures <= 1 -> 2_000L
        failures <= 3 -> 3_000L
        failures <= 6 -> 5_000L
        else -> MAX_FAILURE_RETRY_MS
    }

    override fun preferFullscreen(forced: Boolean, overlayProbeOnly: Boolean, hadAudioAtPause: Boolean): Boolean =
        forced || (isTvDevice() && overlayProbeOnly && hadAudioAtPause)

    override fun presenting(attached: Boolean, verifiedVisible: Boolean, attachedForMs: Long): Boolean =
        attached && (verifiedVisible || attachedForMs < VISIBILITY_GRACE_MS)

    override fun shouldAutoDismissGateActivity(
        awake: Boolean,
        gateExpected: Boolean,
        underlyingWhitelisted: Boolean,
        free: Boolean,
        canExit: Boolean,
        freeQuotaSeconds: Long,
        dailyGoalDone: Boolean,
        launchReason: String?
    ): Boolean = awake && !gateExpected &&
        (underlyingWhitelisted || free || (canExit && (freeQuotaSeconds > 0L || dailyGoalDone))) &&
        !launchReason.isNullOrEmpty() && launchReason != "settings" && launchReason != "app_restricted"

    override fun gateVisible(
        accessibilityGate: Boolean,
        overlayPresenting: Boolean,
        learningActivity: Boolean,
        gateExpected: Boolean,
        fallbackPending: Boolean
    ): Boolean = accessibilityGate || overlayPresenting || fallbackPending || (learningActivity && gateExpected)

    override fun muteAllowed(gateVisible: Boolean, inputActive: Boolean, free: Boolean): Boolean =
        !free && (inputActive || gateVisible)

    override fun failureSummary(canDraw: Boolean, accessibility: Boolean, api: Int): String = when {
        !canDraw && !accessibility -> "缺少悬浮窗与无障碍权限"
        api < 26 -> "系统版本过低，无法悬浮显示"
        canDraw -> "悬浮窗被系统拒绝"
        else -> "无障碍覆盖层不可用"
    }

    private fun allowanceDecision(shouldHideGate: Boolean): GateTickDecision = GateTickDecision(
        active = false,
        effectiveFree = false,
        mobileHome = false,
        protecting = false,
        gateReason = "",
        gateExpectedNow = false,
        wasUsing = false,
        shouldHideGate = shouldHideGate
    )

    private fun evaluateAllowance(input: GateTickInput, nowMs: Long): GateTickDecision? {
        return when (val cur = allowance) {
            GateAllowance.None -> null
            is GateAllowance.PhotoCapture -> {
                if (nowMs >= cur.untilMs || input.settingsBlocked || input.appRestricted) {
                    allowance = GateAllowance.None
                    null
                } else if (input.ownForeground) {
                    null
                } else {
                    val pkgNow = input.pkg
                    val allowedCameraPkg = pkgNow.isNullOrEmpty() ||
                        pkgNow == input.ownPackage ||
                        input.isTransient ||
                        RuntimePhotoInput.isAllowedCameraOrPickerPackage(pkgNow, cur.allowedPackages)
                    val sawCamera = cur.sawExternalCamera ||
                        (allowedCameraPkg && !pkgNow.isNullOrEmpty() && pkgNow != input.ownPackage && !input.isTransient)
                    if (sawCamera != cur.sawExternalCamera) {
                        allowance = cur.copy(sawExternalCamera = true)
                    }
                    val inLaunchGrace = nowMs < cur.launchGraceUntilMs && !sawCamera
                    if (allowedCameraPkg || inLaunchGrace) {
                        allowanceDecision(shouldHideGate = true)
                    } else {
                        // 切去非相机/相册应用（如抖音、游戏）或离开相机回桌面，立刻收回拍照放行并按正常管控处理
                        allowance = GateAllowance.None
                        null
                    }
                }
            }
            is GateAllowance.ExemptAppLaunch -> {
                val pkgNow = input.pkg
                if (nowMs >= cur.untilMs || (!pkgNow.isNullOrEmpty() && pkgNow == cur.pkg && input.whitelistedNow)) {
                    allowance = GateAllowance.None
                    null
                } else {
                    val transitioning = pkgNow.isNullOrEmpty() ||
                        pkgNow == input.ownPackage ||
                        pkgNow == cur.pkg ||
                        input.isTransient ||
                        input.isLauncher ||
                        input.whitelistedNow
                    if (transitioning) {
                        allowanceDecision(shouldHideGate = true)
                    } else {
                        // 过渡期内切去非白名单应用，立刻收回启动放行并按正常管控拦截
                        allowance = GateAllowance.None
                        null
                    }
                }
            }
            is GateAllowance.ParentLaunch -> {
                if (input.ownForeground || nowMs >= cur.untilMs) {
                    allowance = GateAllowance.None
                    null
                } else {
                    allowanceDecision(shouldHideGate = false)
                }
            }
            is GateAllowance.TextInput -> {
                if (nowMs >= cur.untilMs) {
                    allowance = GateAllowance.None
                    null
                } else if (input.ownForeground) {
                    null
                } else {
                    allowanceDecision(shouldHideGate = false)
                }
            }
        }
    }

    override fun evaluateTick(input: GateTickInput): GateTickDecision {
        lastTickIsTv = input.isTv
        lastTickHasGate = input.hasGate
        val enteredFree = input.free && !lastTickFree
        lastTickFree = input.free
        val nowMs = nowElapsedMs()
        if (input.ownForeground) {
            overlayAdminActive = false
        } else if (!input.hasGate && overlayAdminActive) {
            overlayAdminActive = false
        } else if (overlayAdminActive && input.free) {
            overlayAdminActive = false
        }
        val bridge = bridgeProvider()
        if (enteredFree && input.monitoring && isOverrideModeUnlock(bridge)) {
            // 兼容旧底座锁定页直接调用 quizUnlock 且 WebView 抢先销毁未回调 notifyParentUnlock 的场景
            onTempUnlockObserved()
        }
        evaluateAllowance(input, nowMs)?.let { return it }
        val pkg = input.pkg
        val standbyForeground = input.awake && !input.ownForeground && !pkg.isNullOrEmpty() && standbyVerifier(pkg, input.isTv)
        if (standbyForeground != lastTickStandbyForeground) {
            lastTickStandbyForeground = standbyForeground
            onStandbyChanged(standbyForeground)
        }
        if (standbyForeground) {
            val key = pkg.orEmpty()
            if (key != lastLoggedStandbyKey) {
                lastLoggedStandbyKey = key
                bridge?.log("info", "Gate", "识别到黑屏待机前台 pkg=$key，暂停时长扣减与锁屏")
            }
        } else if (lastLoggedStandbyKey.isNotEmpty()) {
            lastLoggedStandbyKey = ""
        }
        val effectiveAwake = input.awake && !standbyForeground
        val effectiveInput = if (effectiveAwake == input.awake) input else input.copy(awake = false)
        RuntimeRecentApps.onTick(bridge, effectiveInput)
        val staleWhitelistReason = resolveStaleWhitelistReason(bridge, effectiveInput)
        val staleWhitelistOverride = staleWhitelistReason != RuntimeWhitelistVerifier.StaleReason.NONE
        lastTickStaleWhitelist = staleWhitelistOverride
        if (staleWhitelistOverride) {
            val key = "${pkg.orEmpty()}:${staleWhitelistReason.code}"
            if (key != lastLoggedStaleKey) {
                lastLoggedStaleKey = key
                bridge?.log("warn", "Gate", "白名单前台核验失效 pkg=${pkg.orEmpty()} reason=${staleWhitelistReason.code}，恢复正常计时与管控")
            }
        } else if (lastLoggedStaleKey.isNotEmpty()) {
            lastLoggedStaleKey = ""
        }
        val effectiveWhitelisted = input.whitelistedNow && !staleWhitelistOverride
        val effectiveExempt = input.isExempt && !staleWhitelistOverride
        val effectiveExemptNonSettings = input.isExemptNonSettings && !staleWhitelistOverride
        val dictationGate = RuntimeDictation.needsGateOverlay() && !input.ownForeground && effectiveAwake && input.monitoring
        val rawActive = effectiveAwake && input.monitoring && !input.ownForeground && !effectiveWhitelisted && when {
            pkg == null -> true
            !effectiveExempt -> true
            else -> input.launcherPlaying ||
                (pkg != input.ownPackage && (input.isLauncher || input.isTransient) && input.trafficAssistPlaying)
        }
        val effectiveFree = input.free && !input.settingsBlocked && !input.appRestricted && !dictationGate
        val mobileHome = !input.settingsBlocked && !dictationGate && !staleWhitelistOverride && pkg != null && !input.isTv && input.isLauncher && !input.launcherPlaying
        val exemptNonSettings = !input.settingsBlocked && !dictationGate && pkg != null && effectiveExemptNonSettings
        val protecting = effectiveAwake && input.monitoring && !input.ownForeground &&
            (dictationGate || input.appRestricted || (!effectiveWhitelisted && !mobileHome && !exemptNonSettings))
        val gateReason = when {
            input.settingsBlocked -> "settings"
            input.appRestricted -> "app_restricted"
            dictationGate -> "dictation"
            else -> input.reason
        }
        val feedbackVisible = !input.free && input.hasGate && input.pendingFeedback &&
            !effectiveWhitelisted && !mobileHome && !exemptNonSettings
        val feedbackHoldingLearning = !input.free && input.ownForeground && input.pendingFeedback
        val gateExpectedNow = if (standbyForeground || !effectiveAwake || !input.monitoring) {
            false
        } else {
            input.settingsBlocked || input.appRestricted || dictationGate ||
                feedbackVisible || feedbackHoldingLearning ||
                (!input.free && !effectiveWhitelisted && !mobileHome && !exemptNonSettings && gateReason.isNotEmpty())
        }
        val canPauseOnNoMedia = isPauseWhenNotPlayingEnabled(bridge) &&
            rawActive &&
            !input.free &&
            !input.appRestricted &&
            !input.settingsBlocked &&
            !dictationGate &&
            !feedbackVisible &&
            input.reason.isEmpty()
        val pausedByNoMedia = if (canPauseOnNoMedia) {
            !isMediaRecentlyPlaying(nowMs)
        } else {
            if (!effectiveAwake || input.ownForeground) lastMediaPlayingAtMs = -1L
            false
        }
        if (pausedByNoMedia) {
            val key = pkg.orEmpty().ifEmpty { "unknown" }
            if (key != lastMediaPauseLogPkg) {
                lastMediaPauseLogPkg = key
                bridge?.log("info", "Gate", "未检测到影音播放 pkg=$key，暂停时长扣减")
            }
        } else if (lastMediaPauseLogPkg.isNotEmpty()) {
            lastMediaPauseLogPkg = ""
        }
        RuntimeAppDailyLimits.onTick(bridge, effectiveInput, pausedByNoMedia = pausedByNoMedia)
        val active = rawActive && !pausedByNoMedia
        val wasUsing = active && !input.free && !input.settingsBlocked && !input.appRestricted && !dictationGate && input.reason.isEmpty() && !feedbackVisible
        val shouldHideGate = if (overlayAdminActive && input.hasGate && effectiveAwake && !input.free) {
            false
        } else {
            !effectiveAwake || !input.monitoring || mobileHome ||
                (!input.settingsBlocked && !input.appRestricted && !dictationGate &&
                    (input.ownForeground || effectiveWhitelisted || (input.reason.isEmpty() && !feedbackVisible) || exemptNonSettings))
        }
        if (RuntimeRemoteRelay.hasActiveParents()) {
            val sig = "$effectiveAwake:$effectiveFree:${input.hasGate}:$gateReason:${pkg.orEmpty()}"
            if (sig != lastRemoteStateSig) {
                lastRemoteStateSig = sig
                RuntimeRemoteRelay.notifyStateChanged("gate")
            }
        } else if (lastRemoteStateSig.isNotEmpty()) {
            lastRemoteStateSig = ""
        }
        return GateTickDecision(
            active = active,
            effectiveFree = effectiveFree,
            mobileHome = mobileHome,
            protecting = protecting,
            gateReason = gateReason,
            gateExpectedNow = gateExpectedNow,
            wasUsing = wasUsing,
            shouldHideGate = shouldHideGate
        )
    }

    private fun resolveStaleWhitelistReason(bridge: HostBridge?, input: GateTickInput): RuntimeWhitelistVerifier.StaleReason {
        val pkg = input.pkg
        if (!input.whitelistedNow || !input.awake || !input.monitoring || input.ownForeground ||
            pkg.isNullOrEmpty() || pkg == input.ownPackage || input.isTransient || input.settingsBlocked
        ) {
            return RuntimeWhitelistVerifier.StaleReason.NONE
        }
        if (stickyWhitelistPausedProvider()) {
            return RuntimeWhitelistVerifier.StaleReason.STICKY_PAUSED_HOST_FALLBACK
        }
        val whitelist = buildSet {
            add(pkg)
            if (bridge != null) addAll(RuntimeWhitelistVerifier.parseWatchWhitelist(bridge.configJson()))
        }
        return staleWhitelistVerifier(pkg, input.isTv, whitelist)
    }

    override fun shouldShowCountdown(input: CountdownInput): Boolean {
        val effectivePkgExempt = input.pkgExempt && !lastTickStaleWhitelist
        val baseShow = input.showCountdown && input.canOverlay && input.awake && !lastTickStandbyForeground && input.monitoring &&
            !input.ownForeground && !input.settingsBlocked && !effectivePkgExempt &&
            (input.active || input.recentlyActive) && !input.free && !input.dailyGoalDone &&
            input.reasonEmpty && !input.hasOverride && input.secondsLeft > 0L && !input.hasGate
        if (!baseShow) return false
        refreshConfigCache(bridgeProvider())
        val prefs = cachedCountdownPrefs
        if (!RuntimeCountdownOverlay.shouldShowForRemainingSeconds(input.secondsLeft, prefs.showLastMinutes)) {
            return false
        }
        RuntimeCountdownOverlay.scheduleSyncOnGateService(gateServiceProvider(), prefs.opacityPercent)
        return true
    }
}
