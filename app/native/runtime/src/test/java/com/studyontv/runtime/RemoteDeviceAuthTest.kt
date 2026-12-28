package com.studyontv.runtime

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteDeviceAuthTest {
    private val room = "0123456789abcdef0123456789abcdef"
    private val link = ByteArray(32) { (it * 3 + 1).toByte() }

    @Test
    fun signaturesBindAllTransportFieldsAndRejectOtherKeys() {
        val pair = RemoteDeviceAuth.newKeyPair()
        val other = RemoteDeviceAuth.newKeyPair()
        assertNotNull(pair)
        assertNotNull(other)
        val id = RemoteDeviceAuth.newDeviceId()
        val obj = JSONObject()
            .put("k", "req").put("id", "req-1").put("m", "get").put("p", "/api/gate/state")
            .put("ct", "application/json").put("gz", "1").put("i", 1).put("n", 3).put("b", "AAAA")
        assertTrue(RemoteDeviceAuth.attachProof(obj, pair!!.first, id, room, link, "req"))
        assertTrue(RemoteDeviceAuth.verifyProof(obj, pair.second, "req", room, link) == true)
        assertTrue(RemoteDeviceAuth.verifyProof(obj, other!!.second, "req", room, link) == false)
        assertTrue(RemoteDeviceAuth.isFresh(obj))

        fun assertTamperRejected(mutator: (JSONObject) -> Unit) {
            val copy = JSONObject(obj.toString())
            mutator(copy)
            assertTrue(RemoteDeviceAuth.verifyProof(copy, pair.second, "req", room, link) == false)
        }
        assertTamperRejected { it.put("p", "/api/other") }
        assertTamperRejected { it.put("m", "POST") }
        assertTamperRejected { it.put("ct", "text/plain") }
        assertTamperRejected { it.put("gz", "0") }
        assertTamperRejected { it.put("i", 0) }
        assertTamperRejected { it.put("n", 2) }
        assertTamperRejected { it.put("b", "BBBB") }
        assertTamperRejected { it.put("id", "req-2") }
        assertTamperRejected { it.put("pn", "AAAAAAAAAAAAAAAAAAAAAA") }
        assertTrue(RemoteDeviceAuth.verifyProof(obj, pair.second, "p2p", room, link) == false)
        assertTrue(RemoteDeviceAuth.verifyProof(obj, pair.second, "req", "other", link) == false)
        assertTrue(RemoteDeviceAuth.verifyProof(obj, pair.second, "req", room, ByteArray(32)) == false)

        val p2p = JSONObject().put("k", "p2p").put("id", "p2p-1").put("v", 1)
            .put("c", JSONArray().put("192.168.1.2").put("203.0.113.5"))
        assertTrue(RemoteDeviceAuth.attachProof(p2p, pair.first, id, room, link, "p2p"))
        assertTrue(RemoteDeviceAuth.verifyProof(p2p, pair.second, "p2p", room, link) == true)
        p2p.put("c", JSONArray().put("192.168.1.2").put("203.0.113.6"))
        assertTrue(RemoteDeviceAuth.verifyProof(p2p, pair.second, "p2p", room, link) == false)

        assertNull(RemoteDeviceAuth.verifyProof(JSONObject(), pair.second, "req", room, link))
        assertFalse(RemoteDeviceAuth.isFresh(JSONObject().put("pt", System.currentTimeMillis() - 11L * 60L * 1000L)))
        assertFalse(RemoteDeviceAuth.isValidDeviceId("short"))
        assertFalse(RemoteDeviceAuth.isValidPublicKey("not-a-key"))
    }
}
