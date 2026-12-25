package com.studyontv.parent.runtime

import com.studyontv.parent.host.ParentHostBridge
import com.studyontv.parent.host.ParentHostEnv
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
}
