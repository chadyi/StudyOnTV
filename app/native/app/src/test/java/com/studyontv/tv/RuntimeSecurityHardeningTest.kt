package com.studyontv.tv

import com.studyontv.host.HostContract
import com.studyontv.host.HostWebSocketListener
import com.studyontv.host.LanAccessCheckRequest
import com.studyontv.host.LanServerPolicy
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import com.studyontv.host.RuntimeModule
import com.studyontv.runtime.RuntimeEntryImpl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimeSecurityHardeningTest {

    private fun jdkTool(name: String): String {
        val bin = File(System.getProperty("java.home"), "bin")
        val exe = File(bin, "$name.exe")
        if (exe.isFile) return exe.absolutePath
        val plain = File(bin, name)
        return if (plain.isFile) plain.absolutePath else name
    }

    private fun runTool(vararg cmd: String) {
        val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText()
        assertEquals("tool failed: ${cmd.joinToString(" ")}\n$out", 0, proc.waitFor())
    }

    private fun replaceAsciiBytes(src: ByteArray, from: String, to: String): ByteArray {
        val f = from.toByteArray(Charsets.US_ASCII)
        val t = to.toByteArray(Charsets.US_ASCII)
        require(f.size == t.size)
        val out = src.copyOf()
        var i = 0
        var hits = 0
        while (i <= out.size - f.size) {
            var match = true
            for (j in f.indices) {
                if (out[i + j] != f[j]) { match = false; break }
            }
            if (match) {
                System.arraycopy(t, 0, out, i, t.size)
                hits++
                i += f.size
            } else {
                i++
            }
        }
        assertTrue("expected to patch $from in zip bytes", hits >= 2)
        return out
    }

    @Test
    fun verifySignedRuntimeApkAcceptsAuthenticAndRejectsDuplicateEntriesTamperingAndHttpDownload() {
        val workDir = File.createTempFile("sotv-rt-sec", "").apply { delete(); mkdirs() }
        try {
            val ks = File(workDir, "test.jks")
            runTool(
                jdkTool("keytool"), "-genkeypair", "-v",
                "-keystore", ks.absolutePath, "-storepass", "changeit",
                "-alias", "rt", "-keypass", "changeit",
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "365",
                "-dname", "CN=StudyOnTVTest,OU=QA,O=StudyOnTV,L=SH,ST=SH,C=CN"
            )
            val certSha = KeyStore.getInstance(KeyStore.getDefaultType()).let { store ->
                ks.inputStream().use { store.load(it, "changeit".toCharArray()) }
                RuntimeVerify.sha256Hex(store.getCertificate("rt").encoded)
            }

            val hostApi = HostContract.HOST_API_VERSION
            val dexBytes = "dex\n035\u0000authentic-payload-1234567890".toByteArray()
            val signedApk = File(workDir, "signed.apk")
            ZipOutputStream(signedApk.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write(dexBytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("claxses.dex"))
                zos.write(dexBytes)
                zos.closeEntry()
                zos.putNextEntry(ZipEntry(RuntimeVerify.MANIFEST_ENTRY))
                zos.write("""{"runtimeVersion":"1.4.1","runtimeCode":9,"minHostApi":$hostApi,"maxHostApi":$hostApi}""".toByteArray())
                zos.closeEntry()
            }
            runTool(
                jdkTool("jarsigner"), "-keystore", ks.absolutePath,
                "-storepass", "changeit", "-keypass", "changeit",
                "-digestalg", "SHA-256", "-sigalg", "SHA256withRSA",
                signedApk.absolutePath, "rt"
            )

            // 1. 合法签名包应校验通过
            val ok = RuntimeVerify.verifySignedRuntimeApk(signedApk, setOf(certSha), hostApi = hostApi)
            assertNotNull(ok)
            assertEquals("1.4.1", ok!!.runtimeVersion)
            assertEquals(9, ok.runtimeCode)

            // 2. 错误证书指纹必须拒绝
            assertNull(RuntimeVerify.verifySignedRuntimeApk(signedApk, setOf("0".repeat(64)), hostApi = hostApi))

            // 3. 构造同名重复 classes.dex 条目（不改内容只改同名），必须直接拒绝
            val dupApk = File(workDir, "dup.apk")
            dupApk.writeBytes(replaceAsciiBytes(signedApk.readBytes(), "claxses.dex", "classes.dex"))
            assertNull(RuntimeVerify.verifySignedRuntimeApk(dupApk, setOf(certSha), hostApi = hostApi))

            // 4. 保留原签名 META-INF 但篡改 classes.dex 内容，必须被 JarFile 摘要验签拒绝
            val tamperedApk = File(workDir, "tampered.apk")
            java.util.zip.ZipFile(signedApk).use { zin ->
                ZipOutputStream(tamperedApk.outputStream()).use { zos ->
                    val en = zin.entries()
                    while (en.hasMoreElements()) {
                        val e = en.nextElement()
                        zos.putNextEntry(ZipEntry(e.name))
                        if (!e.isDirectory) {
                            val data = if (e.name == "classes.dex") {
                                "dex\n035\u0000malicious-payload-1234567890".toByteArray()
                            } else {
                                zin.getInputStream(e).readBytes()
                            }
                            zos.write(data)
                        }
                        zos.closeEntry()
                    }
                }
            }
            assertNull(RuntimeVerify.verifySignedRuntimeApk(tamperedApk, setOf(certSha), hostApi = hostApi))

            // 5. 非 HTTPS 下载地址必须直接拒绝
            val dlDest = File(workDir, "dl.apk")
            try {
                RuntimeVerify.downloadApk("http://127.0.0.1:9/runtime.apk", dlDest)
                fail("expected HTTP download rejection")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("HTTPS"))
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun runtimeHostNetDisablesLocalRedirectsStripsCrlfHeadersAndUsesInternalParentToken() {
        // 策略断言：局域网/回环恒禁重定向，公网仅在非 localOnly 时允许
        assertFalse(RuntimeHostNet.shouldFollowRedirects("http://192.168.1.10:8099/api/state", localOnly = false))
        assertFalse(RuntimeHostNet.shouldFollowRedirects("http://127.0.0.1:8099/api/state", localOnly = false))
        assertTrue(RuntimeHostNet.shouldFollowRedirects("https://example.com/a", localOnly = false))
        assertFalse(RuntimeHostNet.shouldFollowRedirects("https://example.com/a", localOnly = true))

        // Header 键值换行注入清洗
        val sanitized = RuntimeHostNet.sanitizeHeaders(
            JSONObject()
                .put("X-Good", "ok-123")
                .put("X-BadVal", "ok\r\nX-Injected: pwn")
                .put("Bad\r\nKey", "1")
                .put("Bad:Key", "1")
        )
        assertEquals(listOf("X-Good" to "ok-123"), sanitized)

        // 内部家长令牌与设备令牌严格隔离
        assertEquals(64, AdminAuth.internalParentToken.length)
        assertFalse(AdminAuth.internalParentToken == AdminAuth.deviceToken)
        assertTrue(AdminAuth.isInternalParentToken(AdminAuth.internalParentToken))
        assertFalse(AdminAuth.isInternalParentToken(AdminAuth.deviceToken))
        assertFalse(AdminAuth.isInternalParentToken(""))

        // 真实回环 HTTP 测试：localApi 禁止重定向、家长态发 Bearer internalParentToken、设备态发 X-Device-Token
        val hitCount = AtomicInteger(0)
        val seenRequests = java.util.Collections.synchronizedList(ArrayList<String>())
        ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            val worker = Thread {
                repeat(3) { idx ->
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val sb = StringBuilder()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            sb.append(line).append("\n")
                        }
                        seenRequests.add(sb.toString())
                        hitCount.incrementAndGet()
                        val resp = if (idx == 0) {
                            "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/leaked\r\nContent-Length: 0\r\n\r\n"
                        } else {
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"ok\":true}"
                        }
                        sock.getOutputStream().write(resp.toByteArray())
                        sock.getOutputStream().flush()
                    }
                }
            }.apply { isDaemon = true; start() }

            // 第 1 次：httpRequest 访问回环返回 302 时不得跟随重定向，且剔除含换行符的危险 Header
            val httpRes = JSONObject(
                RuntimeHostNet.httpRequest(
                    JSONObject()
                        .put("url", "http://127.0.0.1:$port/start")
                        .put("method", "GET")
                        .put("headers", JSONObject().put("X-Safe", "yes").put("X-Bad", "v\r\nX-Injected: 1"))
                        .toString()
                )
            )
            assertEquals(302, httpRes.optInt("status"))

            // 第 2 次：localApi(asParent = true) 必须携带 Authorization: Bearer <internalParentToken>
            val parentRes = JSONObject(RuntimeHostNet.localApiToPort(port, "GET", "/api/config", "", asParent = true))
            assertEquals(200, parentRes.optInt("status"))

            // 第 3 次：localApi(asParent = false) 必须携带 X-Device-Token 且不得带 Authorization
            val devRes = JSONObject(RuntimeHostNet.localApiToPort(port, "GET", "/api/state", "", asParent = false))
            assertEquals(200, devRes.optInt("status"))

            worker.join(3_000)
            assertEquals(3, hitCount.get())
            assertTrue(seenRequests[0].contains("X-Safe: yes"))
            assertFalse(seenRequests[0].contains("X-Injected"))
            assertTrue(seenRequests[1].contains("Authorization: Bearer ${AdminAuth.internalParentToken}"))
            assertTrue(seenRequests[2].contains("X-Device-Token: ${AdminAuth.deviceToken}"))
            assertFalse(seenRequests[2].contains("Authorization:"))

            // 非法路径、空格与换行注入直接 400 拒绝；畸形 URL 返回错误 JSON 而不抛未捕获异常
            assertEquals(400, JSONObject(RuntimeHostNet.localApiToPort(port, "GET", "//evil.com/api/x", "", true)).optInt("status"))
            assertEquals(400, JSONObject(RuntimeHostNet.localApiToPort(port, "GET", "/api/x\r\nEvil: 1", "", true)).optInt("status"))
            assertEquals(400, JSONObject(RuntimeHostNet.localApiToPort(port, "GET", "/api/state bad", "", true)).optInt("status"))
            val badUrlRes = JSONObject(RuntimeHostNet.httpRequest("""{"url":"http://[invalid","method":"GET"}"""))
            assertFalse(badUrlRes.optBoolean("ok"))
            assertEquals(0, badUrlRes.optInt("status"))
        }

        // 真实回环 WebSocket 握手测试：验证值里的 CRLF 注入不会落入原始握手报文
        val wsHandshake = AtomicReference("")
        val wsDone = CountDownLatch(1)
        ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
            val port = server.localPort
            Thread {
                server.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                    val sb = StringBuilder()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        sb.append(line).append("\n")
                    }
                    wsHandshake.set(sb.toString())
                    sock.getOutputStream().write("HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    sock.getOutputStream().flush()
                }
            }.apply { isDaemon = true; start() }

            RuntimeHostNet.openWebSocket(
                url = "ws://127.0.0.1:$port/ws",
                headersJson = JSONObject().put("X-Safe", "ws-ok").put("X-Bad", "v\r\nX-Injected: pwn").toString(),
                listener = object : HostWebSocketListener {
                    override fun onFailure(message: String) = wsDone.countDown()
                    override fun onClosed(code: Int, reason: String) = wsDone.countDown()
                }
            )
            assertTrue(wsDone.await(5, TimeUnit.SECONDS))
            val raw = wsHandshake.get()
            assertTrue(raw.contains("X-Safe: ws-ok"))
            assertFalse(raw.contains("X-Injected"))
            assertFalse(raw.contains("X-Bad"))
        }
    }

    @Test
    fun hotSwappableAuthLanPolicyAndRouteInterceptTakeEffectAndFallbackOnCrash() {
        val base = RuntimeEntryImpl()
        val patched = object : RuntimeModule by base {
            override val runtimeVersion = "9.9.9"
            override val runtimeCode = 99
            override fun hostApiVersion() = HostContract.HOST_API_VERSION
            override val lan: LanServerPolicy = object : LanServerPolicy by base.lan {
                override fun lockoutDurationMs(cumulativeFailures: Int): Long =
                    if (cumulativeFailures >= 3) 45_000L else 0L
                override fun sessionTtlMs(remember: Boolean): Long =
                    if (remember) 7L * 86_400_000L else 3_600_000L
                override fun validatePassword(password: String): String? =
                    if (password.length in 8..64) null else "至少 8 位"
                override fun isDeviceRouteAllowed(method: String, path: String): Boolean =
                    (method == "GET" && path == "/api/custom/device-quiz") || base.lan.isDeviceRouteAllowed(method, path)
                override fun integrationRequiredScope(method: String, path: String): String? =
                    if (method == "GET" && path == "/api/custom/ha-status") "read" else base.lan.integrationRequiredScope(method, path)
                override fun checkApiAccess(request: LanAccessCheckRequest) =
                    if (request.isDevice && request.path == "/api/custom/device-quiz") null
                    else if (request.hasIntegration && request.integrationRead && request.path == "/api/custom/ha-status") null
                    else base.lan.checkApiAccess(request)
                override fun interceptApi(request: RuntimeApiRequest): RuntimeApiResponse? =
                    if (request.method == "GET" && request.path == "/api/config") {
                        RuntimeApiResponse(200, """{"patched":true}""", extraHeaders = mapOf("X-Hot-Patched" to "1"))
                    } else null
            }
        }
        val crashing = object : RuntimeModule by base {
            override val runtimeVersion = "9.9.8"
            override val runtimeCode = 98
            override val lan: LanServerPolicy = object : LanServerPolicy by base.lan {
                override fun lockoutDurationMs(cumulativeFailures: Int): Long = error("boom")
                override fun checkApiAccess(request: LanAccessCheckRequest) = error("boom")
                override fun allowedCorsOrigin(origin: String?) = error("boom")
                override fun interceptApi(request: RuntimeApiRequest) = error("boom")
            }
        }
        try {
            // 默认内置策略
            assertEquals(0L, AdminAuth.lockoutDurationMs(3))
            assertEquals(60_000L, AdminAuth.lockoutDurationMs(5))
            assertNull(AdminAuth.validatePasswordFormat("123456"))
            assertFalse(LanAccessPolicy.isDeviceRouteAllowed("GET", "/api/custom/device-quiz"))
            assertTrue(LanServer.isRescueRollbackRoute("POST", "/api/runtime/rollback"))
            assertFalse(LanServer.isRescueRollbackRoute("GET", "/api/runtime/rollback"))

            // 原地热切后：认证锁定、密码强度、会话时长、设备/集成白名单与全量 /api/ 前置拦截立即生效
            RuntimeManager.overrideForTest(patched)
            assertEquals(45_000L, AdminAuth.lockoutDurationMs(3))
            assertEquals(3_600_000L, AdminAuth.sessionTtlMs(false))
            assertEquals("至少 8 位", AdminAuth.validatePasswordFormat("123456"))
            assertTrue(LanAccessPolicy.isDeviceRouteAllowed("GET", "/api/custom/device-quiz"))
            assertNull(LanServer.checkApiAccess("GET", "/api/custom/device-quiz", deviceAccess = true, parent = false, integration = null))
            assertNull(LanServer.checkApiAccess("GET", "/api/custom/ha-status", deviceAccess = false, parent = false, integration = IntegrationAuth.Scope(read = true, control = false)))

            val intercepted = RuntimeManager.withFallback {
                it.lan.interceptApi(RuntimeApiRequest("GET", "/api/config", emptyMap(), "", isParent = true, isDevice = false, isLocal = true))
            }
            assertNotNull(intercepted)
            assertEquals(200, intercepted!!.statusCode)
            assertEquals("""{"patched":true}""", intercepted.jsonBody)
            assertEquals("1", intercepted.extraHeaders["X-Hot-Patched"])

            // bypassIntercept 标志通过本机回环传递 X-Sotv-Host-Route: 1，防止热更包包装原路由时递归
            val bypassSeen = AtomicReference("")
            ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).use { server ->
                val port = server.localPort
                val t = Thread {
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val sb = StringBuilder()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            sb.append(line).append("\n")
                        }
                        bypassSeen.set(sb.toString())
                        sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{}".toByteArray())
                        sock.getOutputStream().flush()
                    }
                }.apply { isDaemon = true; start() }
                assertEquals(200, JSONObject(RuntimeHostNet.localApiToPort(port, "GET", "/api/config", "", asParent = true, bypassIntercept = true)).optInt("status"))
                t.join(3_000)
                assertTrue(bypassSeen.get().contains("X-Sotv-Host-Route: 1"))
            }

            // 热更策略异常时自动降级回内置实现，不拖垮认证与局域网服务
            RuntimeManager.overrideForTest(crashing)
            assertEquals(60_000L, AdminAuth.lockoutDurationMs(5))
            assertEquals("http://192.168.1.10:8099", LanAccessPolicy.allowedCorsOrigin("http://192.168.1.10:8099"))
            assertEquals(401, LanServer.checkApiAccess("GET", "/api/config", false, false, null)?.first)
            assertNull(RuntimeManager.withFallback {
                it.lan.interceptApi(RuntimeApiRequest("GET", "/api/config", emptyMap(), "", isParent = true, isDevice = false, isLocal = true))
            })
        } finally {
            RuntimeManager.overrideForTest(null)
        }
    }
}
