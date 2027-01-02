package com.studyontv.tv

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.media.ExifInterface
import android.os.Bundle
import com.studyontv.host.GateTickInput
import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.OsBootloaderControl
import com.studyontv.host.OsKernel
import com.studyontv.runtime.RuntimeEntryImpl
import com.studyontv.runtime.RuntimePhotoInput
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RuntimePhotoInputTest {

    private fun makeTick(
        pkg: String?,
        ownForeground: Boolean = false,
        isLauncher: Boolean = false,
        isTransient: Boolean = false,
        hasGate: Boolean = false
    ): GateTickInput = GateTickInput(
        awake = true,
        monitoring = true,
        ownForeground = ownForeground,
        isTv = false,
        pkg = pkg,
        ownPackage = "com.studyontv.mobile",
        whitelistedNow = false,
        isExempt = false,
        isExemptNonSettings = false,
        isLauncher = isLauncher,
        launcherPlaying = false,
        isTransient = isTransient,
        trafficAssistPlaying = false,
        free = false,
        settingsBlocked = false,
        appRestricted = false,
        reason = "timeup",
        pendingFeedback = false,
        practiceMode = false,
        hasGate = hasGate
    )

    private fun makeKernel(
        isTv: Boolean = false,
        openSucceeds: Boolean = true,
        onHideGates: () -> Unit = {},
        onRefreshGate: () -> Unit = {},
        onOpenProxy: (String, Boolean, Int) -> Unit = { _, _, _ -> }
    ): OsKernel {
        val env = HostEnv(if (isTv) "tv" else "mobile", "0.7.10", 89, localOnly = false, debug = true)
        val bridge = object : HostBridge {
            override val env: HostEnv = env
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = "{}"
            override fun isTv(): Boolean = isTv
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() = onHideGates()
            override fun refreshGateNow() = onRefreshGate()
        }
        return object : OsKernel {
            override val appContext: Context = ContextWrapper(null)
            override val env: HostEnv = env
            override val bridge: HostBridge = bridge
            override val bootloader = object : OsBootloaderControl {
                override fun statusJson(): String = "{}"
                override fun activeAssetsDir(): File? = null
                override fun installPackage(apkFile: File, expectedSha256: String, source: String, applyMode: String): String = """{"ok":true}"""
                override fun rollbackToBuiltin(): String = """{"ok":true}"""
                override fun requestProcessRestart(reason: String): Boolean = true
                override fun capabilities(): Set<String> = OsKernelImpl.CAPABILITIES
            }
            override fun hostResId(type: String, name: String): Int = 0
            override fun fileProviderAuthority(): String = "com.studyontv.mobile.apk"
            override fun componentClass(slot: String): Class<*>? = null
            override fun openProxyActivity(slot: String, extras: Bundle, translucent: Boolean, flags: Int): Boolean {
                onOpenProxy(slot, translucent, flags)
                return openSucceeds
            }
            override fun activeAccessibilityService() = null
            override fun activeGateService() = null
            override fun log(level: String, tag: String, message: String) {}
        }
    }

    @Test
    fun overlayPhotoCaptureAllowsCameraAndBlocksEscapeToEntertainmentApp() {
        var hideCount = 0
        var openedSlot = ""
        var openedTranslucent = false
        var openedFlags = 0
        val kernel = makeKernel(
            isTv = false,
            onHideGates = { hideCount++ },
            onOpenProxy = { slot, translucent, flags ->
                openedSlot = slot
                openedTranslucent = translucent
                openedFlags = flags
            }
        )
        val entry = RuntimeEntryImpl()
        try {
            entry.onKernelAttach(kernel)
            entry.onStart(kernel.bridge)

            val resp = JSONObject(entry.handleBridge("openPhotoInput", """{"overlay":true}""")!!)
            assertTrue(resp.getBoolean("ok"))
            assertTrue(resp.getBoolean("handled"))
            val reqId = resp.getString("requestId")
            assertTrue(reqId.isNotEmpty())
            assertEquals(1, hideCount)
            assertEquals(RuntimePhotoInput.SLOT, openedSlot)
            assertTrue(openedTranslucent)
            assertTrue((openedFlags and Intent.FLAG_ACTIVITY_MULTIPLE_TASK) != 0)
            assertTrue((openedFlags and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS) != 0)

            // 1. 拉起相机的极短过渡期：底层抖音短暂可见时不误扣时、不抢弹锁屏
            val transitionTick = entry.gate.evaluateTick(makeTick("com.ss.android.ugc.aweme"))
            assertTrue(transitionTick.shouldHideGate)
            assertFalse(transitionTick.protecting)
            assertFalse(transitionTick.wasUsing)

            // 2. 系统相机在前台：持续收起锁屏且不计使用时长
            val cameraTick = entry.gate.evaluateTick(makeTick("com.android.camera"))
            assertTrue(cameraTick.shouldHideGate)
            assertFalse(cameraTick.protecting)
            assertFalse(cameraTick.wasUsing)

            // 3. 孩子从相机切去抖音试图逃逸：立刻撤销拍照放行并当拍恢复锁屏保护
            val escapeTick = entry.gate.evaluateTick(makeTick("com.ss.android.ugc.aweme"))
            assertFalse(escapeTick.shouldHideGate)
            assertTrue(escapeTick.protecting)
            assertTrue(escapeTick.gateExpectedNow)

            // 4. 结果一次性消费不变量
            RuntimePhotoInput.complete(reqId, accepted = true, dataUrl = "data:image/jpeg;base64,abc", error = "", nowMs = 1_000L)
            val first = JSONObject(entry.handleBridge("takePhotoInputResult", reqId)!!)
            assertTrue(first.getBoolean("ready"))
            assertTrue(first.getBoolean("accepted"))
            assertEquals("data:image/jpeg;base64,abc", first.getString("dataUrl"))
            val second = JSONObject(entry.handleBridge("takePhotoInputResult", reqId)!!)
            assertFalse(second.getBoolean("ready"))
            assertFalse(second.getBoolean("pending"))
        } finally {
            entry.onStop()
            entry.onKernelDetach()
        }
    }

    @Test
    fun failedProxyLaunchRestoresGateImmediatelyAndTvStaysUnhandled() {
        var refreshCount = 0
        val mobileFailKernel = makeKernel(
            isTv = false,
            openSucceeds = false,
            onRefreshGate = { refreshCount++ }
        )
        val entry = RuntimeEntryImpl()
        try {
            entry.onKernelAttach(mobileFailKernel)
            entry.onStart(mobileFailKernel.bridge)
            val resp = JSONObject(entry.handleBridge("openPhotoInput", """{"overlay":true}""")!!)
            assertFalse(resp.getBoolean("ok"))
            assertTrue(resp.getBoolean("handled"))
            assertTrue(resp.getString("error").isNotEmpty())
            assertEquals(1, refreshCount)

            // 代理页启动失败后不得残留放行窗口
            val tick = entry.gate.evaluateTick(makeTick("com.ss.android.ugc.aweme"))
            assertTrue(tick.protecting)
            assertFalse(tick.shouldHideGate)
        } finally {
            entry.onStop()
            entry.onKernelDetach()
        }

        val tvKernel = makeKernel(isTv = true)
        val tvEntry = RuntimeEntryImpl()
        try {
            tvEntry.onKernelAttach(tvKernel)
            tvEntry.onStart(tvKernel.bridge)
            val tvResp = JSONObject(tvEntry.handleBridge("openPhotoInput", """{"overlay":true}""")!!)
            assertFalse(tvResp.getBoolean("handled"))
        } finally {
            tvEntry.onStop()
            tvEntry.onKernelDetach()
        }
    }

    @Test
    fun photoPackageAllowlistAndImageScalingExifInvariants() {
        assertTrue(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.huawei.camera", emptySet()))
        assertTrue(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.oplus.camera", emptySet()))
        assertTrue(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.miui.gallery", emptySet()))
        assertFalse(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.lbe.security.miui", emptySet()))
        assertFalse(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.miui.securitycenter", setOf("com.miui.securitycenter")))
        assertTrue(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.custom.oem.cam", setOf("com.custom.oem.cam")))
        assertFalse(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.ss.android.ugc.aweme", emptySet()))
        assertFalse(RuntimePhotoInput.isAllowedCameraOrPickerPackage("com.tencent.tmgp.sgame", emptySet()))

        // 108MP 照片下采样为 2 的幂，防止低内存手机解码 OOM
        assertEquals(4, RuntimePhotoInput.computeDecodeSampleSize(12000, 9000, 1600))
        assertEquals(1, RuntimePhotoInput.computeDecodeSampleSize(1600, 1200, 1600))
        assertEquals(1600 to 1200, RuntimePhotoInput.computeScaledSize(4000, 3000, 1600))
        assertEquals(800 to 1600, RuntimePhotoInput.computeScaledSize(1000, 2000, 1600))
        assertEquals(640 to 480, RuntimePhotoInput.computeScaledSize(640, 480, 1600))

        assertEquals(90, RuntimePhotoInput.exifOrientationToDegrees(ExifInterface.ORIENTATION_ROTATE_90))
        assertEquals(180, RuntimePhotoInput.exifOrientationToDegrees(ExifInterface.ORIENTATION_ROTATE_180))
        assertEquals(270, RuntimePhotoInput.exifOrientationToDegrees(ExifInterface.ORIENTATION_ROTATE_270))
        assertTrue(RuntimePhotoInput.exifOrientationFlipsHorizontally(ExifInterface.ORIENTATION_FLIP_HORIZONTAL))
        assertTrue(RuntimePhotoInput.exifOrientationFlipsVertically(ExifInterface.ORIENTATION_FLIP_VERTICAL))
    }
}
