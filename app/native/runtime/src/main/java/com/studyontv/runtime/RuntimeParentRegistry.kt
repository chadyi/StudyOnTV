package com.studyontv.runtime

import com.studyontv.host.HostBridge
import org.json.JSONArray
import org.json.JSONObject

/**
 * 电视端已登记家长设备表。凭据只有各家长端自己的 P-256 公钥；
 * 任何一台被移除后进入“锁定模式”，不再放行没有有效长期身份证明的旧连接。
 */
internal class RuntimeParentRegistry(private val hostBridge: HostBridge) {
    private data class Device(
        val id: String,
        val name: String,
        val publicKey: String,
        val createdAt: Long,
        val lastSeenAt: Long
    )

    internal data class AuthResult(
        val allowed: Boolean,
        val deviceId: String? = null,
        val reason: String = "ok",
        val name: String? = null
    )

    private val lock = Any()
    private var loaded = false
    private var locked = false
    private val devices = LinkedHashMap<String, Device>()
    private val seenNonces = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > MAX_NONCES
    }
    private var lastPersistAt = 0L

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = hostBridge.kvGet(KV_PARENTS, childScoped = false)
        if (raw.isBlank()) return
        try {
            val obj = JSONObject(raw)
            locked = obj.optBoolean("locked", false)
            val arr = obj.optJSONArray("devices") ?: JSONArray()
            for (i in 0 until minOf(arr.length(), MAX_DEVICES)) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("deviceId").trim()
                val pub = o.optString("publicKey").trim()
                if (!RemoteDeviceAuth.isValidDeviceId(id) || !RemoteDeviceAuth.isValidPublicKey(pub)) continue
                if (devices.containsKey(id)) continue
                devices[id] = Device(
                    id = id,
                    name = o.optString("name").trim().ifEmpty { "家长端" }.take(40),
                    publicKey = pub,
                    createdAt = o.optLong("createdAt", 0L).coerceAtLeast(0L),
                    lastSeenAt = o.optLong("lastSeenAt", 0L).coerceAtLeast(0L)
                )
            }
        } catch (_: Exception) {
            // 凭据库损坏时不能悄悄退回旧版免证明模式。
            devices.clear()
            locked = true
        }
    }

    private fun persist() {
        val arr = JSONArray()
        for (d in devices.values) {
            arr.put(
                JSONObject()
                    .put("deviceId", d.id)
                    .put("name", d.name)
                    .put("publicKey", d.publicKey)
                    .put("createdAt", d.createdAt)
                    .put("lastSeenAt", d.lastSeenAt)
            )
        }
        val payload = JSONObject()
            .put("version", 1)
            .put("locked", locked)
            .put("devices", arr)
            .toString()
        hostBridge.kvSet(KV_PARENTS, payload, childScoped = false)
        lastPersistAt = System.currentTimeMillis()
    }

    internal fun isLocked(): Boolean = synchronized(lock) {
        ensureLoaded()
        locked
    }

    /** 旧版家长端没有证明字段时，仅在从未移除过任何设备前放行。 */
    internal fun authorize(kind: String, obj: JSONObject, roomId: String, linkKey: ByteArray): AuthResult = synchronized(lock) {
        ensureLoaded()
        val id = obj.optString("pd")
        val device = devices[id]
        val hasAllFields = id.isNotEmpty() && obj.optString("pt").isNotEmpty() &&
            obj.optString("pn").isNotEmpty() && obj.optString("ps").isNotEmpty()
        if (!locked) {
            if (hasAllFields && device != null &&
                RemoteDeviceAuth.verifyProof(obj, device.publicKey, kind, roomId, linkKey) == true &&
                RemoteDeviceAuth.isFresh(obj)
            ) {
                markSeenLocked(device, System.currentTimeMillis())
                return AuthResult(true, device.id, "ok", device.name)
            }
            return AuthResult(true, null, "legacy")
        }
        if (!hasAllFields || device == null) return AuthResult(false, null, "unauthorized")
        if (RemoteDeviceAuth.verifyProof(obj, device.publicKey, kind, roomId, linkKey) != true) {
            return AuthResult(false, null, "bad_signature")
        }
        if (!RemoteDeviceAuth.isFresh(obj)) return AuthResult(false, null, "stale")
        val now = System.currentTimeMillis()
        val nonceKey = device.id + ":" + obj.optString("pn")
        pruneNoncesLocked(now)
        if (seenNonces.containsKey(nonceKey)) return AuthResult(false, null, "replay")
        seenNonces[nonceKey] = now
        markSeenLocked(device, now)
        return AuthResult(true, device.id, "ok", device.name)
    }

    internal fun enrollFromMessage(obj: JSONObject): Boolean = synchronized(lock) {
        ensureLoaded()
        if (locked) return false
        registerLocked(
            id = obj.optString("pd").trim(),
            name = obj.optString("nm").trim(),
            publicKey = obj.optString("pk").trim(),
            replaceExistingKey = false
        )
    }

    /** 通过电视后台管理会话登记/更新家长端公钥，即使已锁定也允许重新授权。 */
    internal fun registerByAdmin(id: String, name: String, publicKey: String): String? = synchronized(lock) {
        ensureLoaded()
        if (!registerLocked(id.trim(), name.trim(), publicKey.trim(), replaceExistingKey = true)) {
            return "invalid_parent"
        }
        null
    }

    private fun registerLocked(id: String, name: String, publicKey: String, replaceExistingKey: Boolean): Boolean {
        if (!RemoteDeviceAuth.isValidDeviceId(id) || !RemoteDeviceAuth.isValidPublicKey(publicKey)) return false
        val existing = devices[id]
        if (existing != null && existing.publicKey != publicKey && !replaceExistingKey) return false
        if (existing == null && devices.size >= MAX_DEVICES) return false
        val now = System.currentTimeMillis()
        devices[id] = Device(
            id = id,
            name = name.ifEmpty { existing?.name ?: "家长端" }.take(40),
            publicKey = publicKey,
            createdAt = existing?.createdAt ?: now,
            lastSeenAt = existing?.lastSeenAt ?: 0L
        )
        persist()
        return true
    }

    /** 移除一台家长设备的登录资格，并永久关闭旧版免证明兼容模式。 */
    internal fun revoke(id: String): Boolean = synchronized(lock) {
        ensureLoaded()
        val removed = devices.remove(id) != null
        locked = true
        seenNonces.clear()
        persist()
        return removed
    }

    internal fun nameOf(id: String): String = synchronized(lock) {
        ensureLoaded()
        devices[id]?.name ?: ""
    }

    internal fun snapshotJson(): JSONObject = synchronized(lock) {
        ensureLoaded()
        val arr = JSONArray()
        for (d in devices.values) {
            arr.put(
                JSONObject()
                    .put("deviceId", d.id)
                    .put("name", d.name)
                    .put("createdAt", d.createdAt)
                    .put("lastSeenAt", d.lastSeenAt)
            )
        }
        JSONObject()
            .put("locked", locked)
            .put("devices", arr)
    }

    private fun markSeenLocked(device: Device, now: Long) {
        devices[device.id] = device.copy(lastSeenAt = now)
        if (now - lastPersistAt >= PERSIST_SEEN_INTERVAL_MS) persist()
    }

    private fun pruneNoncesLocked(now: Long) {
        val it = seenNonces.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value > NONCE_TTL_MS) it.remove()
        }
    }

    companion object {
        private const val KV_PARENTS = "rt_secret_remote_parents_v1"
        private const val MAX_DEVICES = 24
        private const val MAX_NONCES = 4096
        private const val NONCE_TTL_MS = 15L * 60L * 1000L
        private const val PERSIST_SEEN_INTERVAL_MS = 60L * 1000L
    }
}
