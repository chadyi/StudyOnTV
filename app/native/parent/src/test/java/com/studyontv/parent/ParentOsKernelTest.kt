package com.studyontv.parent

import android.app.Activity
import android.content.Context
import android.os.Bundle
import com.studyontv.parent.host.ParentActivityDelegate
import com.studyontv.parent.host.ParentBootloaderControl
import com.studyontv.parent.host.ParentHostBridge
import com.studyontv.parent.host.ParentHostContract
import com.studyontv.parent.host.ParentHostEnv
import com.studyontv.parent.host.ParentOsKernel
import com.studyontv.parent.host.ParentRuntimeModule
import com.studyontv.parent.runtime.ParentConsoleDelegate
import com.studyontv.parent.runtime.ParentRuntimeEntryImpl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ParentOsKernelTest {

    @Test
    fun parentHostApiSupportsOpenUpperBoundAndVerifiesSignedApk() {
        assertTrue(ParentRuntimeVerify.isHostApiCompatible(hostApi = 2, minHostApi = 2, maxHostApi = 2))
        assertTrue(ParentRuntimeVerify.isHostApiCompatible(hostApi = 2, minHostApi = 2, maxHostApi = 0))
        assertTrue(ParentRuntimeVerify.isHostApiCompatible(hostApi = 5, minHostApi = 2, maxHostApi = 0))
        assertFalse(ParentRuntimeVerify.isHostApiCompatible(hostApi = 1, minHostApi = 2, maxHostApi = 0))
        assertFalse(ParentRuntimeVerify.isHostApiCompatible(hostApi = 2, minHostApi = 0, maxHostApi = 0))
        assertEquals(2 to 0, ParentRuntimeVerify.parseHostApiRange("notes [hostApi=2-0]"))
        assertNull(ParentRuntimeVerify.parseHostApiRange("notes [hostApi=2-1]"))

        val workDir = File.createTempFile("sotv-parent-os-sig", "").apply { delete(); mkdirs() }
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
            val ks = File(workDir, "pos.jks")
            runTool(
                jdkTool("keytool"), "-genkeypair", "-v",
                "-keystore", ks.absolutePath, "-storepass", "changeit",
                "-alias", "pos", "-keypass", "changeit",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                "-dname", "CN=StudyOnTVParentOsTest,OU=QA,O=StudyOnTV,L=SH,ST=SH,C=CN"
            )
            val certSha = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).let { store ->
                ks.inputStream().use { store.load(it, "changeit".toCharArray()) }
                ParentRuntimeVerify.sha256Hex(store.getCertificate("pos").encoded)
            }
            val signedApk = File(workDir, "parent-os.apk")
            ZipOutputStream(signedApk.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write("dex\n035\u0000parent-os-body".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry(ParentRuntimeVerify.MANIFEST_ENTRY))
                zos.write("""{"runtimeVersion":"2.0.0","runtimeCode":20,"minHostApi":2,"maxHostApi":0}""".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("assets/parent-web/index.html"))
                zos.write("<h1>ok</h1>".toByteArray())
                zos.closeEntry()
            }
            runTool(
                jdkTool("jarsigner"), "-keystore", ks.absolutePath,
                "-storepass", "changeit", "-keypass", "changeit",
                "-digestalg", "SHA-256", "-sigalg", "SHA256withRSA",
                signedApk.absolutePath, "pos"
            )

            assertNotNull(ParentRuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 2))
            assertNotNull(ParentRuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 4))
            assertNull(ParentRuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 1))
            assertNull(ParentRuntimeVerify.verifySignedRuntimeApk(signedApk, setOf("f".repeat(64)), hostApi = 2))

            val unpackDir = File(workDir, "unpacked")
            ParentRuntimeVerify.unpackAssets(signedApk, unpackDir)
            assertEquals("<h1>ok</h1>", File(unpackDir, "parent-web/index.html").readText())
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun parentRuntimeDelegatesHomeConsoleAndProxySlotsAndShellIsolatesCrashes() {
        val dummyActivity = Activity()
        val fakeKernel = object : ParentOsKernel {
            override val appContext: Context = dummyActivity
            override val env = ParentHostEnv("0.7.6", 85, localOnly = false, debug = true)
            override val bridge = object : ParentHostBridge {
                override val env = ParentHostEnv("0.7.6", 85, localOnly = false, debug = true)
                override fun log(level: String, tag: String, message: String) {}
            }
            override val bootloader = object : ParentBootloaderControl {
                override fun statusJson(): String = """{"source":"builtin"}"""
                override fun activeAssetsDir(): File? = null
                override fun installPackage(apkFile: File, expectedSha256: String, source: String, applyMode: String): String =
                    """{"ok":true}"""
                override fun rollbackToBuiltin(): String = """{"source":"builtin"}"""
                override fun requestProcessRestart(reason: String): Boolean = true
                override fun capabilities(): Set<String> = ParentOsKernelImpl.CAPABILITIES
            }
            override fun hostResId(type: String, name: String): Int = 0
            override fun fileProviderAuthority(): String = "com.studyontv.parent.apk"
            override fun componentClass(slot: String): Class<*>? = null
            override fun openProxyActivity(slot: String, extras: Bundle, flags: Int): Boolean = true
            override fun log(level: String, tag: String, message: String) {}
        }

        val entry = ParentRuntimeEntryImpl()
        entry.onKernelAttach(fakeKernel)
        assertNotNull(entry.createActivityDelegate("home", dummyActivity))
        assertNotNull(entry.createActivityDelegate("console", dummyActivity))
        assertNotNull(entry.createActivityDelegate("proxy:runtime_info", dummyActivity))
        assertNull(entry.createActivityDelegate("proxy:unknown", dummyActivity))
        entry.onKernelDetach()
        assertNull(entry.createActivityDelegate("console", dummyActivity))

        // Shell 在热更委托构造或 onCreate 抛错时必须安全脱钩返回 false，由宿主回退内置页面
        val crashingMod = object : ParentRuntimeModule by entry {
            override val runtimeVersion = "9.9.9"
            override val runtimeCode = 99
            override fun hostApiVersion() = ParentHostContract.HOST_API_VERSION
            override fun createActivityDelegate(slot: String, activity: Activity): ParentActivityDelegate =
                object : ParentActivityDelegate {
                    override fun onCreate(savedInstanceState: Bundle?) {
                        error("simulated parent delegate onCreate crash")
                    }
                }
        }
        try {
            ParentRuntimeManager.overrideForTest(crashingMod)
            val shell = ParentActivityShell("console", dummyActivity)
            assertFalse(shell.attach(null))
            assertFalse(shell.isActive)
        } finally {
            ParentRuntimeManager.overrideForTest(null)
        }
    }

    @Test
    fun parentConsoleDelegateMimeResolutionUrlBuildingAndProviderSecurityInvariants() {
        // 文件选择器 MIME：仅纯媒体类型才收窄，文档/JSON 一律回退 */* 防国产 ROM 变灰
        assertEquals("image/*", ParentConsoleDelegate.resolveFileChooserMimeType(arrayOf("image/png", ".jpg")))
        assertEquals("audio/*", ParentConsoleDelegate.resolveFileChooserMimeType(arrayOf("audio/mpeg", ".wav")))
        assertEquals("video/*", ParentConsoleDelegate.resolveFileChooserMimeType(arrayOf("video/mp4")))
        assertEquals("*/*", ParentConsoleDelegate.resolveFileChooserMimeType(arrayOf(".json", ".docx", ".pdf")))
        assertEquals("*/*", ParentConsoleDelegate.resolveFileChooserMimeType(arrayOf("application/json")))
        assertEquals("*/*", ParentConsoleDelegate.resolveFileChooserMimeType(null))

        assertEquals("http://192.168.1.10:8099", ParentConsoleDelegate.buildBaseUrl("http", "192.168.1.10", 8099))
        assertEquals("http://192.168.1.10", ParentConsoleDelegate.buildBaseUrl("http", "192.168.1.10", 80))
        assertEquals("https://tv.example.com", ParentConsoleDelegate.buildBaseUrl("https", "tv.example.com", 443))
        assertEquals("https://tv.example.com:8443", ParentConsoleDelegate.buildBaseUrl("https", "tv.example.com", 8443))

        assertTrue(ParentApkProvider.isSafeExportFileName("wrongbook.pdf"))
        assertTrue(ParentApkProvider.isSafeExportFileName("export.csv"))
        assertTrue(ParentApkProvider.isSafeExportFileName("audio.m4a"))
        assertEquals("application/pdf", ParentApkProvider.exportMimeType("wrongbook.pdf"))
        assertEquals("audio/mp4", ParentApkProvider.exportMimeType("audio.m4a"))
        assertFalse(ParentApkProvider.isSafeExportFileName("../wrongbook.pdf"))
        assertFalse(ParentApkProvider.isSafeExportFileName("payload.sh"))
        assertFalse(ParentApkProvider.isSafeExportFileName("install.apk"))
    }
}
