package com.studyontv.runtime

import com.studyontv.host.FullscreenAction
import com.studyontv.host.GatePolicy
import com.studyontv.host.OverlayAlertKind

/**
 * 锁屏展示、手势防切出冷却、重试退避与静音一致性策略，随 runtime-v* 热更生效。
 */
internal class RuntimeGatePolicy : GatePolicy {

    companion object {
        private const val VISIBLE_RETRY_MS = 1_800L
        private const val VISIBILITY_GRACE_MS = 3_200L
        private const val FULLSCREEN_COOLDOWN_MS = 5_000L
        private const val MOBILE_FULLSCREEN_COOLDOWN_MS = 2_000L
        private const val FULLSCREEN_RELAUNCH_MIN_MS = 400L
        private const val MAX_FAILURE_RETRY_MS = 10_000L
    }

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
        if (!preferFullscreen || !shouldShow) return FullscreenAction.USE_OVERLAY
        if (fullscreenConfirmed) {
            val relaunchReady = lastFullscreenAt <= 0L || now - lastFullscreenAt >= FULLSCREEN_RELAUNCH_MIN_MS
            return if (relaunchReady) FullscreenAction.LAUNCH_FULLSCREEN else FullscreenAction.WAIT_COOLDOWN
        }
        val gateReady = lastGateAt <= 0L || now - lastGateAt > VISIBLE_RETRY_MS
        val fullscreenReady = lastFullscreenAt <= 0L || now - lastFullscreenAt > cooldownMs
        return if (gateReady && fullscreenReady) FullscreenAction.LAUNCH_FULLSCREEN else FullscreenAction.WAIT_COOLDOWN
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
        forced || (overlayProbeOnly && hadAudioAtPause)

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
}
