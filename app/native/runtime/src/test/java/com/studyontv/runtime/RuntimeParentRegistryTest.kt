package com.studyontv.runtime

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeParentRegistryTest {
    private class MemoryBridge : HostBridge {
        val kv = mutableMapOf<String, String>()
        override val env = HostEnv("tv", "test", 1, localOnly = false, debug = true)
        override fun log(level: String, tag: String, message: String) {}
        override fun configJson(): String = "{}"
        override fun isTv(): Boolean = true
        override fun showGate(reason: String): Boolean = false
        override fun hideGates() {}
        override fun refreshGateNow() {}
        override fun kvGet(key: String, childScoped: Boolean): String = kv[key] ?: ""
        override fun kvSet(key: String, value: String, childScoped: Boolean): Boolean {
            kv[key] = value
            return true
        }
        override fun kvRemove(key: String, childScoped: Boolean): Boolean = kv.remove(key) != null
    }

    private data class Identity(val id: String, val pub: String, val priv: String)

    private fun identity(): Identity {
        val pair = RemoteDeviceAuth.newKeyPair()
        assertNotNull(pair)
        return Identity(RemoteDeviceAuth.newDeviceId(), pair!!.second, pair.first)
    }

    private fun enrollMsg(identity: Identity, name: String = "Pixel 9"): JSONObject = JSONObject()
        .put("k", "enroll")
        .put("id", "enroll-1")
        .put("pd", identity.id)
        .put("nm", name)
        .put("pk", identity.pub)

    private fun signedRequest(
        identity: Identity,
        id: String = "req-" + System.nanoTime(),
        kind: String = "req",
        room: String = ROOM,
        linkKey: ByteArray = LINK_KEY,
        nowMs: Long = System.currentTimeMillis()
    ): JSONObject {
        val obj = JSONObject()
            .put("k", kind)
            .put("id", id)
            .put("m", "GET")
            .put("p", "/api/status")
            .put("ct", "")
            .put("gz", "0")
            .put("b", "")
            .put("i", 0)
            .put("n", 1)
        if (kind == "p2p") {
            obj.put("v", RemoteDeviceAuth.PROTOCOL_VERSION)
            obj.put("c", JSONArray().put("192.168.1.5"))
        }
        assertTrue(RemoteDeviceAuth.attachProof(obj, identity.priv, identity.id, room, linkKey, kind, nowMs))
        return obj
    }

    @Test
    fun legacyRequestsStopWorkingPermanentlyAfterFirstRevocation() {
        val bridge = MemoryBridge()
        val registry = RuntimeParentRegistry(bridge)
        val a = identity()
        assertTrue(registry.enrollFromMessage(enrollMsg(a)))
        assertFalse(registry.isLocked())

        val legacy = JSONObject().put("k", "req").put("id", "legacy-1")
        assertTrue(registry.authorize("req", legacy, ROOM, LINK_KEY).allowed)

        assertTrue(registry.revoke(a.id))
        assertTrue(registry.isLocked())
        assertFalse(registry.authorize("req", legacy, ROOM, LINK_KEY).allowed)
        assertFalse(registry.enrollFromMessage(enrollMsg(a)))

        // 重新授权只能由电视管理端明确登记，旧设备无法靠再次 enroll 恢复。
        assertNull(registry.registerByAdmin(a.id, "Pixel 9", a.pub))
        val signed = signedRequest(a)
        val ok = registry.authorize("req", signed, ROOM, LINK_KEY)
        assertTrue(ok.allowed)
        assertEquals(a.id, ok.deviceId)
        // 同一签名/随机数重放第二次必须被拒绝。
        assertFalse(registry.authorize("req", signed, ROOM, LINK_KEY).allowed)
    }

    @Test
    fun proofIsBoundToSessionRoomKindAndFreshness() {
        val registry = RuntimeParentRegistry(MemoryBridge())
        val a = identity()
        assertTrue(registry.registerByAdmin(a.id, "Pixel 9", a.pub) == null)
        registry.revoke("not-installed")

        val valid = signedRequest(a)
        assertTrue(registry.authorize("req", valid, ROOM, LINK_KEY).allowed)

        assertFalse(registry.authorize("req", signedRequest(a, linkKey = ByteArray(32) { 9 }), ROOM, LINK_KEY).allowed)
        val otherRoomSignedForOtherRoom = signedRequest(a, room = "other-room")
        assertFalse(registry.authorize("req", otherRoomSignedForOtherRoom, ROOM, LINK_KEY).allowed)

        val tampered = signedRequest(a)
        tampered.put("p", "/api/unlock")
        assertFalse(registry.authorize("req", tampered, ROOM, LINK_KEY).allowed)

        val stale = signedRequest(a, id = "stale-1", nowMs = System.currentTimeMillis() - 11L * 60L * 1000L)
        assertFalse(registry.authorize("req", stale, ROOM, LINK_KEY).allowed)

        val wrongKind = signedRequest(a, kind = "p2p")
        assertFalse(registry.authorize("req", wrongKind, ROOM, LINK_KEY).allowed)
        val validP2p = signedRequest(a, kind = "p2p")
        assertTrue(registry.authorize("p2p", validP2p, ROOM, LINK_KEY).allowed)
    }

    @Test
    fun revokingOneParentKeepsOtherRegisteredParentsAndBlocksKeySwap() {
        val bridge = MemoryBridge()
        val registry = RuntimeParentRegistry(bridge)
        val a = identity()
        val b = identity()
        assertNull(registry.registerByAdmin(a.id, "A", a.pub))
        assertNull(registry.registerByAdmin(b.id, "B", b.pub))
        registry.revoke("warmup-lock")
        assertNull(registry.registerByAdmin(a.id, "A", a.pub))
        assertNull(registry.registerByAdmin(b.id, "B", b.pub))

        assertTrue(registry.authorize("req", signedRequest(a), ROOM, LINK_KEY).allowed)
        assertTrue(registry.authorize("req", signedRequest(b), ROOM, LINK_KEY).allowed)

        assertTrue(registry.revoke(a.id))
        assertFalse(registry.authorize("req", signedRequest(a), ROOM, LINK_KEY).allowed)
        assertTrue(registry.authorize("req", signedRequest(b), ROOM, LINK_KEY).allowed)

        val attacker = identity()
        assertFalse(registry.enrollFromMessage(enrollMsg(attacker.copy(id = b.id))))
        assertFalse(registry.authorize("req", signedRequest(attacker.copy(id = b.id)), ROOM, LINK_KEY).allowed)

        assertNull(registry.registerByAdmin(b.id, "B", attacker.pub))
        assertFalse(registry.authorize("req", signedRequest(b), ROOM, LINK_KEY).allowed)
        assertTrue(registry.authorize("req", signedRequest(attacker.copy(id = b.id)), ROOM, LINK_KEY).allowed)
    }

    @Test
    fun corruptRegistryFailsClosedInsteadOfFallingBackToLegacy() {
        val bridge = MemoryBridge()
        val a = identity()
        val first = RuntimeParentRegistry(bridge)
        assertNull(first.registerByAdmin(a.id, "A", a.pub))
        assertTrue(first.revoke(a.id))
        bridge.kv["rt_secret_remote_parents_v1"] = "{broken"

        val reopened = RuntimeParentRegistry(bridge)
        assertTrue(reopened.isLocked())
        assertFalse(reopened.authorize("req", signedRequest(a), ROOM, LINK_KEY).allowed)
        val snapshot = reopened.snapshotJson()
        assertTrue(snapshot.getBoolean("locked"))
        assertEquals(0, snapshot.getJSONArray("devices").length())
    }

    companion object {
        private const val ROOM = "0123456789abcdef0123456789abcdef"
        private val LINK_KEY = ByteArray(32) { it.toByte() }
    }
}
