package com.studyontv.parent.runtime

import com.studyontv.parent.host.ParentHostBridge
import com.studyontv.parent.host.ParentHostEnv
import com.studyontv.parent.host.ParentHostWebSocket
import com.studyontv.parent.host.ParentHostWebSocketListener
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ParentAdminUiAndQuickActionsTest {

    private fun buildZip(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    private fun paddedHtml(tag: String): ByteArray =
        ("<!doctype html><html><body>$tag" + "x".repeat(800) + "</body></html>").toByteArray(Charsets.UTF_8)

    @Test
    fun adminUiStoreVerifiesHashSwitchesAtomicallyAndBlocksZipSlip() {
        ParentAdminUiStore.resetForTest()
        val root = File.createTempFile("sotv-admin-ui-", "").apply { delete(); mkdirs() }
        try {
            val zipA = buildZip(
                mapOf(
                    "index.html" to paddedHtml("ver-a"),
                    "assets/index-aaaa1111.js" to ("console.log('a');" + " ".repeat(600)).toByteArray(Charsets.UTF_8)
                )
            )
            val shaA = ParentAdminUiStore.sha256Hex(zipA)
            val metaA = ParentAdminUiStore.BundleMeta("aaaa1111bbbb", "admin-ui-aaaa1111bbbb.zip", shaA, zipA.size)

            // 1. 正常安装与本地零中继读取
            assertTrue(ParentAdminUiStore.installZipBytes(root, metaA, zipA))
            assertEquals("aaaa1111bbbb", ParentAdminUiStore.activeHashIn(root))
            val html = ParentAdminUiStore.readAssetFrom(root, "/admin/")
            assertNotNull(html)
            assertEquals("no-cache", html!!.cacheControl)
            assertTrue(String(html.body, Charsets.UTF_8).contains("ver-a"))
            val js = ParentAdminUiStore.readAssetFrom(root, "/admin/assets/index-aaaa1111.js")
            assertNotNull(js)
            assertTrue(js!!.cacheControl.contains("immutable"))
            // 路径穿越读取必须拒绝
            assertNull(ParentAdminUiStore.readAssetFrom(root, "/admin/../active.json"))

            // 2. 篡改 SHA-256 必须拒绝，不破坏当前生效版本
            val badMeta = metaA.copy(uiHash = "bbbb2222cccc", file = "admin-ui-bbbb2222cccc.zip", sha256 = "0".repeat(64))
            assertFalse(ParentAdminUiStore.installZipBytes(root, badMeta, zipA))
            assertEquals("aaaa1111bbbb", ParentAdminUiStore.activeHashIn(root))

            // 3. Zip-Slip 恶意穿越压缩包必须拒绝，且不能在 root 外写文件
            val evilZip = buildZip(
                mapOf(
                    "index.html" to paddedHtml("evil"),
                    "../../escaped-evil.txt" to "pwn".toByteArray(Charsets.UTF_8)
                )
            )
            val evilMeta = ParentAdminUiStore.BundleMeta("cccc3333dddd", "admin-ui-cccc3333dddd.zip", ParentAdminUiStore.sha256Hex(evilZip), evilZip.size)
            assertFalse(ParentAdminUiStore.installZipBytes(root, evilMeta, evilZip))
            assertFalse(File(root.parentFile, "escaped-evil.txt").exists())
            assertEquals("aaaa1111bbbb", ParentAdminUiStore.activeHashIn(root))

            // 4. 升级至新版本 B 后应原子切换并清理旧版本目录 A
            val zipB = buildZip(
                mapOf(
                    "index.html" to paddedHtml("ver-b"),
                    "assets/index-bbbb2222.js" to ("console.log('b');" + " ".repeat(600)).toByteArray(Charsets.UTF_8)
                )
            )
            val metaB = ParentAdminUiStore.BundleMeta("dddd4444eeee", "admin-ui-dddd4444eeee.zip", ParentAdminUiStore.sha256Hex(zipB), zipB.size)
            assertTrue(ParentAdminUiStore.installZipBytes(root, metaB, zipB))
            assertEquals("dddd4444eeee", ParentAdminUiStore.activeHashIn(root))
            assertFalse(File(root, "aaaa1111bbbb").exists())
            assertTrue(String(ParentAdminUiStore.readAssetFrom(root, "/admin/index.html")!!.body, Charsets.UTF_8).contains("ver-b"))
        } finally {
            root.deleteRecursively()
            ParentAdminUiStore.resetForTest()
        }
    }

    @Test
    fun adminUiStoreRespectsEuLocalOnlyAndShortCircuitsPwaAssets() {
        ParentAdminUiStore.resetForTest()
        val root = File.createTempFile("sotv-admin-eu-", "").apply { delete(); mkdirs() }
        try {
            val httpCalls = AtomicInteger(0)
            val euBridge = object : ParentHostBridge {
                override val env = ParentHostEnv("0.7.7", 86, localOnly = true, debug = true)
                override fun log(level: String, tag: String, message: String) {}
                override fun httpRequest(reqJson: String): String {
                    httpCalls.incrementAndGet()
                    return """{"ok":true,"status":200,"body":"{}"}"""
                }
            }
            assertFalse(ParentAdminUiStore.syncIntoDir(root, euBridge, force = true))
            assertEquals(0, httpCalls.get())

            // PWA 无效资源必须本地短路，业务入口不拦截
            assertEquals(204, ParentAdminUiStore.shortCircuitPwaAsset("/admin/icons/icon-512.png")?.status)
            assertEquals(204, ParentAdminUiStore.shortCircuitPwaAsset("/favicon.ico")?.status)
            assertEquals(200, ParentAdminUiStore.shortCircuitPwaAsset("/admin/manifest.webmanifest")?.status)
            assertEquals(200, ParentAdminUiStore.shortCircuitPwaAsset("/admin/sw.js")?.status)
            assertNull(ParentAdminUiStore.shortCircuitPwaAsset("/admin/"))
            assertNull(ParentAdminUiStore.shortCircuitPwaAsset("/api/state"))
        } finally {
            root.deleteRecursively()
            ParentAdminUiStore.resetForTest()
        }
    }

    @Test
    fun quickActionsEnforceLanBearerAuthAndSupportEncryptedRemoteSingleShot() {
        ParentRelayEndpoint.resetForTest()
        val lanDev = ParentHomeRuntimeView.SavedDev(
            id = "tv-1",
            name = "客厅电视",
            ip = "192.168.1.20",
            port = 8099,
            scheme = "http",
            version = "0.7.9",
            isTv = true,
            questions = 100,
            pinned = false,
            lastSeenAt = 1L
        )
        var capturedAuth = ""
        var capturedBody = ""
        var lanStatus = 200
        var lanRespBody = """{"learning":{"reason":"schedule"}}"""
        var savedToken = ""

        val lanBridge = object : ParentHostBridge {
            override val env = ParentHostEnv("0.7.7", 86, localOnly = true, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun getSessionToken(deviceId: String): String = savedToken
            override fun httpRequest(reqJson: String): String {
                val obj = JSONObject(reqJson)
                capturedAuth = obj.optJSONObject("headers")?.optString("Authorization").orEmpty()
                capturedBody = obj.optString("body")
                return JSONObject().put("ok", lanStatus in 200..299).put("status", lanStatus).put("body", lanRespBody).toString()
            }
        }

        // 1. 局域网未存令牌 -> 提示登录，不发请求
        val noTokenRes = ParentQuickActions.executeRemoteAction(lanBridge, ParentQuickActions.QuickTarget.Lan(lanDev), "credit", 15)
        assertFalse(noTokenRes.ok)
        assertTrue(noTokenRes.needsLogin)
        assertEquals("", capturedAuth)

        // 2. 局域网带有效令牌（即使 EU localOnly 版也允许局域网快捷操作）
        savedToken = "tok_abc123"
        val okLan = ParentQuickActions.executeRemoteAction(lanBridge, ParentQuickActions.QuickTarget.Lan(lanDev), "credit", 15)
        assertTrue(okLan.ok)
        assertEquals("Bearer tok_abc123", capturedAuth)
        assertTrue(capturedBody.contains("\"credit\""))
        assertTrue(okLan.message.contains("可看时段"))

        // 3. 局域网 401 令牌失效 -> needsLogin=true
        lanStatus = 401
        val expiredLan = ParentQuickActions.executeRemoteAction(lanBridge, ParentQuickActions.QuickTarget.Lan(lanDev), "lock", 0)
        assertFalse(expiredLan.ok)
        assertTrue(expiredLan.needsLogin)

        // 4. 远程加密单次指令（ECDH + AES-256-GCM 往返校验）
        val rawKey = ByteArray(32) { i -> (i + 5).toByte() }
        val pairCode = "sotv1:${ParentRemoteCrypto.encodeBase64Url(rawKey)}@wss://relay.example.com/ws"
        val keys = ParentRemoteCrypto.deriveKeys(rawKey)
        val remoteDev = ParentRemoteTunnel.RemoteDevice(
            id = "tv-1",
            name = "客厅电视",
            pairCode = pairCode,
            relayUrl = "wss://relay.example.com/ws",
            roomId = keys.roomId,
            version = "0.7.9",
            isTv = true,
            questions = 100,
            lastSeenAt = 1_700_000_000_000L
        )
        // EU localOnly 必须拦截远程快捷操作
        val euBlocked = ParentQuickActions.executeRemoteAction(lanBridge, ParentQuickActions.QuickTarget.Remote(remoteDev), "lock", 0)
        assertFalse(euBlocked.ok)

        var receivedPath = ""
        var receivedProtoVersion = 0
        val remoteBridge = object : ParentHostBridge {
            override val env = ParentHostEnv("0.7.7", 86, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun openWebSocket(url: String, headersJson: String, listener: ParentHostWebSocketListener): ParentHostWebSocket {
                val kpGen = java.security.KeyPairGenerator.getInstance("EC")
                kpGen.initialize(java.security.spec.ECGenParameterSpec("secp256r1"))
                val serverKp = kpGen.generateKeyPair()
                val serverPub = serverKp.public as java.security.interfaces.ECPublicKey
                fun norm32(src: ByteArray): ByteArray = when {
                    src.size == 32 -> src
                    src.size > 32 -> src.copyOfRange(src.size - 32, src.size)
                    else -> ByteArray(32).also { System.arraycopy(src, 0, it, 32 - src.size, src.size) }
                }
                val serverPubBytes = ByteArray(65).also { out ->
                    out[0] = 0x04
                    System.arraycopy(norm32(serverPub.w.affineX.toByteArray()), 0, out, 1, 32)
                    System.arraycopy(norm32(serverPub.w.affineY.toByteArray()), 0, out, 33, 32)
                }
                val serverPubB64 = ParentRemoteCrypto.encodeBase64(serverPubBytes)
                var linkKey: ByteArray? = null
                val ws = object : ParentHostWebSocket {
                    override fun sendText(text: String): Boolean {
                        val envObj = JSONObject(text)
                        when (envObj.optString("t")) {
                            "reg" -> {
                                receivedProtoVersion = envObj.optInt("pv", 0)
                                val clientPubBytes = ParentRemoteCrypto.decodeBase64(envObj.optString("pub"))!!
                                val x = java.math.BigInteger(1, clientPubBytes.copyOfRange(1, 33))
                                val y = java.math.BigInteger(1, clientPubBytes.copyOfRange(33, 65))
                                val clientPub = java.security.KeyFactory.getInstance("EC")
                                    .generatePublic(java.security.spec.ECPublicKeySpec(java.security.spec.ECPoint(x, y), serverPub.params))
                                val ka = javax.crypto.KeyAgreement.getInstance("ECDH")
                                ka.init(serverKp.private)
                                ka.doPhase(clientPub, true)
                                val md = java.security.MessageDigest.getInstance("SHA-256")
                                md.update("sotv-link-v2:".toByteArray(Charsets.UTF_8))
                                md.update(keys.roomId.toByteArray(Charsets.UTF_8))
                                md.update(":".toByteArray(Charsets.UTF_8))
                                md.update(clientPubBytes)
                                md.update(serverPubBytes)
                                md.update(ka.generateSecret())
                                linkKey = md.digest()
                                listener.onText(JSONObject().put("t", "ready").put("online", true).put("pub", serverPubB64).toString())
                            }
                            "msg" -> {
                                val lk = linkKey ?: return false
                                val plain = ParentRemoteCrypto.decrypt(lk, keys.roomId, "c2s", envObj.optString("d")) ?: return false
                                val req = JSONObject(String(plain, Charsets.UTF_8))
                                receivedPath = req.optString("p")
                                val resInner = JSONObject()
                                    .put("k", "res")
                                    .put("id", req.optString("id"))
                                    .put("i", 0)
                                    .put("n", 1)
                                    .put("s", 200)
                                    .put("ct", "application/json")
                                    .put("gz", false)
                                    .put("b", ParentRemoteCrypto.encodeBase64("""{"ok":true}""".toByteArray(Charsets.UTF_8)))
                                val cipher = ParentRemoteCrypto.encrypt(lk, keys.roomId, "s2c", resInner.toString().toByteArray(Charsets.UTF_8))
                                listener.onText(JSONObject().put("t", "msg").put("d", cipher).toString())
                            }
                        }
                        return true
                    }
                    override fun sendBinary(data: ByteArray): Boolean = false
                    override fun close(code: Int, reason: String) {}
                }
                Thread { listener.onOpen() }.start()
                return ws
            }
        }
        val remRes = ParentQuickActions.executeReminder(remoteBridge, ParentQuickActions.QuickTarget.Remote(remoteDev), "该休息了")
        assertTrue("expected ok but got: ${remRes.message}", remRes.ok)
        assertEquals(ParentRemoteTunnel.PARENT_PROTOCOL_VERSION, receivedProtoVersion)
        assertEquals("/api/reminder", receivedPath)
        assertEquals("提醒已发送", remRes.message)
        ParentRelayEndpoint.resetForTest()
    }

    @Test
    fun adminUiStoreColdStartWaitSyncsBeforeFallbackAndRespectsLocalOnly() {
        ParentAdminUiStore.resetForTest()
        val root = File.createTempFile("sotv-admin-cold-", "").apply { delete(); mkdirs() }
        try {
            val zip = buildZip(mapOf("index.html" to paddedHtml("cold-start-ok")))
            val sha = ParentAdminUiStore.sha256Hex(zip)
            val metaJson = JSONObject()
                .put("v", 1)
                .put("uiHash", "cafe1234beef")
                .put("file", "admin-ui-cafe1234beef.zip")
                .put("sha256", sha)
                .put("size", zip.size)
                .toString()
            val bridge = object : ParentHostBridge {
                override val env = ParentHostEnv("0.7.7", 86, localOnly = false, debug = true)
                override fun log(level: String, tag: String, message: String) {}
                override fun httpRequest(reqJson: String): String {
                    val url = JSONObject(reqJson).optString("url")
                    return if (url.endsWith("admin-meta.json")) {
                        JSONObject().put("ok", true).put("status", 200).put("body", metaJson).toString()
                    } else {
                        JSONObject().put("ok", true).put("status", 200)
                            .put("bodyBase64", ParentRemoteCrypto.encodeBase64(zip)).toString()
                    }
                }
            }
            assertTrue(
                ParentAdminUiStore.ensureReadyInDir(
                    baseDir = root,
                    bridge = bridge,
                    timeoutMs = 3_000L,
                    cdnBases = listOf("https://cdn.example/admin-dist")
                )
            )
            assertEquals("cafe1234beef", ParentAdminUiStore.activeHashIn(root))
            val html = ParentAdminUiStore.readAssetFrom(root, "/admin/")
            assertNotNull(html)
            assertTrue(String(html!!.body, Charsets.UTF_8).contains("cold-start-ok"))
        } finally {
            root.deleteRecursively()
            ParentAdminUiStore.resetForTest()
        }
    }
}
