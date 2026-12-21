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

        // 宿主 adbShell 目标仅允许 RFC1918 私网 IP + 1024..65535 端口
        assertTrue(ParentHostBridgeImpl.isAllowedAdbTarget("192.168.1.10", 5555))
        assertTrue(ParentHostBridgeImpl.isAllowedAdbTarget("10.0.0.5", 5555))
        assertTrue(ParentHostBridgeImpl.isAllowedAdbTarget("172.16.0.9", 37001))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("8.8.8.8", 5555))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("127.0.0.1", 5555))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("169.254.169.254", 5555))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("100.64.1.1", 5555))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("tv.example.com", 5555))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("192.168.01.1", 5555))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("192.168.1.10", 80))
        assertFalse(ParentHostBridgeImpl.isAllowedAdbTarget("192.168.1.10", 70000))

        // 局域网请求恒禁重定向 + Header 键值换行注入过滤
        assertFalse(ParentRuntimeNet.shouldFollowRedirects("http://192.168.1.88:8099/api/state", localOnly = false))
        assertTrue(ParentRuntimeNet.shouldFollowRedirects("https://example.com/api", localOnly = false))
        assertFalse(ParentRuntimeNet.shouldFollowRedirects("https://example.com/api", localOnly = true))
        val cleanHdrs = ParentRuntimeNet.sanitizeHeaders(
            org.json.JSONObject()
                .put("X-Good", "ok")
                .put("X-BadVal", "ok\r\nX-Injected: 1")
                .put("Bad:Key", "1")
        )
        assertEquals(listOf("X-Good" to "ok"), cleanHdrs)
    }

    @Test
    fun parentRuntimeVerifyRejectsDuplicateZipEntriesAndHttpDownload() {
        val workDir = File.createTempFile("sotv-parent-sec", "").apply { delete(); mkdirs() }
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
            val ks = File(workDir, "p.jks")
            runTool(
                jdkTool("keytool"), "-genkeypair", "-v",
                "-keystore", ks.absolutePath, "-storepass", "changeit",
                "-alias", "prt", "-keypass", "changeit",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                "-dname", "CN=StudyOnTVParentTest,OU=QA,O=StudyOnTV,L=SH,ST=SH,C=CN"
            )
            val certSha = java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType()).let { store ->
                ks.inputStream().use { store.load(it, "changeit".toCharArray()) }
                ParentRuntimeVerify.sha256Hex(store.getCertificate("prt").encoded)
            }
            val dex = "dex\n035\u0000parent-runtime-bytes".toByteArray()
            val signedApk = File(workDir, "parent-rt.apk")
            ZipOutputStream(signedApk.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex")); zos.write(dex); zos.closeEntry()
                zos.putNextEntry(ZipEntry("claxses.dex")); zos.write(dex); zos.closeEntry()
                zos.putNextEntry(ZipEntry(ParentRuntimeVerify.MANIFEST_ENTRY))
                zos.write("""{"runtimeVersion":"1.0.1","runtimeCode":2,"minHostApi":1,"maxHostApi":1}""".toByteArray())
                zos.closeEntry()
            }
            runTool(
                jdkTool("jarsigner"), "-keystore", ks.absolutePath,
                "-storepass", "changeit", "-keypass", "changeit",
                "-digestalg", "SHA-256", "-sigalg", "SHA256withRSA",
                signedApk.absolutePath, "prt"
            )

            assertNotNull(ParentRuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = 1))
            assertNull(ParentRuntimeVerify.verifySignedRuntimeApk(signedApk, setOf("f".repeat(64)), hostApi = 1))

            // 构造同名重复 classes.dex 条目必须拒收
            val raw = signedApk.readBytes()
            val f = "claxses.dex".toByteArray(Charsets.US_ASCII)
            val t = "classes.dex".toByteArray(Charsets.US_ASCII)
            var idx = 0
            while (idx <= raw.size - f.size) {
                if ((0 until f.size).all { raw[idx + it] == f[it] }) {
                    System.arraycopy(t, 0, raw, idx, t.size)
                    idx += f.size
                } else idx++
            }
            val dupApk = File(workDir, "dup.apk").apply { writeBytes(raw) }
            assertNull(ParentRuntimeVerify.verifySignedRuntimeApk(dupApk, setOf(certSha), hostApi = 1))

            // 非 HTTPS 下载必须拒绝
            var rejectedHttp = false
            try {
                ParentRuntimeVerify.downloadApk("http://127.0.0.1:9/parent-rt.apk", File(workDir, "out.apk"))
            } catch (e: IllegalArgumentException) {
                rejectedHttp = e.message.orEmpty().contains("HTTPS")
            }
            assertTrue(rejectedHttp)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun triggerDeviceUpdateCheckSendsBearerTokenBlocksRedirectsAndStripsWsCrlf() {
        val seen = java.util.Collections.synchronizedList(ArrayList<String>())
        java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val t = Thread {
                repeat(2) { idx ->
                    server.accept().use { sock ->
                        val reader = java.io.BufferedReader(java.io.InputStreamReader(sock.getInputStream()))
                        val sb = StringBuilder()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            sb.append(line).append("\n")
                        }
                        seen.add(sb.toString())
                        val resp = if (idx == 0) {
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}"
                        } else {
                            "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/leaked\r\nContent-Length: 0\r\n\r\n"
                        }
                        sock.getOutputStream().write(resp.toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            }.apply { isDaemon = true; start() }

            assertTrue(ParentRuntimeNet.triggerDeviceUpdateCheck("http://127.0.0.1:$port", "sess_tok_999", localOnly = false))
            assertFalse(ParentRuntimeNet.triggerDeviceUpdateCheck("http://127.0.0.1:$port", "sess_tok_999", localOnly = false))
            assertFalse(ParentRuntimeNet.triggerDeviceUpdateCheck("http://127.0.0.1:$port", "bad\r\nX-Evil: 1", localOnly = false))
            assertFalse(ParentRuntimeNet.triggerDeviceUpdateCheck("http://127.0.0.1:$port", "sess_tok_999", localOnly = true))
            assertFalse(ParentRuntimeNet.triggerDeviceUpdateCheck("http://[invalid", "sess_tok_999", localOnly = false))
            val badUrlRes = org.json.JSONObject(ParentRuntimeNet.httpRequest("""{"url":"http://[invalid","method":"GET"}""", localOnly = false))
            assertFalse(badUrlRes.optBoolean("ok"))
            assertEquals(0, badUrlRes.optInt("status"))

            t.join(3_000)
            assertEquals(2, seen.size)
            assertTrue(seen[0].startsWith("POST /api/update/check "))
            assertTrue(seen[0].contains("Authorization: Bearer sess_tok_999"))
            assertFalse(seen[0].contains("X-Token:"))
        }

        val wsRaw = java.util.concurrent.atomic.AtomicReference("")
        val latch = java.util.concurrent.CountDownLatch(1)
        java.net.ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            Thread {
                server.accept().use { sock ->
                    val reader = java.io.BufferedReader(java.io.InputStreamReader(sock.getInputStream()))
                    val sb = StringBuilder()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        sb.append(line).append("\n")
                    }
                    wsRaw.set(sb.toString())
                    sock.getOutputStream().write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    sock.getOutputStream().flush()
                }
            }.apply { isDaemon = true; start() }

            ParentRuntimeNet.openWebSocket(
                url = "ws://127.0.0.1:$port/ws",
                headersJson = org.json.JSONObject().put("X-Safe", "ok").put("X-Bad", "v\r\nX-Injected: 1").toString(),
                listener = object : ParentHostWebSocketListener {
                    override fun onFailure(message: String) = latch.countDown()
                    override fun onClosed(code: Int, reason: String) = latch.countDown()
                },
                localOnly = false
            )
            assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(wsRaw.get().contains("X-Safe: ok"))
            assertFalse(wsRaw.get().contains("X-Injected"))
            assertFalse(wsRaw.get().contains("X-Bad"))
        }
    }
}
