package com.studyontv.tv

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.runtime.RuntimeAdbTools
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey

/** 本机 ADB 电视遥控器的安全边界与协议编码回归测试。 */
class TvRemoteServiceTest {
    @Test
    fun `tv remote routes require parent session and reject device or integration tokens`() {
        val routes = listOf(
            "GET" to "/api/tv-remote/status",
            "POST" to "/api/tv-remote/connect",
            "POST" to "/api/tv-remote/key",
            "POST" to "/api/tv-remote/tap",
            "POST" to "/api/tv-remote/swipe",
            "POST" to "/api/tv-remote/text",
            "POST" to "/api/tv-remote/action",
            "GET" to "/api/tv-remote/screenshot",
            "POST" to "/api/tv-remote/host-exec",
            "POST" to "/api/tv-remote/shell",
            "POST" to "/api/update/install-adb"
        )
        for ((method, path) in routes) {
            assertEquals("unauth $method $path", 401, LanServer.checkApiAccess(method, path, false, false, null)?.first)
            assertEquals("device $method $path", 403, LanServer.checkApiAccess(method, path, true, false, null)?.first)
            assertEquals("integration read $method $path", 403, LanServer.checkApiAccess(method, path, false, false, IntegrationAuth.Scope(read = true, control = false))?.first)
            assertEquals("integration control $method $path", 403, LanServer.checkApiAccess(method, path, false, false, IntegrationAuth.Scope(read = true, control = true))?.first)
            assertNull("parent $method $path", LanServer.checkApiAccess(method, path, false, true, null))
        }
    }

    @Test
    fun `package validator accepts valid packages and blocks shell injection`() {
        assertEquals("com.tencent.qqlivetv", TvRemoteService.validatePackage("com.tencent.qqlivetv"))
        assertEquals("com.studyontv.tv", TvRemoteService.validatePackage("  com.studyontv.tv  "))
        val bad = listOf("", "foo", "com.a;reboot", "com.a && id", "com.a\$(id)", "../etc/passwd", "123.abc")
        for (item in bad) {
            val failed = runCatching { TvRemoteService.validatePackage(item) }.isFailure
            assertTrue("expected rejection for $item", failed)
        }
    }

    @Test
    fun `ascii input encoding escapes spaces and single quotes safely`() {
        assertEquals("'hello%sworld'", TvRemoteService.encodeAsciiForInputText("hello world"))
        assertEquals("'a'\\''b'", TvRemoteService.encodeAsciiForInputText("a'b"))
    }

    @Test
    fun `host exec command trims CR and rejects blank oversized or NUL input`() {
        assertEquals("pm list packages", TvRemoteService.normalizeExecCommand("  pm list packages\r\n"))
        assertTrue(runCatching { TvRemoteService.normalizeExecCommand("   ") }.isFailure)
        assertTrue(runCatching { TvRemoteService.normalizeExecCommand("a".repeat(8001)) }.isFailure)
        assertTrue(runCatching { TvRemoteService.normalizeExecCommand("id\u0000whoami") }.isFailure)
    }

