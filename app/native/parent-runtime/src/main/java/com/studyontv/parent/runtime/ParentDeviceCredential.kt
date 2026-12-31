package com.studyontv.parent.runtime

import android.os.Build
import com.studyontv.parent.host.ParentHostBridge
import org.json.JSONObject

internal data class ParentIdentity(
    val deviceId: String,
    val name: String,
    val publicKey: String,
    val privateKey: String
)

/**
 * 一台家长设备只生成一个长期身份，电视端按这个身份单独授权和移除。
 * 私钥只通过宿主加密 KV 保存在本机，不会发送给电视端或中继。
 */
internal object ParentDeviceCredential {
    private const val KV_IDENTITY = "rt_secret_parent_identity_v1"

    @Volatile
    private var cached: ParentIdentity? = null

    @Synchronized
    fun ensure(bridge: ParentHostBridge): ParentIdentity? {
        if (bridge.env.localOnly) return null
        cached?.let { return it }
        val saved = parse(bridge.kvGet(KV_IDENTITY))
        if (saved != null && RemoteDeviceAuth.isValidPublicKey(saved.publicKey)) {
            cached = saved
            return saved
        }
        val id = RemoteDeviceAuth.newDeviceId()
        val pair = RemoteDeviceAuth.newKeyPair() ?: return null
        val model = try { Build.MODEL.trim() } catch (_: Throwable) { "" }
        val name = model.ifEmpty { "家长端" }.take(40)
        val created = ParentIdentity(id, name, pair.second, pair.first)
        val stored = JSONObject()
            .put("deviceId", created.deviceId)
            .put("name", created.name)
            .put("publicKey", created.publicKey)
            .put("privateKey", created.privateKey)
            .toString()
        if (!bridge.kvSet(KV_IDENTITY, stored)) return null
        cached = created
        return created
    }

    private fun parse(raw: String): ParentIdentity? {
        if (raw.isBlank()) return null
        return try {
            val o = JSONObject(raw)
            val id = o.optString("deviceId").trim()
            val pub = o.optString("publicKey").trim()
            val priv = o.optString("privateKey").trim()
            if (!RemoteDeviceAuth.isValidDeviceId(id) || pub.isEmpty() || priv.isEmpty()) return null
            ParentIdentity(id, o.optString("name").trim().ifEmpty { "家长端" }.take(40), pub, priv)
        } catch (_: Exception) {
            null
        }
    }

    internal fun resetForTests() {
        cached = null
    }
}
