package com.studyontv.parent

import com.studyontv.parent.host.ParentBrandGuideData
import com.studyontv.parent.host.ParentHostContract
import com.studyontv.parent.host.ParentHostWebSocketListener
import com.studyontv.parent.host.ParentInstallParseData
import com.studyontv.parent.host.ParentRuntimeModule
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

class ParentRuntimeTest {

    @Test
    fun verifyManifestParsingDualSourceMergeAndUnsignedRejection() {
        val manifestJson = """
            {
              "runtimeVersion": "1.0.1",
              "runtimeCode": 2,
              "minHostApi": 1,
              "maxHostApi": 1,
              "notes": "补充品牌 ADB 指引",
              "apk": {
                "url": "https://raw.githubusercontent.com/chadyi/StudyOnTV/abc123/StudyOnTV-ParentRuntime-v1.0.1.apk",
                "sha256": "ABCDEF01",
                "pgyerAppKey": "parent_rt_key_1"
              }
            }
        """.trimIndent()
        val gh = ParentRuntimeVerify.parseManifestJson(manifestJson, "GitHub")!!
        assertEquals("1.0.1", gh.version)
        assertEquals(2, gh.code)
        assertEquals("abcdef01", gh.sha256)
        assertEquals("parent_rt_key_1", gh.pgyerAppKey)

        val pgyer = ParentRuntimeVerify.RuntimeRelease(
            version = "1.0.1",
            code = 2,
            minHostApi = 1,
            maxHostApi = 1,
            notes = "补充品牌 ADB 指引\n[hostApi=1-1] [runtimeCode=2]",
            downloadUrls = listOf("蒲公英内核" to "https://www.pgyer.com/app/installUpdate/parent_rt_2"),
            pgyerAppKey = "parent_rt_key_1",
            source = "蒲公英内核"
        )
        val merged = ParentRuntimeVerify.mergeDualSourceReleases(pgyer, gh, hostApi = 1, currentCode = 1)
        assertNotNull(merged)
        assertEquals("补充品牌 ADB 指引", merged!!.notes)
        assertEquals(
            listOf(
                "https://www.pgyer.com/app/installUpdate/parent_rt_2",
                "https://api.pgyer.com/app/installUpdate/parent_rt_2",
                "https://raw.githubusercontent.com/chadyi/StudyOnTV/abc123/StudyOnTV-ParentRuntime-v1.0.1.apk"
            ),
            merged.downloadUrls.map { it.second }
        )
        assertNull(ParentRuntimeVerify.mergeDualSourceReleases(pgyer, gh, hostApi = 2, currentCode = 1))
        assertNull(ParentRuntimeVerify.mergeDualSourceReleases(pgyer, gh, hostApi = 1, currentCode = 2))

        assertTrue(ParentRuntimeVerify.shouldAutoApplyRuntime(false, merged, emptySet(), 1))
        assertFalse(ParentRuntimeVerify.shouldAutoApplyRuntime(true, merged, emptySet(), 1))
        assertFalse(ParentRuntimeVerify.shouldAutoApplyRuntime(false, merged, setOf(2), 1))

        val unsigned = File.createTempFile("sotv-parent-rt-unsigned", ".apk")
        try {
            ZipOutputStream(unsigned.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write("dex".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry(ParentRuntimeVerify.MANIFEST_ENTRY))
                zos.write("""{"runtimeVersion":"1.0.1","runtimeCode":2,"minHostApi":1,"maxHostApi":1}""".toByteArray())
                zos.closeEntry()
            }
            assertNull(
                ParentRuntimeVerify.verifySignedRuntimeApk(
                    unsigned,
                    setOf(ParentRuntimeVerify.RELEASE_CERT_SHA256),
                    hostApi = 1
                )
            )
        } finally {
            unsigned.delete()
        }
    }