    @Test
    fun `runtime adb tools validates shell bounds, quotes install path, enforces auth and host kernel guard`() {
        assertEquals("pm list packages", RuntimeAdbTools.validateShellCommand("  pm list packages\r\n"))
        assertTrue(runCatching { RuntimeAdbTools.validateShellCommand("   ") }.isFailure)
        assertTrue(runCatching { RuntimeAdbTools.validateShellCommand("a".repeat(2001)) }.isFailure)
        assertTrue(runCatching { RuntimeAdbTools.validateShellCommand("id\u0000whoami") }.isFailure)

        assertEquals("'/sdcard/Download/a'\\''b.apk'", RuntimeAdbTools.shellQuote("/sdcard/Download/a'b.apk"))
        val installCmd = RuntimeAdbTools.buildAdbInstallCommand("/sdcard/Download/StudyOnTV-0.7.9.apk")
        assertTrue(installCmd.contains("cp '/sdcard/Download/StudyOnTV-0.7.9.apk' /data/local/tmp/studyontv-update.apk"))
        assertTrue(installCmd.contains("pm install -r /data/local/tmp/studyontv-update.apk"))
        assertTrue(installCmd.contains("rm -f /data/local/tmp/studyontv-update.apk"))
        assertTrue(installCmd.contains("else pm install -r '/sdcard/Download/StudyOnTV-0.7.9.apk'"))

        val fakeBridge = object : HostBridge {
            override val env = HostEnv("tv", "0.7.9", 88, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = "{}"
            override fun isTv(): Boolean = true
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
            override fun localApi(method: String, path: String, bodyJson: String, asParent: Boolean, bypassIntercept: Boolean): String {
                assertEquals("GET", method)
                assertEquals("/api/tv-remote/status?connect=0", path)
                assertTrue(bypassIntercept)
                return JSONObject().put("status", 200).put("body", """{"port":5566}""").toString()
            }
        }
        assertEquals(5566, RuntimeAdbTools.resolveAdbPort(fakeBridge))
        assertEquals(5555, RuntimeAdbTools.resolveAdbPort(null))

        val nonParentReq = RuntimeApiRequest("POST", "/api/tv-remote/shell", emptyMap(), """{"command":"id"}""", isParent = false, isDevice = true, isLocal = true)
        assertEquals(403, RuntimeAdbTools.handleApi(nonParentReq, fakeBridge, null)?.statusCode)

        val oldHostReq = RuntimeApiRequest("POST", "/api/update/install-adb", emptyMap(), "{}", isParent = true, isDevice = false, isLocal = false)
        val oldHostResp = RuntimeAdbTools.handleApi(oldHostReq, fakeBridge, null)
        assertEquals(400, oldHostResp?.statusCode)
        assertEquals("unsupported_host", JSONObject(oldHostResp!!.jsonBody).optString("error"))
    }

    @Test
    fun `runtime adb host exec delegates to host route and falls back only when route is absent`() {
        var hostStatus = 200
        var hostBody = """{"ok":true,"output":"pid=123"}"""
        var seenMethod = ""
        var seenPath = ""
        var seenBody = ""
        val bridge = object : HostBridge {
            override val env = HostEnv("tv", "0.7.9", 88, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun configJson(): String = "{}"
            override fun isTv(): Boolean = true
            override fun showGate(reason: String): Boolean = false
            override fun hideGates() {}
            override fun refreshGateNow() {}
            override fun localApi(method: String, path: String, bodyJson: String, asParent: Boolean, bypassIntercept: Boolean): String {
                assertTrue(asParent)
                assertTrue(bypassIntercept)
                seenMethod = method
                seenPath = path
                seenBody = bodyJson
                return JSONObject().put("status", hostStatus).put("body", hostBody).toString()
            }
        }
        val result = RuntimeAdbTools.tryHostExec(bridge, "pm list packages", 30000)
        assertNotNull(result)
        assertEquals(200, result!!.statusCode)
        assertEquals(hostBody, result.jsonBody)
        assertEquals("POST", seenMethod)
        assertEquals("/api/tv-remote/host-exec", seenPath)
        assertEquals("pm list packages", JSONObject(seenBody).optString("command"))
        assertEquals(30000, JSONObject(seenBody).optInt("timeoutMs"))

        hostStatus = 405
        assertNull(RuntimeAdbTools.tryHostExec(bridge, "id", 30000))
        hostStatus = 404
        assertNull(RuntimeAdbTools.tryHostExec(bridge, "id", 30000))

        hostStatus = 400
        hostBody = """{"error":"bad_request","message":"连接本机 ADB 超时"}"""
        val failed = RuntimeAdbTools.tryHostExec(bridge, "id", 30000)
        assertNotNull(failed)
        assertEquals(400, failed!!.statusCode)
        assertEquals(hostBody, failed.jsonBody)
    }

    @Test
    fun `local adb keypair formats valid AOSP pubkey and signs 20-byte token byte-for-byte with runtime`() {
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val pub = LocalAdbClient.formatAndroidPublicKey(kp.public as RSAPublicKey, "remote@studyontv")
        assertTrue(pub.last() == 0.toByte())
        val text = String(pub, 0, pub.size - 1, Charsets.UTF_8)
        assertTrue(text.endsWith(" remote@studyontv"))
        assertArrayEquals(pub, RuntimeAdbTools.formatAndroidPublicKey(kp.public as RSAPublicKey))

        val token = ByteArray(20) { it.toByte() }
        val sig = LocalAdbClient.signToken(kp.private as RSAPrivateKey, token)
        assertNotNull(sig)
        assertEquals(256, sig.size)
        assertArrayEquals(sig, RuntimeAdbTools.signToken(kp.private as RSAPrivateKey, token))
    }

    @Test
    fun `adb input daemon command parser handles key tap swipe ping quit and rejects malformed lines`() {
        assertEquals(AdbInputDaemon.Command.Key(12L, 23), AdbInputDaemon.parseCommand("k 12 23"))
        assertEquals(AdbInputDaemon.Command.Tap(7L, 320f, 180f), AdbInputDaemon.parseCommand("t 7 320 180"))
        assertEquals(
            AdbInputDaemon.Command.Swipe(9L, 100f, 500f, 100f, 100f, 240),
            AdbInputDaemon.parseCommand("s 9 100 500 100 100 240")
        )
        assertEquals(AdbInputDaemon.Command.Ping(3L), AdbInputDaemon.parseCommand("p 3"))
        assertEquals(AdbInputDaemon.Command.Quit, AdbInputDaemon.parseCommand("q"))
        assertNull(AdbInputDaemon.parseCommand(""))
        assertNull(AdbInputDaemon.parseCommand("k bad 23"))
        assertNull(AdbInputDaemon.parseCommand("unknown 1 2"))
    }
}
