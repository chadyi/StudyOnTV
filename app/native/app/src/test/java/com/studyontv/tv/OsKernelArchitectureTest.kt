package com.studyontv.tv

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.studyontv.host.HostBridge
import com.studyontv.host.HostContract
import com.studyontv.host.HostEnv
import com.studyontv.host.OsActivityDelegate
import com.studyontv.host.OsBootloaderControl
import com.studyontv.host.OsKernel
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeModule
import com.studyontv.runtime.RuntimeEntryImpl
import com.studyontv.runtime.RuntimeOsController
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OsKernelArchitectureTest {

    @Test
    fun hostApiSupportsBoundedAndOpenUpperRangesWithRealSignedApk() {
        assertTrue(RuntimeVerify.isHostApiCompatible(hostApi = 6, minHostApi = 6, maxHostApi = 6))
        assertTrue(RuntimeVerify.isHostApiCompatible(hostApi = 6, minHostApi = 5, maxHostApi = 7))
        assertTrue(RuntimeVerify.isHostApiCompatible(hostApi = 6, minHostApi = 6, maxHostApi = 0))
        assertTrue(RuntimeVerify.isHostApiCompatible(hostApi = 9, minHostApi = 6, maxHostApi = 0))
        assertFalse(RuntimeVerify.isHostApiCompatible(hostApi = 5, minHostApi = 6, maxHostApi = 0))
        assertFalse(RuntimeVerify.isHostApiCompatible(hostApi = 6, minHostApi = 0, maxHostApi = 0))
        assertFalse(RuntimeVerify.isHostApiCompatible(hostApi = 6, minHostApi = 7, maxHostApi = 6))
        assertEquals(6 to 0, RuntimeVerify.parseHostApiRange("notes [hostApi=6-0]"))
        assertEquals(6 to 8, RuntimeVerify.parseHostApiRange("notes [hostApi=6-8]"))
        assertNull(RuntimeVerify.parseHostApiRange("notes [hostApi=6-5]"))

        val workDir = File.createTempFile("sotv-os-kernel-sig", "").apply { delete(); mkdirs() }
        try {
            fun jdkTool(name: String): String {
                val bin = File(System.getProperty("java.home"), "bin")
                val exe = File(bin, "$name.exe")
                return if (exe.isFile) exe.absolutePath else File(bin, name).takeIf { it.isFile }?.absolutePath ?: name
            }
            fun runTool(vararg cmd: String) {
                val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
                val out = p.inputStream.bufferedReader().readText()
                assertEquals("tool failed: $out", 0, p.waitFor())
            }
            val ks = File(workDir, "os.jks")
            runTool(
                jdkTool("keytool"), "-genkeypair", "-v",
                "-keystore", ks.absolutePath, "-storepass", "changeit",
                "-alias", "osrt", "-keypass", "changeit",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                "-dname", "CN=StudyOnTVOsTest,OU=QA,O=StudyOnTV,L=SH,ST=SH,C=CN"
            )
            val certSha = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).let { store ->
                ks.inputStream().use { store.load(it, "changeit".toCharArray()) }
                RuntimeVerify.sha256Hex(store.getCertificate("osrt").encoded)
            }
            val signedApk = File(workDir, "runtime-os.apk")
            ZipOutputStream(signedApk.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write("dex\n035\u0000os-runtime-body".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry(RuntimeVerify.MANIFEST_ENTRY))
                zos.write("""{"runtimeVersion":"2.0.0","runtimeCode":40,"minHostApi":6,"maxHostApi":0,"assetsSha256":"abc"}""".toByteArray())
                zos.closeEntry()
            }
            runTool(
                jdkTool("jarsigner"), "-keystore", ks.absolutePath,
                "-storepass", "changeit", "-keypass", "changeit",
                "-digestalg", "SHA-256", "-sigalg", "SHA256withRSA",
                signedApk.absolutePath, "osrt"
            )

            val okV6 = RuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 6)
            assertNotNull(okV6)
            assertEquals("2.0.0", okV6!!.runtimeVersion)
            assertEquals(40, okV6.runtimeCode)
            assertNotNull(RuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 8))
            assertNull(RuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 5))
            assertNull(RuntimeVerify.verifySignedRuntimeApk(signedApk, setOf("0".repeat(64)), hostApi = 6))
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun osDelegateRegistryRoutesHotDelegatesAndIsolatesCrashes() {
        val base = RuntimeEntryImpl()
        val dummyActivity = Activity()
        val hotDelegate = object : OsActivityDelegate {
            override fun onBackPressed(): Boolean = true
        }
        val hot = object : RuntimeModule by base {
            override val runtimeVersion = "9.9.9"
            override val runtimeCode = 99
            override fun hostApiVersion() = HostContract.HOST_API_VERSION
            override fun createActivityDelegate(slot: String, activity: Activity): OsActivityDelegate? =
                if (slot == "main") hotDelegate else null
            override fun onBroadcast(context: Context, slot: String, intent: Intent?): Boolean =
                slot == "boot"
            override fun onGateTickObserve(payloadJson: String): String =
                """{"pauseAudio":true,"countActive":true,"forceOverlay":true}"""
        }
        val crashing = object : RuntimeModule by base {
            override val runtimeVersion = "9.9.8"
            override val runtimeCode = 98
            override fun hostApiVersion() = HostContract.HOST_API_VERSION
            override fun createActivityDelegate(slot: String, activity: Activity): OsActivityDelegate? =
                error("simulated delegate crash")
            override fun onBroadcast(context: Context, slot: String, intent: Intent?): Boolean =
                error("simulated broadcast crash")
            override fun onGateTickObserve(payloadJson: String): String =
                error("simulated tick observe crash")
        }
        try {
            RuntimeManager.overrideForTest(hot)
            assertTrue(OsDelegateRegistry.createActivity("main", dummyActivity) === hotDelegate)
            assertNull(OsDelegateRegistry.createActivity("unknown", dummyActivity))
            assertTrue(OsDelegateRegistry.dispatchBroadcast(dummyActivity, "boot", null))
            assertFalse(OsDelegateRegistry.dispatchBroadcast(dummyActivity, "install_result", null))
            val obs = OsDelegateRegistry.observeGateTick(
                dummyActivity, awake = false, monitoring = true, free = false, isTv = false,
                pkg = "com.story.app", ownForeground = false, ownMultiWindow = false,
                floatingCoexist = false, statusReason = "timeup", hasGate = false
            )
            assertNotNull(obs)
            assertTrue(obs!!.optBoolean("pauseAudio"))
            assertTrue(obs.optBoolean("countActive"))
            assertTrue(obs.optBoolean("forceOverlay"))

            RuntimeManager.overrideForTest(crashing)
            assertNull(OsDelegateRegistry.createActivity("main", dummyActivity))
            assertFalse(OsDelegateRegistry.dispatchBroadcast(dummyActivity, "boot", null))
            assertNull(
                OsDelegateRegistry.observeGateTick(
                    dummyActivity, awake = true, monitoring = true, free = false, isTv = true,
                    pkg = "com.video.app", ownForeground = false, ownMultiWindow = false,
                    floatingCoexist = false, statusReason = "", hasGate = false
                )
            )
        } finally {
            RuntimeManager.overrideForTest(null)
        }
    }

    @Test
    fun runtimeOsControllerEnforcesParentAuthAndExposesBootloaderAndProxyRoutes() {
        var rollbackCalls = 0
        var openedSlot = ""
        val dummyContext = Activity()
        val fakeKernel = object : OsKernel {
            override val appContext: Context = dummyContext
            override val env = HostEnv("tv", "0.7.7", 86, localOnly = false, debug = true)
            override val bridge = object : HostBridge {
                override val env = HostEnv("tv", "0.7.7", 86, localOnly = false, debug = true)
                override fun log(level: String, tag: String, message: String) {}
                override fun configJson(): String = "{}"
                override fun isTv(): Boolean = true
                override fun showGate(reason: String): Boolean = false
                override fun hideGates() {}
                override fun refreshGateNow() {}
            }
            override val bootloader = object : OsBootloaderControl {
                override fun statusJson(): String = """{"source":"hot","code":28}"""
                override fun activeAssetsDir(): File? = null
                override fun installPackage(apkFile: File, expectedSha256: String, source: String, applyMode: String): String =
                    """{"ok":true}"""
                override fun rollbackToBuiltin(): String {
                    rollbackCalls++
                    return """{"source":"builtin"}"""
                }
                override fun requestProcessRestart(reason: String): Boolean = true
                override fun capabilities(): Set<String> = OsKernelImpl.CAPABILITIES
            }
            override fun hostResId(type: String, name: String): Int = 0
            override fun fileProviderAuthority(): String = "com.studyontv.tv.apk"
            override fun componentClass(slot: String): Class<*>? = null
            override fun openProxyActivity(slot: String, extras: Bundle, translucent: Boolean, flags: Int): Boolean {
                openedSlot = slot
                return true
            }
            override fun activeAccessibilityService() = null
            override fun activeGateService() = null
            override fun log(level: String, tag: String, message: String) {}
        }

        val entry = RuntimeEntryImpl()
        try {
            entry.onKernelAttach(fakeKernel)
            // 设备令牌不得访问 OS 内核管理路由
            assertNull(
                entry.handleApi(
                    RuntimeApiRequest("GET", "/api/runtime-ext/os-info", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
                )
            )
            assertNull(
                entry.handleApi(
                    RuntimeApiRequest("POST", "/api/runtime-ext/os-rollback", emptyMap(), "", isParent = false, isDevice = true, isLocal = true)
                )
            )
            assertEquals(0, rollbackCalls)

            // 家长令牌可查询 OS 状态、触发回滚并拉起通用占位页面
            val infoResp = entry.handleApi(
                RuntimeApiRequest("GET", "/api/runtime-ext/os-info", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
            )
            assertNotNull(infoResp)
            assertEquals(200, infoResp!!.statusCode)
            val infoObj = JSONObject(infoResp.jsonBody)
            assertTrue(infoObj.optBoolean("attached"))
            assertEquals(HostContract.HOST_API_VERSION, infoObj.optInt("hostApi"))
            assertEquals("com.studyontv.tv.apk", infoObj.optString("fileProviderAuthority"))

            val openResp = entry.handleApi(
                RuntimeApiRequest("POST", "/api/runtime-ext/os-open-info", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
            )
            assertEquals(200, openResp!!.statusCode)
            assertEquals("proxy:runtime_info", openedSlot)

            val rbResp = entry.handleApi(
                RuntimeApiRequest("POST", "/api/runtime-ext/os-rollback", emptyMap(), "", isParent = true, isDevice = false, isLocal = true)
            )
            assertEquals(200, rbResp!!.statusCode)
            assertEquals(1, rollbackCalls)

            assertNotNull(entry.createActivityDelegate("proxy:runtime_info", dummyContext))
            assertNull(entry.createActivityDelegate("proxy:nonexistent", dummyContext))
        } finally {
            entry.onKernelDetach()
            assertNull(RuntimeOsController.currentKernel())
        }
    }

    @Test
    fun apkProviderAllowsExtendedSafeExportFormatsAndRejectsUnsafeNames() {
        assertTrue(ApkProvider.isSafeExportFileName("report.pdf"))
        assertTrue(ApkProvider.isSafeExportFileName("words.csv"))
        assertTrue(ApkProvider.isSafeExportFileName("sheet.docx"))
        assertTrue(ApkProvider.isSafeExportFileName("dictation.mp3"))
        assertTrue(ApkProvider.isSafeExportFileName("voice.wav"))
        assertEquals("application/pdf", ApkProvider.exportMimeType("report.pdf"))
        assertEquals("text/csv", ApkProvider.exportMimeType("words.csv"))
        assertEquals("audio/mpeg", ApkProvider.exportMimeType("dictation.mp3"))

        assertFalse(ApkProvider.isSafeExportFileName("evil.apk"))
        assertFalse(ApkProvider.isSafeExportFileName("run.sh"))
        assertFalse(ApkProvider.isSafeExportFileName("../report.pdf"))
        assertFalse(ApkProvider.isSafeExportFileName(".hidden.pdf"))
    }
}
