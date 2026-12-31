package com.studyontv.runtime

import com.studyontv.host.HostBridge
import com.studyontv.host.HostEnv
import com.studyontv.host.RuntimeApiRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeRemoteAuditTest {
    private class MemoryBridge(localOnly: Boolean = false) : HostBridge {
        val kv = mutableMapOf<String, String>()
        override val env = HostEnv("tv", "test", 1, localOnly = localOnly, debug = true)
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

    @Test
    fun apiAuditStripsQuerySecretsAndAggregatesRepeatedReads() {
        val bridge = MemoryBridge()
        var clock = 1_000_000L
        val audit = RuntimeRemoteAudit(bridge) { clock }
        val actor = RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_RELAY, "parent-1", "客厅手机")

        audit.recordApi(actor, "GET", "/api/state?token=secret-value&mode=all", 200)
        clock += 30_000L
        audit.recordApi(actor, "GET", "/api/state?token=other-secret", 200)
        clock += 121_000L
        audit.recordApi(actor, "GET", "/api/state", 200)

        val snapshot = audit.snapshotJson()
        val summary = snapshot.getJSONObject("summary")
        val entries = snapshot.getJSONArray("entries")
        assertEquals(3, summary.getInt("total"))
        assertEquals(3, summary.getInt("remote"))
        assertEquals(3, summary.getInt("relay"))
        assertEquals(0, summary.getInt("denied"))
        assertEquals(2, entries.length())
        val latest = entries.getJSONObject(0)
        assertEquals("/api/state", latest.getString("path"))
        assertEquals(1, latest.getInt("count"))
        assertEquals(2, entries.getJSONObject(1).getInt("count"))
        assertEquals("客厅手机", latest.getString("actorName"))
        val serialized = snapshot.toString()
        assertFalse(serialized.contains("secret"))
        assertFalse(serialized.contains("token"))
        assertFalse(bridge.kv.getValue("rt_secret_remote_audit_v1").contains("secret"))
    }

    @Test
    fun deniedP2pAndLanEventsAreCountedSeparatelyWithoutLeakingPathsWithQuery() {
        val bridge = MemoryBridge()
        val audit = RuntimeRemoteAudit(bridge) { 5_000L }
        audit.recordAuthFailure(
            kind = "p2p",
            method = "P2P",
            rawPath = "/api/state?token=secret-value",
            reason = "stale",
            actorId = "parent-x",
            actorName = "",
            channel = RuntimeRemoteAudit.CHANNEL_P2P
        )
        audit.recordApi(RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_P2P, "parent-x", "家长端"), "GET", "/api/state", 200)
        audit.recordApi(null, "POST", "/api/remote-relay", 200)
        audit.recordConfig("enable", RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_LAN))

        val snapshot = audit.snapshotJson()
        val summary = snapshot.getJSONObject("summary")
        assertEquals(3, summary.getInt("total"))
        assertEquals(2, summary.getInt("remote"))
        assertEquals(1, summary.getInt("denied"))
        assertEquals(0, summary.getInt("relay"))
        assertEquals(2, summary.getInt("p2p"))
        assertEquals(1, summary.getInt("lan"))
        val entries = snapshot.getJSONArray("entries")
        assertEquals(3, entries.length())
        val authEntry = entries.getJSONObject(2)
        assertEquals("/api/state", authEntry.getString("path"))
        assertEquals("stale", authEntry.getString("detail"))
        assertEquals("denied", authEntry.getString("action"))
        for (i in 0 until entries.length()) {
            val entry = entries.getJSONObject(i)
            if (entry.optString("kind") == "api") {
                assertFalse(entry.optString("path").startsWith("/api/remote-relay"))
            }
        }
        assertFalse(snapshot.toString().contains("secret-value"))
    }

    @Test
    fun threadLocalActorIsScopedAndRestoredEvenAfterNestedFailure() {
        val outer = RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_RELAY, "outer", "A")
        val inner = RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_P2P, "inner", "B")
        assertEquals(null, RuntimeRemoteAudit.currentActor())
        RuntimeRemoteAudit.withActor(outer) {
            assertEquals(outer, RuntimeRemoteAudit.currentActor())
            try {
                RuntimeRemoteAudit.withActor(inner) {
                    assertEquals(inner, RuntimeRemoteAudit.currentActor())
                    throw IllegalStateException("nested")
                }
            } catch (_: IllegalStateException) {
            }
            assertEquals(outer, RuntimeRemoteAudit.currentActor())
        }
        assertEquals(null, RuntimeRemoteAudit.currentActor())
    }

    @Test
    fun auditPersistsAcrossReloadAndCorruptPayloadFailsSafe() {
        val bridge = MemoryBridge()
        val first = RuntimeRemoteAudit(bridge) { 9_000L }
        first.recordPairing(
            action = "enroll",
            success = true,
            actor = RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_RELAY, "parent-1", "手机"),
            targetId = "parent-1",
            targetName = "手机",
            status = 200
        )
        first.recordConfig("enable", RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_LAN))

        val reloaded = RuntimeRemoteAudit(bridge) { 9_100L }.snapshotJson()
        assertEquals(2, reloaded.getJSONObject("summary").getInt("total"))
        assertEquals(2, reloaded.getJSONArray("entries").length())
        assertEquals("enroll", reloaded.getJSONArray("entries").getJSONObject(1).getString("action"))

        bridge.kv["rt_secret_remote_audit_v1"] = "{broken"
        val recovered = RuntimeRemoteAudit(bridge) { 9_200L }
        assertEquals(0, recovered.snapshotJson().getJSONObject("summary").getInt("total"))
        recovered.recordApi(null, "GET", "/api/status", 200)
        assertEquals(1, recovered.snapshotJson().getJSONObject("summary").getInt("total"))
    }

    @Test
    fun auditEndpointIsUnavailableInLocalOnlyAndForNonParentRequests() {
        val localOnlyBridge = MemoryBridge(localOnly = true)
        val request = RuntimeApiRequest(
            method = "GET",
            path = "/api/remote-relay/audit",
            query = emptyMap(),
            body = "",
            isParent = true,
            isDevice = false,
            isLocal = false
        )
        val forbidden = RuntimeRemoteRelay.handleApi(request, localOnlyBridge)
        assertEquals(403, forbidden?.statusCode)
        assertTrue(localOnlyBridge.kv.isEmpty())

        val nonParent = RuntimeRemoteRelay.handleApi(request.copy(isParent = false), MemoryBridge())
        assertEquals(403, nonParent?.statusCode)
    }
}
