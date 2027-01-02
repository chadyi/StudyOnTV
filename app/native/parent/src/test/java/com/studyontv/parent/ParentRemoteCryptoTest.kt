package com.studyontv.parent.runtime

import com.studyontv.parent.host.ParentHostBridge
import com.studyontv.parent.host.ParentHostEnv
import com.studyontv.parent.host.ParentHostWebSocket
import com.studyontv.parent.host.ParentHostWebSocketListener
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentRemoteCryptoTest {

    @Test
    fun derivedVectorsAndAesGcmMatchDeviceProtocol() {
        val rawKey = ByteArray(32) { i -> (i * 7 + 3).toByte() }
        val b64 = ParentRemoteCrypto.encodeBase64Url(rawKey)
        val builtInDefault = "wss://default-relay.example.com/ws"
        val parsed = ParentRemoteCrypto.parsePairCode("sotv1:$b64", defaultRelayUrl = builtInDefault)
        assertNotNull(parsed)
        assertArrayEquals(rawKey, parsed!!.rawKey)
        assertEquals(builtInDefault, parsed.relayUrl)
        assertEquals("sotv1:$b64", parsed.normalizedCode)

        // Open-source build without built-in RELAY_URL rejects bare pair code and preserves explicit @url.
        assertNull(ParentRemoteCrypto.parsePairCode("sotv1:$b64", defaultRelayUrl = ""))
        val explicitCode = "sotv1:$b64@wss://relay.example.com/ws"
        val parsedExplicit = ParentRemoteCrypto.parsePairCode(explicitCode, defaultRelayUrl = "")
        assertNotNull(parsedExplicit)
        assertEquals("wss://relay.example.com/ws", parsedExplicit!!.relayUrl)
        assertEquals(explicitCode, parsedExplicit.normalizedCode)

        val keys = ParentRemoteCrypto.deriveKeys(rawKey)
        assertEquals(32, keys.roomId.length)
        assertEquals(64, keys.parAuth.length)
        assertEquals(64, keys.parAuthHash.length)

        val msg = """{"k":"pong","id":"r1","name":"客厅电视"}""".toByteArray(Charsets.UTF_8)
        val enc = ParentRemoteCrypto.encrypt(keys.aesKey, keys.roomId, "d2p", msg)
        assertArrayEquals(msg, ParentRemoteCrypto.decrypt(keys.aesKey, keys.roomId, "d2p", enc))
        assertNull(ParentRemoteCrypto.decrypt(keys.aesKey, keys.roomId, "p2d", enc))

        val e1 = ParentRemoteCrypto.EphemeralEcdh()
        val e2 = ParentRemoteCrypto.EphemeralEcdh()
        assertEquals(65, e1.publicKeyBytes.size)
        val linkKey = e1.deriveLinkKey(keys.roomId, e2.publicKeyBase64)
        assertNotNull(linkKey)
        assertEquals(32, linkKey!!.size)
        val hop = ParentRemoteCrypto.encrypt(linkKey, keys.roomId, "c2s", msg)
        assertArrayEquals(msg, ParentRemoteCrypto.decrypt(linkKey, keys.roomId, "c2s", hop))
    }

    @Test
    fun consoleBridgeAutoSavesAndRemovesRemotePair() {
        val kv = HashMap<String, String>()
        val bridge = object : ParentHostBridge {
            override val env = ParentHostEnv("0.7.4", 74, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun kvGet(key: String): String = kv[key].orEmpty()
            override fun kvSet(key: String, value: String): Boolean { kv[key] = value; return true }
            override fun kvRemove(key: String): Boolean { kv.remove(key); return true }
        }
        val entry = ParentRuntimeEntryImpl()
        entry.onStart(bridge)

        val rawKey = ByteArray(32) { i -> (i + 11).toByte() }
        val pairCode = "sotv1:${ParentRemoteCrypto.encodeBase64Url(rawKey)}@wss://relay.example.com/ws"
        val devJson = JSONObject().put("id", "dev-tv-1").put("name", "客厅电视").put("version", "0.7.3").put("isTv", true).toString()
        val saveResp = entry.handleConsoleBridge("saveRemotePair", JSONObject().put("pairCode", pairCode).toString(), devJson)
        assertTrue(JSONObject(saveResp!!).optBoolean("ok"))

        val saved = ParentRemoteTunnel.loadSaved(bridge)
        assertEquals(1, saved.size)
        assertEquals("dev-tv-1", saved[0].id)
        assertEquals("客厅电视", saved[0].name)
        assertEquals(pairCode, saved[0].pairCode)

        val removeResp = entry.handleConsoleBridge("removeRemotePair", "{}", devJson)
        assertTrue(JSONObject(removeResp!!).optBoolean("ok"))
        assertTrue(ParentRemoteTunnel.loadSaved(bridge).isEmpty())

        // EU localOnly blocks remote pair persistence.
        val localBridge = object : ParentHostBridge by bridge {
            override val env = ParentHostEnv("0.7.4", 74, localOnly = true, debug = true)
        }
        entry.onStart(localBridge)
        val blockedResp = entry.handleConsoleBridge("saveRemotePair", JSONObject().put("pairCode", pairCode).toString(), devJson)
        assertFalse(JSONObject(blockedResp!!).optBoolean("ok"))
        entry.onStop()
    }

    @Test
    fun previouslyConnectedRemoteShowsMaintenanceOnlyWhenRelayServerUnreachable() {
        val rawKey = ByteArray(32) { i -> (i + 31).toByte() }
        val pairCode = "sotv1:${ParentRemoteCrypto.encodeBase64Url(rawKey)}@wss://relay.example.com/ws"
        val roomId = ParentRemoteCrypto.deriveKeys(rawKey).roomId
        val previouslyConnectedDev = ParentRemoteTunnel.RemoteDevice(
            id = "dev-tv-1",
            name = "客厅电视",
            pairCode = pairCode,
            relayUrl = "wss://relay.example.com/ws",
            roomId = roomId,
            version = "0.7.7",
            isTv = true,
            questions = 200,
            lastSeenAt = 1_700_000_000_000L
        )

        fun failingBridge(failureMsg: String): ParentHostBridge = object : ParentHostBridge {
            override val env = ParentHostEnv("0.7.6", 85, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun openWebSocket(
                url: String,
                headersJson: String,
                listener: ParentHostWebSocketListener
            ): ParentHostWebSocket {
                listener.onFailure(failureMsg)
                return object : ParentHostWebSocket {
                    override fun sendText(text: String): Boolean = false
                    override fun sendBinary(data: ByteArray): Boolean = false
                    override fun close(code: Int, reason: String) {}
                }
            }
        }

        // 1. Previously connected + ECONNREFUSED -> confirmed relay server unreachable -> maintenance message.
        val refused = ParentRemoteTunnel.probeRemote(
            bridge = failingBridge("failed to connect to /192.0.2.1 (port 8443): connect failed: ECONNREFUSED"),
            rawPairCode = pairCode,
            existing = previouslyConnectedDev
        )
        assertFalse(refused.ok)
        assertTrue(refused.relayUnreachable)
        assertEquals(ParentRemoteTunnel.MAINTENANCE_MESSAGE, refused.error)

        // 2. Previously connected + timeout + general internet OK -> maintenance message.
        val timeoutInternetOk = ParentRemoteTunnel.probeRemote(
            bridge = failingBridge("failed to connect to /192.0.2.1 after 10000ms: SocketTimeoutException"),
            rawPairCode = pairCode,
            existing = previouslyConnectedDev,
            internetProbe = { true }
        )
        assertTrue(timeoutInternetOk.relayUnreachable)
        assertEquals(ParentRemoteTunnel.MAINTENANCE_MESSAGE, timeoutInternetOk.error)

        // 3. Previously connected + timeout + general internet DOWN -> phone offline, NOT maintenance.
        val timeoutInternetDown = ParentRemoteTunnel.probeRemote(
            bridge = failingBridge("failed to connect to /192.0.2.1 after 10000ms: SocketTimeoutException"),
            rawPairCode = pairCode,
            existing = previouslyConnectedDev,
            internetProbe = { false }
        )
        assertFalse(timeoutInternetDown.relayUnreachable)

        // 4. Never connected before -> does NOT trigger maintenance message.
        val neverConnected = ParentRemoteTunnel.probeRemote(
            bridge = failingBridge("connect failed: ECONNREFUSED"),
            rawPairCode = pairCode,
            existing = null
        )
        assertFalse(neverConnected.relayUnreachable)

        // 5. Relay server IS reachable and reports device offline -> device offline, NOT maintenance.
        val serverEcdh = ParentRemoteCrypto.EphemeralEcdh()
        val relayReachableBridge = object : ParentHostBridge {
            override val env = ParentHostEnv("0.7.6", 85, localOnly = false, debug = true)
            override fun log(level: String, tag: String, message: String) {}
            override fun openWebSocket(
                url: String,
                headersJson: String,
                listener: ParentHostWebSocketListener
            ): ParentHostWebSocket {
                listener.onOpen()
                listener.onText(JSONObject().put("t", "ready").put("pub", serverEcdh.publicKeyBase64).put("online", false).toString())
                return object : ParentHostWebSocket {
                    override fun sendText(text: String): Boolean = true
                    override fun sendBinary(data: ByteArray): Boolean = true
                    override fun close(code: Int, reason: String) {}
                }
            }
        }
        val devOffline = ParentRemoteTunnel.probeRemote(
            bridge = relayReachableBridge,
            rawPairCode = pairCode,
            existing = previouslyConnectedDev
        )
        assertTrue(devOffline.ok)
        assertFalse(devOffline.online)
        assertFalse(devOffline.relayUnreachable)
    }

    @Test
    fun parentBuiltinEndpointMigratesOfficialIsolatesCustomAndPreservesSavedDuringMaintenance() {
        try {
            val parsed = ParentRelayEndpoint.parsePlaintext(
                """
                {
                  "v": 1,
                  "relayUrl": "wss://new-relay.example.com:9443/ws",
                  "fallbackUrls": ["wss://backup-relay.example.com/ws"],
                  "retiredUrls": ["ws://old-relay.example.com:8443/ws"],
                  "maintenance": false,
                  "updatedAt": "2027-01-02T00:00:00Z"
                }
                """.trimIndent(),
                source = "builtin"
            )
            assertNotNull(parsed)
            assertEquals("wss://new-relay.example.com:9443/ws", parsed!!.relayUrl)
            assertTrue("ws://old-relay.example.com:8443/ws" in parsed.retiredUrls)
            assertNull(ParentRelayEndpoint.parsePlaintext("""{"v":1,"relayUrl":"http://evil.example/ws","maintenance":false}"""))

            ParentRelayEndpoint.resetForTest(parsed)
            val rawKey = ByteArray(32) { i -> (i + 5).toByte() }
            val barePair = "sotv1:${ParentRemoteCrypto.encodeBase64Url(rawKey)}"
            val retiredPair = "$barePair@ws://old-relay.example.com:8443/ws"
            val customPair = "$barePair@wss://selfhosted.example.org/ws"

            assertEquals("wss://new-relay.example.com:9443/ws", ParentRelayEndpoint.resolveForPair(barePair, "").relayUrl)
            assertEquals("wss://new-relay.example.com:9443/ws", ParentRelayEndpoint.resolveForPair(retiredPair, "ws://old-relay.example.com:8443/ws").relayUrl)
            val customRes = ParentRelayEndpoint.resolveForPair(customPair, "wss://selfhosted.example.org/ws")
            assertFalse(customRes.usingOfficial)
            assertEquals("wss://selfhosted.example.org/ws", customRes.relayUrl)

            // During maintenance with empty relayUrl, saved bare pair code stays visible and probe returns maintenance immediately without opening WS.
            val maintParsed = ParentRelayEndpoint.parsePlaintext(
                JSONObject().put("v", 1).put("relayUrl", "").put("maintenance", true).put("maintenanceMessage", "正在维护中，请稍后再试。").toString()
            )!!
            ParentRelayEndpoint.resetForTest(maintParsed)
            var wsCalls = 0
            val kv = HashMap<String, String>()
            val bridge = object : ParentHostBridge {
                override val env = ParentHostEnv("0.7.7", 86, localOnly = false, debug = true)
                override fun log(level: String, tag: String, message: String) {}
                override fun kvGet(key: String): String = kv[key].orEmpty()
                override fun kvSet(key: String, value: String): Boolean { kv[key] = value; return true }
                override fun openWebSocket(url: String, headersJson: String, listener: ParentHostWebSocketListener): ParentHostWebSocket? {
                    wsCalls++; return null
                }
            }
            val savedDev = ParentRemoteTunnel.RemoteDevice(
                id = "remote:test1",
                name = "客厅电视",
                pairCode = barePair,
                relayUrl = "",
                roomId = ParentRemoteCrypto.deriveKeys(rawKey).roomId,
                version = "0.7.9",
                isTv = true,
                questions = 10,
                lastSeenAt = 1_700_000_000_000L
            )
            ParentRemoteTunnel.saveOrUpdate(bridge, savedDev)
            val loaded = ParentRemoteTunnel.loadSaved(bridge)
            assertEquals(1, loaded.size)
            assertEquals("客厅电视", loaded[0].name)

            val probeRes = ParentRemoteTunnel.probeRemote(bridge, barePair, existing = loaded[0])
            assertFalse(probeRes.ok)
            assertTrue(probeRes.relayUnreachable)
            assertEquals("正在维护中，请稍后再试。", probeRes.error)
            assertEquals(0, wsCalls)

            // EU localOnly never opens WebSocket or loads remote devices.
            val euBridge = object : ParentHostBridge by bridge {
                override val env = ParentHostEnv("0.7.7", 86, localOnly = true, debug = true)
            }
            assertTrue(ParentRemoteTunnel.loadSaved(euBridge).isEmpty())
            val euProbe = ParentRemoteTunnel.probeRemote(euBridge, barePair)
            assertFalse(euProbe.ok)
            assertEquals(0, wsCalls)
        } finally {
            ParentRelayEndpoint.resetForTest()
        }
    }

    @Test
    fun loadSavedPreservesCustomRelayUrlWhenDefaultRelayIsEmpty() {
        try {
            // 强制模拟无官方默认地址（开源无内置地址或维护态），避免本地 local.properties 掩盖问题
            ParentRelayEndpoint.resetForTest(
                ParentRelayEndpoint.ResolvedEndpoint(relayUrl = "", maintenance = true)
            )
            assertEquals("", ParentRelayEndpoint.currentDefaultRelayUrl())

            val kv = HashMap<String, String>()
            val bridge = object : ParentHostBridge {
                override val env = ParentHostEnv("0.7.7", 86, localOnly = false, debug = true)
                override fun log(level: String, tag: String, message: String) {}
                override fun kvGet(key: String): String = kv[key].orEmpty()
                override fun kvSet(key: String, value: String): Boolean { kv[key] = value; return true }
                override fun kvRemove(key: String): Boolean { kv.remove(key); return true }
            }

            val rawKey = ByteArray(32) { i -> (i + 53).toByte() }
            val customUrl = "wss://selfhosted.example.com/ws"
            val customPair = "sotv1:${ParentRemoteCrypto.encodeBase64Url(rawKey)}@$customUrl"
            ParentRemoteTunnel.saveOrUpdate(
                bridge,
                ParentRemoteTunnel.RemoteDevice(
                    id = "dev-custom",
                    name = "自建中继电视",
                    pairCode = customPair,
                    relayUrl = customUrl,
                    roomId = ParentRemoteCrypto.deriveKeys(rawKey).roomId,
                    version = "0.7.9",
                    isTv = true,
                    questions = 20,
                    lastSeenAt = 1_700_000_000_000L
                )
            )

            val loaded = ParentRemoteTunnel.loadSaved(bridge)
            assertEquals(1, loaded.size)
            assertEquals(customPair, loaded[0].pairCode)
            assertEquals(customUrl, loaded[0].relayUrl)
        } finally {
            ParentRelayEndpoint.resetForTest()
        }
    }
}
