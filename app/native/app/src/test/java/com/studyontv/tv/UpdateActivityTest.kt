package com.studyontv.tv

import android.content.Intent
import android.content.pm.PackageInstaller
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class UpdateActivityTest {
    private fun sha256Of(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `cached apk matches expected sha256 case-insensitively and preserves file`() {
        val file = File.createTempFile("sotv-update-match", ".apk")
        try {
            val payload = "fake-apk-bytes-v1".toByteArray()
            file.writeBytes(payload)
            val digest = sha256Of(payload)

            assertTrue(UpdateActivity.isCachedApkMatching(file, digest))
            assertTrue(UpdateActivity.isCachedApkMatching(file, digest.uppercase()))
            assertTrue(file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `cached apk mismatch deletes stale file and returns false`() {
        val file = File.createTempFile("sotv-update-mismatch", ".apk")
        try {
            file.writeBytes("stale-apk-v1".toByteArray())
            val expected = sha256Of("new-apk-v2".toByteArray())

            assertFalse(UpdateActivity.isCachedApkMatching(file, expected))
            assertFalse("Stale cached APK must be deleted on SHA-256 mismatch", file.exists())
        } finally {
            file.delete()
        }
    }

    @Test
    fun `blank expected sha256 accepts existing file and rejects missing file`() {
        val file = File.createTempFile("sotv-update-blank", ".apk")
        try {
            file.writeBytes("apk-without-manifest-hash".toByteArray())
            assertTrue(UpdateActivity.isCachedApkMatching(file, ""))
            assertTrue(UpdateActivity.isCachedApkMatching(file, "   "))
            file.delete()
            assertFalse(UpdateActivity.isCachedApkMatching(file, ""))
        } finally {
            file.delete()
        }
    }

    @Test
    fun `session foreground probe recovers from silent failure and dropped confirm without breaking silent install`() {
        val noPopup = 8_000L
        val timeout = 25_000L

        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.SHOW_ERROR,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 400L, installError = "系统限制了应用安装", leftForeground = false,
                hasWindowFocus = true, silentExpected = false, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.HANDED_OFF_TO_RESUME,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 10_000L, installError = "", leftForeground = true,
                hasWindowFocus = false, silentExpected = false, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.WAIT,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 9_000L, installError = "", leftForeground = false,
                hasWindowFocus = false, silentExpected = false, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.WAIT,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 7_999L, installError = "", leftForeground = false,
                hasWindowFocus = true, silentExpected = false, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.FALLBACK_ACTION_VIEW,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 8_000L, installError = "", leftForeground = false,
                hasWindowFocus = true, silentExpected = false, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.FAIL_NO_POPUP,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 8_000L, installError = "", leftForeground = false,
                hasWindowFocus = true, silentExpected = false, fallbackTried = true,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        // Device Owner / Android 12+ 静默安装：8 秒时不提前切 ACTION_VIEW，满 25 秒仍无进展再恢复重试
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.WAIT,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 8_000L, installError = "", leftForeground = false,
                hasWindowFocus = true, silentExpected = true, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
        assertEquals(
            UpdateInstallReceiver.SessionForegroundAction.FAIL_NO_POPUP,
            UpdateInstallReceiver.evaluateSessionForegroundProbe(
                elapsedMs = 25_000L, installError = "", leftForeground = false,
                hasWindowFocus = true, silentExpected = true, fallbackTried = false,
                noPopupMs = noPopup, timeoutMs = timeout
            )
        )
    }

    @Test
    fun `confirm dispatch prefers foreground activity before receiver fallback`() {
        val confirm = Intent()
        val workingHost = object : UpdateInstallReceiver.ForegroundHost {
            override fun launchInstallConfirm(confirm: Intent) = true
            override fun fallbackToViewInstaller() = true
            override fun onSessionInstallError(message: String) = Unit
        }
        val confirmFailedHost = object : UpdateInstallReceiver.ForegroundHost {
            override fun launchInstallConfirm(confirm: Intent) = false
            override fun fallbackToViewInstaller() = true
            override fun onSessionInstallError(message: String) = Unit
        }

        assertEquals(
            UpdateInstallReceiver.ConfirmDispatchResult.FOREGROUND_CONFIRM,
            UpdateInstallReceiver.dispatchConfirmAction(confirm, workingHost, { true }, { true })
        )
        assertEquals(
            UpdateInstallReceiver.ConfirmDispatchResult.BACKGROUND_CONFIRM,
            UpdateInstallReceiver.dispatchConfirmAction(confirm, null, { true }, { true })
        )
        assertEquals(
            UpdateInstallReceiver.ConfirmDispatchResult.FOREGROUND_FALLBACK_VIEW,
            UpdateInstallReceiver.dispatchConfirmAction(confirm, confirmFailedHost, { false }, { true })
        )
        assertEquals(
            UpdateInstallReceiver.ConfirmDispatchResult.BACKGROUND_FALLBACK_VIEW,
            UpdateInstallReceiver.dispatchConfirmAction(null, null, { false }, { true })
        )
        assertEquals(
            UpdateInstallReceiver.ConfirmDispatchResult.FAILED,
            UpdateInstallReceiver.dispatchConfirmAction(null, null, { false }, { false })
        )
    }

    @Test
    fun `stale or abandoned session callbacks are ignored without dropping real failures or success`() {
        assertTrue(
            UpdateInstallReceiver.shouldIgnoreSessionCallback(
                status = PackageInstaller.STATUS_FAILURE_ABORTED,
                callbackSessionId = 42,
                trackedSessionId = -1,
                lastAbandonedSessionId = 42
            )
        )
        assertTrue(
            UpdateInstallReceiver.shouldIgnoreSessionCallback(
                status = PackageInstaller.STATUS_FAILURE_BLOCKED,
                callbackSessionId = 42,
                trackedSessionId = 43,
                lastAbandonedSessionId = -1
            )
        )
        assertFalse(
            UpdateInstallReceiver.shouldIgnoreSessionCallback(
                status = PackageInstaller.STATUS_FAILURE_BLOCKED,
                callbackSessionId = 43,
                trackedSessionId = 43,
                lastAbandonedSessionId = 42
            )
        )
        assertFalse(
            UpdateInstallReceiver.shouldIgnoreSessionCallback(
                status = PackageInstaller.STATUS_FAILURE_ABORTED,
                callbackSessionId = -1,
                trackedSessionId = 43,
                lastAbandonedSessionId = 42
            )
        )
        assertFalse(
            UpdateInstallReceiver.shouldIgnoreSessionCallback(
                status = PackageInstaller.STATUS_SUCCESS,
                callbackSessionId = 42,
                trackedSessionId = -1,
                lastAbandonedSessionId = 42
            )
        )
    }

    @Test
    fun `early session rejection without confirm falls back to ACTION_VIEW without re-prompting real cancels`() {
        // Android 5.1 实机日志：提交 426ms 内未弹窗即返回 INSTALL_FAILED_USER_RESTRICTED，应自动退回 ACTION_VIEW
        assertTrue(
            UpdateInstallReceiver.shouldFallbackToViewOnFailure(
                status = PackageInstaller.STATUS_FAILURE_ABORTED,
                message = "INSTALL_FAILED_USER_RESTRICTED: Failed INSTALL_CANCELED_BY_USER",
                sawPendingUserAction = false,
                elapsedSinceCommitMs = 426L,
                alreadyFellBack = false
            )
        )
        // 未收到确认页且 5 秒内被系统直接中止/拦截，同样自动降级
        assertTrue(
            UpdateInstallReceiver.shouldFallbackToViewOnFailure(
                status = PackageInstaller.STATUS_FAILURE_BLOCKED,
                message = "blocked by oem installer",
                sawPendingUserAction = false,
                elapsedSinceCommitMs = 1_200L,
                alreadyFellBack = false
            )
        )
        // 已经弹过确认页，用户主动点取消，绝不能再二次拉起安装器
        assertFalse(
            UpdateInstallReceiver.shouldFallbackToViewOnFailure(
                status = PackageInstaller.STATUS_FAILURE_ABORTED,
                message = "INSTALL_FAILED_USER_RESTRICTED: Failed INSTALL_CANCELED_BY_USER",
                sawPendingUserAction = true,
                elapsedSinceCommitMs = 426L,
                alreadyFellBack = false
            )
        )
        // 已经回退过一次，防止循环弹窗
        assertFalse(
            UpdateInstallReceiver.shouldFallbackToViewOnFailure(
                status = PackageInstaller.STATUS_FAILURE_ABORTED,
                message = "INSTALL_FAILED_USER_RESTRICTED",
                sawPendingUserAction = false,
                elapsedSinceCommitMs = 300L,
                alreadyFellBack = true
            )
        )
        // 真实冲突/空间不足/损坏包，不误走回退
        assertFalse(
            UpdateInstallReceiver.shouldFallbackToViewOnFailure(
                status = PackageInstaller.STATUS_FAILURE_STORAGE,
                message = "INSTALL_FAILED_INSUFFICIENT_STORAGE",
                sawPendingUserAction = false,
                elapsedSinceCommitMs = 300L,
                alreadyFellBack = false
            )
        )
        assertFalse(
            UpdateInstallReceiver.shouldFallbackToViewOnFailure(
                status = PackageInstaller.STATUS_FAILURE_CONFLICT,
                message = "INSTALL_FAILED_UPDATE_INCOMPATIBLE",
                sawPendingUserAction = false,
                elapsedSinceCommitMs = 300L,
                alreadyFellBack = false
            )
        )
    }
}