    @Test
    fun deviceUpgradePolicyAndHotSwapFallbackWorkCorrectly() {
        val base = ParentRuntimeEntryImpl()
        // 在线旧设备触发升级提示，离线 / 仅本地版 / 已是最新版不提示
        assertTrue(base.evaluateDeviceUpgrade("0.5.1", "0.7.1", isOnline = true, localOnly = false).shouldSuggestUpgrade)
        assertTrue(base.evaluateDeviceUpgrade("0.6.10", "0.7.1", isOnline = true, localOnly = false).shouldSuggestUpgrade)
        assertFalse(base.evaluateDeviceUpgrade("0.7.1", "0.7.1", isOnline = true, localOnly = false).shouldSuggestUpgrade)
        assertFalse(base.evaluateDeviceUpgrade("0.5.1", "0.7.1", isOnline = false, localOnly = false).shouldSuggestUpgrade)
        assertFalse(base.evaluateDeviceUpgrade("0.5.1", "0.7.1", isOnline = true, localOnly = true).shouldSuggestUpgrade)

        assertTrue(base.shouldTriggerSilentDeviceUpdateCheck("0.5.1", "0.7.1", localOnly = false))
        assertFalse(base.shouldTriggerSilentDeviceUpdateCheck("0.7.1", "0.7.1", localOnly = false))
        assertFalse(base.shouldTriggerSilentDeviceUpdateCheck("0.5.1", "0.7.1", localOnly = true))

        // 热更模块原地接管品牌指引与安装输出解析，异常时自动退回内置实现
        val patched = object : ParentRuntimeModule by base {
            override val runtimeVersion = "9.9.9"
            override val runtimeCode = 99
            override fun hostApiVersion() = ParentHostContract.HOST_API_VERSION
            override fun brandGuides(localeTag: String): List<ParentBrandGuideData> =
                listOf(ParentBrandGuideData("custom", "新品牌", listOf("步骤1")))
            override fun parseInstallOutput(rawOutput: String): ParentInstallParseData =
                if (rawOutput.contains("CUSTOM_OK")) ParentInstallParseData(true, "OK", "自定义成功")
                else base.parseInstallOutput(rawOutput)
        }
        val crashing = object : ParentRuntimeModule by base {
            override val runtimeVersion = "9.9.8"
            override val runtimeCode = 98
            override fun brandGuides(localeTag: String): List<ParentBrandGuideData> = error("simulated crash")
        }
        try {
            assertEquals(7, BrandGuides.ALL.size)
            ParentRuntimeManager.overrideForTest(patched)
            assertEquals(listOf("custom"), BrandGuides.ALL.map { it.id })
            assertTrue(TvProvisioner.parseInstallOutput("CUSTOM_OK").success)

            ParentRuntimeManager.overrideForTest(crashing)
            assertEquals(7, BrandGuides.ALL.size)
        } finally {
            ParentRuntimeManager.overrideForTest(null)
        }
    }

    @Test
    fun parentHostSecurityGuardsRestrictKvPrefixAndLocalOnlyNetwork() {
        assertTrue(ParentHostBridgeImpl.isValidRuntimeKvKey("rt_remote_relay"))
        assertFalse(ParentHostBridgeImpl.isValidRuntimeKvKey("devices_v1"))
        assertFalse(ParentHostBridgeImpl.isValidRuntimeKvKey("rt_"))
        assertFalse(ParentHostBridgeImpl.isValidRuntimeKvKey("rt_bad/key"))

        assertTrue(ParentRuntimeNet.isLocalUrl("http://192.168.1.88:8099/api/state"))
        assertTrue(ParentRuntimeNet.isLocalUrl("ws://10.0.0.5:8099/ws"))
        assertFalse(ParentRuntimeNet.isLocalUrl("https://example.com/api"))
        assertFalse(ParentRuntimeNet.isLocalUrl("wss://relay.example.com/ws"))

        val blockedHttp = ParentRuntimeNet.httpRequest("""{"url":"https://example.com/ping","method":"GET"}""", localOnly = true)
        assertTrue(blockedHttp.contains("\"status\":403"))

        var wsErr = ""
        val ws = ParentRuntimeNet.openWebSocket(
            url = "wss://relay.example.com/ws",
            headersJson = "{}",
            listener = object : ParentHostWebSocketListener {
                override fun onFailure(message: String) { wsErr = message }
            },
            localOnly = true
        )
        assertNull(ws)
        assertTrue(wsErr.contains("仅本地"))
    }
}
