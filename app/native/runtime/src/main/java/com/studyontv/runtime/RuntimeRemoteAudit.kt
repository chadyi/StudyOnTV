package com.studyontv.runtime

import com.studyontv.host.HostBridge
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal data class RemoteAuditActor(
    val channel: String,
    val deviceId: String = "",
    val name: String = ""
)

/**
 * 家长端远程操作的本地审计。只记录“谁、经哪条通道、对哪个接口做了什么、结果如何”，
 * 不保存查询串、请求正文、令牌或配对码；查询串里可能有 token，绝不能进历史记录。
 * 数据放在 rt_secret_* KV 中，由 LocalStore 统一加密，且不提供远程清空接口，避免事后被抹掉。
 */
internal class RuntimeRemoteAudit(
    private val hostBridge: HostBridge,
    private val now: () -> Long = System::currentTimeMillis
) {
    private data class Entry(
        var at: Long,
        var lastAt: Long,
        var count: Int,
        val channel: String,
        val kind: String,
        val action: String,
        val method: String,
        val path: String,
        val status: Int,
        var actorId: String,
        var actorName: String,
        val targetId: String,
        val targetName: String,
        val detail: String
    ) {
        fun aggregateKey(): String = listOf(
            channel, kind, action, method, path, status.toString(), actorId, targetId, detail
        ).joinToString("\u0000")

        fun toJson(): JSONObject = JSONObject()
            .put("at", at)
            .put("lastAt", lastAt)
            .put("count", count)
            .put("channel", channel)
            .put("kind", kind)
            .put("action", action)
            .put("method", method)
            .put("path", path)
            .put("status", status)
            .put("actorId", actorId)
            .put("actorName", actorName)
            .put("targetId", targetId)
            .put("targetName", targetName)
            .put("detail", detail)
    }

    private val lock = Any()
    private var loaded = false
    private val entries = ArrayList<Entry>()
    private var total = 0
    private var denied = 0
    private var remote = 0
    private var relay = 0
    private var p2p = 0
    private var lan = 0
    private var firstAt = 0L
    private var lastAt = 0L

    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val raw = try { hostBridge.kvGet(KV_AUDIT, childScoped = false) } catch (_: Exception) { "" }
        if (raw.isBlank()) return
        try {
            val obj = JSONObject(raw)
            if (obj.optInt("version", 0) != 1) return
            total = obj.optInt("total", 0).coerceAtLeast(0)
            denied = obj.optInt("denied", 0).coerceAtLeast(0)
            remote = obj.optInt("remote", 0).coerceAtLeast(0)
            relay = obj.optInt("relay", 0).coerceAtLeast(0)
            p2p = obj.optInt("p2p", 0).coerceAtLeast(0)
            lan = obj.optInt("lan", 0).coerceAtLeast(0)
            firstAt = obj.optLong("firstAt", 0L).coerceAtLeast(0L)
            lastAt = obj.optLong("lastAt", 0L).coerceAtLeast(0L)
            val arr = obj.optJSONArray("entries") ?: JSONArray()
            for (i in 0 until minOf(arr.length(), MAX_ENTRIES)) {
                val o = arr.optJSONObject(i) ?: continue
                val channel = normalizeChannel(o.optString("channel"))
                val kind = sanitize(o.optString("kind"), 24)
                val action = sanitize(o.optString("action"), 32)
                if (kind.isEmpty() || action.isEmpty()) continue
                entries.add(
                    Entry(
                        at = o.optLong("at", 0L).coerceAtLeast(0L),
                        lastAt = o.optLong("lastAt", 0L).coerceAtLeast(0L),
                        count = o.optInt("count", 1).coerceAtLeast(1),
                        channel = channel,
                        kind = kind,
                        action = action,
                        method = sanitize(o.optString("method"), 8).uppercase(Locale.US),
                        path = cleanPath(o.optString("path")),
                        status = o.optInt("status", 0),
                        actorId = sanitize(o.optString("actorId"), 64),
                        actorName = sanitize(o.optString("actorName"), 40),
                        targetId = sanitize(o.optString("targetId"), 64),
                        targetName = sanitize(o.optString("targetName"), 40),
                        detail = sanitize(o.optString("detail"), 40)
                    )
                )
            }
        } catch (_: Exception) {
            // 审计库损坏不能影响远程控制本身；从空记录重新开始，避免把坏数据返回给家长端。
            entries.clear()
            total = 0
            denied = 0
            remote = 0
            relay = 0
            p2p = 0
            lan = 0
            firstAt = 0L
            lastAt = 0L
        }
    }

    private fun persist() {
        val arr = JSONArray()
        for (entry in entries) arr.put(entry.toJson())
        val payload = JSONObject()
            .put("version", 1)
            .put("total", total)
            .put("denied", denied)
            .put("remote", remote)
            .put("relay", relay)
            .put("p2p", p2p)
            .put("lan", lan)
            .put("firstAt", firstAt)
            .put("lastAt", lastAt)
            .put("entries", arr)
            .toString()
        try { hostBridge.kvSet(KV_AUDIT, payload, childScoped = false) } catch (_: Exception) { }
    }

    /** 记录一次经中继/P2P 执行的 API 请求。只保留路径，不保留查询参数与正文。 */
    fun recordApi(actor: RemoteAuditActor?, method: String, rawPath: String, status: Int) {
        val path = cleanPath(rawPath.trim().substringBefore('?'))
        if (!path.startsWith("/api/") || path.startsWith("/api/remote-relay")) return
        val channel = normalizeChannel(actor?.channel)
        val m = sanitize(method, 8).uppercase(Locale.US).ifEmpty { "GET" }
        val safeStatus = status.coerceIn(100, 599)
        append(
            channel = channel,
            kind = KIND_API,
            action = m,
            method = m,
            path = path,
            status = safeStatus,
            actorId = sanitize(actor?.deviceId.orEmpty(), 64),
            actorName = sanitize(actor?.name.orEmpty(), 40),
            targetId = "",
            targetName = "",
            detail = "",
            aggregate = true
        )
    }

    fun recordAuthFailure(
        kind: String,
        method: String,
        rawPath: String,
        reason: String,
        actorId: String,
        actorName: String,
        channel: String = CHANNEL_RELAY
    ) {
        val m = sanitize(method, 8).uppercase(Locale.US).ifEmpty { if (kind == "p2p") "P2P" else "REQ" }
        val p = cleanPath(rawPath.trim().substringBefore('?')).ifEmpty { if (kind == "p2p") "p2p_offer" else "" }
        append(
            channel = normalizeChannel(channel),
            kind = KIND_AUTH_FAILED,
            action = "denied",
            method = m,
            path = p,
            status = 403,
            actorId = sanitize(actorId, 64),
            actorName = sanitize(actorName, 40),
            targetId = "",
            targetName = "",
            detail = sanitize(reason, 40).ifEmpty { "unauthorized" },
            aggregate = true
        )
    }

    fun recordPairing(
        action: String,
        success: Boolean,
        actor: RemoteAuditActor?,
        targetId: String,
        targetName: String,
        reason: String = "",
        status: Int = if (success) 200 else 400
    ) {
        val path = if (action == "revoke") "/api/remote-relay/parents/revoke" else "/api/remote-relay/parents"
        val channel = normalizeChannel(actor?.channel)
        append(
            channel = channel,
            kind = KIND_PAIRING,
            action = sanitize(action, 24),
            method = "POST",
            path = path,
            status = status.coerceIn(100, 599),
            actorId = sanitize(actor?.deviceId.orEmpty(), 64),
            actorName = sanitize(actor?.name.orEmpty(), 40),
            targetId = sanitize(targetId, 64),
            targetName = sanitize(targetName, 40),
            detail = sanitize(reason, 40),
            aggregate = false
        )
    }

    fun recordConfig(action: String, actor: RemoteAuditActor?, detail: String = "") {
        append(
            channel = normalizeChannel(actor?.channel),
            kind = KIND_CONFIG,
            action = sanitize(action, 24).ifEmpty { "update" },
            method = "PUT",
            path = "/api/remote-relay",
            status = 200,
            actorId = sanitize(actor?.deviceId.orEmpty(), 64),
            actorName = sanitize(actor?.name.orEmpty(), 40),
            targetId = "",
            targetName = "",
            detail = sanitize(detail, 40),
            aggregate = false
        )
    }

    private fun append(
        channel: String,
        kind: String,
        action: String,
        method: String,
        path: String,
        status: Int,
        actorId: String,
        actorName: String,
        targetId: String,
        targetName: String,
        detail: String,
        aggregate: Boolean
    ) = synchronized(lock) {
        ensureLoaded()
        val timestamp = now().coerceAtLeast(0L)
        var merged = false
        if (aggregate) {
            val key = listOf(channel, kind, action, method, path, status.toString(), actorId, targetId, detail)
                .joinToString("\u0000")
            for (i in entries.indices) {
                val entry = entries[i]
                if (entry.aggregateKey() == key) {
                    if (timestamp - entry.lastAt <= AGGREGATE_WINDOW_MS) {
                        val updated = entry.copy(
                            lastAt = timestamp,
                            count = entry.count + 1,
                            actorName = actorName.ifEmpty { entry.actorName }
                        )
                        entries.removeAt(i)
                        entries.add(0, updated)
                        merged = true
                    }
                    break
                }
            }
        }
        if (!merged) {
            entries.add(
                0,
                Entry(
                    at = timestamp,
                    lastAt = timestamp,
                    count = 1,
                    channel = channel,
                    kind = kind,
                    action = action,
                    method = method,
                    path = path,
                    status = status,
                    actorId = actorId,
                    actorName = actorName,
                    targetId = targetId,
                    targetName = targetName,
                    detail = detail
                )
            )
            while (entries.size > MAX_ENTRIES) entries.removeAt(entries.size - 1)
        }
        total += 1
        if (status == 401 || status == 403) denied += 1
        if (channel == CHANNEL_RELAY || channel == CHANNEL_P2P) remote += 1
        when (channel) {
            CHANNEL_RELAY -> relay += 1
            CHANNEL_P2P -> p2p += 1
            else -> lan += 1
        }
        if (firstAt == 0L) firstAt = timestamp
        lastAt = timestamp
        persist()
    }

    fun snapshotJson(): JSONObject = synchronized(lock) {
        ensureLoaded()
        val arr = JSONArray()
        for (entry in entries) arr.put(entry.toJson())
        val summary = JSONObject()
            .put("total", total)
            .put("remote", remote)
            .put("denied", denied)
            .put("relay", relay)
            .put("p2p", p2p)
            .put("lan", lan)
            .put("firstAt", firstAt)
            .put("lastAt", lastAt)
            .put("retained", entries.size)
            .put("limit", MAX_ENTRIES)
        JSONObject()
            .put("summary", summary)
            .put("entries", arr)
    }

    companion object {
        const val CHANNEL_RELAY = "relay"
        const val CHANNEL_P2P = "p2p"
        const val CHANNEL_LAN = "lan"
        const val KIND_API = "api"
        const val KIND_AUTH_FAILED = "auth_failed"
        const val KIND_PAIRING = "pairing"
        const val KIND_CONFIG = "config"
        private const val KV_AUDIT = "rt_secret_remote_audit_v1"
        private const val MAX_ENTRIES = 200
        private const val AGGREGATE_WINDOW_MS = 120_000L
        private val CURRENT_ACTOR = ThreadLocal<RemoteAuditActor?>()

        fun currentActor(): RemoteAuditActor? = CURRENT_ACTOR.get()

        fun <T> withActor(actor: RemoteAuditActor?, block: () -> T): T {
            val previous = CURRENT_ACTOR.get()
            CURRENT_ACTOR.set(actor)
            try {
                return block()
            } finally {
                if (previous == null) CURRENT_ACTOR.remove() else CURRENT_ACTOR.set(previous)
            }
        }

        private fun normalizeChannel(raw: String?): String = when (raw) {
            CHANNEL_RELAY -> CHANNEL_RELAY
            CHANNEL_P2P -> CHANNEL_P2P
            else -> CHANNEL_LAN
        }

        private fun cleanPath(raw: String): String {
            val only = raw.substringBefore('?').substringBefore('#').trim()
            return sanitize(only, 160)
        }

        private fun sanitize(raw: String?, max: Int): String {
            if (raw.isNullOrEmpty()) return ""
            val sb = StringBuilder(minOf(raw.length, max))
            for (ch in raw) {
                if (sb.length >= max) break
                sb.append(if (ch < ' ' || ch == '\u007f') ' ' else ch)
            }
            return sb.toString().trim()
        }
    }
}
