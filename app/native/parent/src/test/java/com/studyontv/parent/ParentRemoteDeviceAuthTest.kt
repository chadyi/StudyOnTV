package com.studyontv.parent

import com.studyontv.parent.runtime.RemoteDeviceAuth
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ParentRemoteDeviceAuthTest {
    @Test
    fun parentCopySignsRequestsThatTheTvCopyAccepts() {
        val pair = RemoteDeviceAuth.newKeyPair()
        assertNotNull(pair)
        val id = RemoteDeviceAuth.newDeviceId()
        val link = ByteArray(32) { it.toByte() }
        val req = JSONObject().put("k", "req").put("id", "req-1").put("m", "GET")
            .put("p", "/api/status").put("ct", "").put("gz", "0").put("b", "").put("i", 0).put("n", 1)
        assertTrue(RemoteDeviceAuth.attachProof(req, pair!!.first, id, "room", link, "req"))
        assertTrue(RemoteDeviceAuth.verifyProof(req, pair.second, "req", "room", link) == true)
        req.put("p", "/api/other")
        assertFalse(RemoteDeviceAuth.verifyProof(req, pair.second, "req", "room", link) == true)
    }
}
