package com.studyontv.tv

import com.studyontv.host.A11yAction
import com.studyontv.host.A11yWindowEvent
import com.studyontv.host.CountdownInput
import com.studyontv.host.GateTickInput
import com.studyontv.runtime.RuntimeEntryImpl
import com.studyontv.runtime.RuntimeStandbyGuard
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #255 回归测试：创维 / 酷开等电视按电源键进入黑屏假待机（`com.tianci.system / WakeLockActivity`）时，
 * 门卫必须暂停扣减可使用时长、隐藏锁屏与倒计时角标，并推进多孩会话 epoch，但不得误伤正常视频播放。
 */
class RuntimeStandbyGuardTest {

    private fun tick(
        pkg: String?,
        isTv: Boolean = true,
        awake: Boolean = true,
        reason: String = "",
        hasGate: Boolean = false
    ) = GateTickInput(
        awake = awake,
        monitoring = true,
        ownForeground = false,
        isTv = isTv,
        pkg = pkg,
        ownPackage = "com.studyontv.tv",
        whitelistedNow = false,
        isExempt = false,
        isExemptNonSettings = false,
        isLauncher = false,
        launcherPlaying = false,
        isTransient = false,
        trafficAssistPlaying = false,
        free = false,
        settingsBlocked = false,
        appRestricted = false,
        reason = reason,
        pendingFeedback = false,
        practiceMode = false,
        hasGate = hasGate
    )

    @Test
    fun detectsSkyworthFakeStandbyAndAodWithoutAffectingVideoPlayback() {
        assertTrue(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.tianci.system",
                className = "com.tianci.uiservice.WakeLockActivity",
                isTv = true,
                audioActive = true
            )
        )
        assertTrue(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.tianci.system",
                className = "com.tianci.uiservice.TrueStandbyLockActivity",
                isTv = true,
                audioActive = false
            )
        )
        assertTrue(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.tianci.system",
                className = null,
                isTv = true,
                audioActive = false
            )
        )
        assertTrue(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.tianci.ad",
                className = "com.tianci.ad.PowerOffActivity",
                isTv = true,
                audioActive = true
            )
        )
        assertTrue(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.miui.aod",
                className = null,
                isTv = false,
                audioActive = false
            )
        )
        assertTrue(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.tcl.shutdowndialog",
                className = "com.tcl.shutdowndialog.ShutDownDialog",
                isTv = true,
                audioActive = false
            )
        )
        // 正常视频与酷开影视点播绝不被误判为待机
        assertFalse(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.ktcp.video",
                className = "com.ktcp.video.activity.PlayerActivity",
                isTv = true,
                audioActive = false
            )
        )
        assertFalse(
            RuntimeStandbyGuard.isStandbyForeground(
                pkg = "com.tianci.movieplatform",
                className = "com.ccos.cooui.detail.DetailVideoActivity",
                isTv = true,
                audioActive = false
            )
        )
        assertFalse(RuntimeStandbyGuard.needsAudioCheck("com.ktcp.video", null, isTv = true))
        assertTrue(RuntimeStandbyGuard.needsAudioCheck("com.tianci.system", null, isTv = true))
    }

    @Test
    fun muteDialogRemainsTransientWhileStandbyPausesQuotaAndAdvancesSession() {
        val entry = RuntimeEntryImpl()
        assertTrue(entry.accessControl.isTransientClassName("com.tianci.uiservice.MuteDialog"))

        val beforeToken = entry.extraStateJson()
        // 正常看腾讯视频：正常消耗额度
        val playing = entry.gate.evaluateTick(tick("com.ktcp.video"))
        assertTrue(playing.active)
        assertTrue(playing.wasUsing)

        // 电视进入创维黑屏待机：收到 WakeLockActivity 窗口事件
        val action = entry.accessibility.decideWindowEvent(
            A11yWindowEvent(
                isWindowsChanged = false,
                isWindowStateChanged = true,
                isTv = true,
                hasLearningActivity = false,
                hasResumedActivity = false,
                hasGate = false,
                nowElapsedMs = 1_000L,
                lastWindowsCheckAt = 0L,
                pkg = "com.tianci.system",
                className = "com.tianci.uiservice.WakeLockActivity",
                isInputMethod = false,
                selfPackage = "com.studyontv.tv",
                texts = emptyList(),
                selfLabels = emptySet()
            )
        )
        assertEquals(A11yAction.UPDATE_FOREGROUND, action)

        // 黑屏待机期间：停止计时、停止锁屏拦截、收起已弹出的锁屏与倒计时角标，并刷新多孩会话令牌
        val standby = entry.gate.evaluateTick(tick("com.tianci.system", reason = "timeup", hasGate = true))
        assertFalse(standby.active)
        assertFalse(standby.wasUsing)
        assertFalse(standby.protecting)
        assertFalse(standby.gateExpectedNow)
        assertTrue(standby.shouldHideGate)
        assertNotEquals(beforeToken, entry.extraStateJson())

        val countdownShown = entry.gate.shouldShowCountdown(
            CountdownInput(
                showCountdown = true,
                canOverlay = true,
                awake = true,
                monitoring = true,
                ownForeground = false,
                settingsBlocked = false,
                pkgExempt = false,
                active = false,
                recentlyActive = true,
                free = false,
                dailyGoalDone = false,
                reasonEmpty = true,
                hasOverride = false,
                secondsLeft = 300L,
                hasGate = false
            )
        )
        assertFalse(countdownShown)

        // 重新开机回到视频应用后立即恢复计时
        val resumed = entry.gate.evaluateTick(tick("com.ktcp.video"))
        assertTrue(resumed.active)
        assertTrue(resumed.wasUsing)
    }
}
