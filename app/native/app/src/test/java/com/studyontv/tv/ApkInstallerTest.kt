package com.studyontv.tv

import android.view.Gravity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkInstallerTest {

    @Test
    fun validateDownloadedSizeDetectsEmptyAndTruncatedDownloads() {
        assertNotNull(ApkInstaller.validateDownloadedSize(done = 0L, contentLength = -1L))
        assertNotNull(ApkInstaller.validateDownloadedSize(done = 0L, contentLength = 1000L))
        val truncated = ApkInstaller.validateDownloadedSize(done = 500L, contentLength = 1000L)
        assertNotNull(truncated)
        assertTrue(truncated!!.contains("下载不完整"))

        assertNull(ApkInstaller.validateDownloadedSize(done = 1000L, contentLength = 1000L))
        assertNull(ApkInstaller.validateDownloadedSize(done = 2048L, contentLength = -1L))
    }

    @Test
    fun checkLocalOnlyBlockedGuardsInstallAndDownload() {
        val blocked = ApkInstaller.checkLocalOnlyBlocked(localOnly = true)
        assertNotNull(blocked)
        assertTrue(blocked!!.contains("EU Local-Only"))
        assertNull(ApkInstaller.checkLocalOnlyBlocked(localOnly = false))
    }

    @Test
    fun signatureVerdictAcceptsMatchingCertsAndRejectsDifferentOnes() {
        assertNull(ApkInstaller.signatureVerdict(setOf("aa"), setOf("aa")))
        // 证书轮换：历史证书之一命中即可
        assertNull(ApkInstaller.signatureVerdict(setOf("new", "old"), setOf("old")))

        val rejected = ApkInstaller.signatureVerdict(setOf("aa"), setOf("bb"))
        assertNotNull(rejected)
        assertTrue(rejected!!.contains("签名"))
    }

    @Test
    fun signatureVerdictDefersToSystemInstallerWhenCertsAreUnreadable() {
        // 部分电视 ROM 对 APK 归档读不到证书；此时不能提前拒绝，交给系统安装器做最终校验
        assertNull(ApkInstaller.signatureVerdict(setOf("aa"), emptySet()))
        assertNull(ApkInstaller.signatureVerdict(emptySet(), setOf("aa")))
        assertNull(ApkInstaller.signatureVerdict(emptySet(), emptySet()))
    }

    @Test
    fun confirmProbeResultUsesSessionOnlyWhenConfirmPageExists() {
        assertFalse(ApkInstaller.confirmProbeResult { false })
        assertTrue(ApkInstaller.confirmProbeResult { true })
        assertFalse(ApkInstaller.confirmProbeResult { throw SecurityException("probe blocked") })
    }

    @Test
    fun installStrategyAvoidsBrokenLegacySessionOnApi21To23WhileKeepingAndroid7To9AndDeviceOwner() {
        // Android 5 / 6（API 21–23）走 externalCacheDir file://，避免老电视 ROM 秒拒 PackageInstaller 会话
        assertEquals(ApkInstaller.InstallStrategy.VIEW_ONLY, ApkInstaller.resolveInstallStrategy(sdk = 21, isDeviceOwner = false))
        assertEquals(ApkInstaller.InstallStrategy.VIEW_ONLY, ApkInstaller.resolveInstallStrategy(sdk = 22, isDeviceOwner = false))
        assertEquals(ApkInstaller.InstallStrategy.VIEW_ONLY, ApkInstaller.resolveInstallStrategy(sdk = 23, isDeviceOwner = false))
        assertFalse(ApkInstaller.usesSessionInstall(21))
        assertFalse(ApkInstaller.usesSessionInstall(22))
        assertFalse(ApkInstaller.usesSessionInstall(23))
        // Device Owner 即使在旧系统仍走会话支持静默安装
        assertEquals(ApkInstaller.InstallStrategy.SESSION_FIRST, ApkInstaller.resolveInstallStrategy(sdk = 22, isDeviceOwner = true))
        assertTrue(ApkInstaller.usesSessionInstall(22, isDeviceOwner = true))
        // Android 7–9（API 24–28）无公共下载目录，私有 provider 授权会随强杀失效，继续优先走会话
        assertEquals(ApkInstaller.InstallStrategy.SESSION_FIRST, ApkInstaller.resolveInstallStrategy(sdk = 24, isDeviceOwner = false))
        assertEquals(ApkInstaller.InstallStrategy.SESSION_FIRST, ApkInstaller.resolveInstallStrategy(sdk = 28, isDeviceOwner = false))
        assertTrue(ApkInstaller.usesSessionInstall(24))
        assertTrue(ApkInstaller.usesSessionInstall(28))
        // Android 10+ 有公共下载目录，仅确认页存在时走会话
        assertEquals(ApkInstaller.InstallStrategy.SESSION_IF_CONFIRM_EXISTS, ApkInstaller.resolveInstallStrategy(sdk = 29, isDeviceOwner = false))
        assertEquals(ApkInstaller.InstallStrategy.SESSION_IF_CONFIRM_EXISTS, ApkInstaller.resolveInstallStrategy(sdk = 34, isDeviceOwner = false))
        assertFalse(ApkInstaller.usesSessionInstall(29))
        assertFalse(ApkInstaller.usesSessionInstall(34))
    }

    @Test
    fun packageMismatchErrorExplainsDebugVsReleaseAndCrossFlavor() {
        assertNull(ApkInstaller.packageMismatchError("com.studyontv.mobile", "com.studyontv.mobile"))
        val debugToRelease = ApkInstaller.packageMismatchError("com.studyontv.mobile.debug", "com.studyontv.mobile")
        assertNotNull(debugToRelease)
        assertTrue(debugToRelease!!.contains("开发调试版"))
        assertTrue(debugToRelease.contains("正式版"))

        val crossFlavor = ApkInstaller.packageMismatchError("com.studyontv.mobile", "com.studyontv.tv")
        assertNotNull(crossFlavor)
        assertTrue(crossFlavor!!.contains("com.studyontv.mobile"))
        assertTrue(crossFlavor.contains("com.studyontv.tv"))
    }

    @Test
    fun countdownOverlayPositionNormalizationAndGravityMapping() {
        assertEquals("top-right", CountdownOverlay.normalizePosition(""))
        assertEquals("top-right", CountdownOverlay.normalizePosition("center"))
        assertEquals("top-left", CountdownOverlay.normalizePosition("top-left"))
        assertEquals("bottom-right", CountdownOverlay.normalizePosition("bottom-right"))
        assertEquals("bottom-left", CountdownOverlay.normalizePosition("bottom-left"))

        assertEquals(Gravity.TOP or Gravity.END, CountdownOverlay.resolveGravity("top-right"))
        assertEquals(Gravity.TOP or Gravity.START, CountdownOverlay.resolveGravity("top-left"))
        assertEquals(Gravity.BOTTOM or Gravity.END, CountdownOverlay.resolveGravity("bottom-right"))
        assertEquals(Gravity.BOTTOM or Gravity.START, CountdownOverlay.resolveGravity("bottom-left"))
    }
}
