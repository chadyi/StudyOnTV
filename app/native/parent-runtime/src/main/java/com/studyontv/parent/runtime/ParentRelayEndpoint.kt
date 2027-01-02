package com.studyontv.parent.runtime

import org.json.JSONArray
import org.json.JSONObject

/**
 * 家长端远程中继内置端点解析器。
 *
 * 与设备端 `RelayEndpointConfig` 保持同一解析规则；官方发版时由私有打包流程经构建期合入
 * AES-256-GCM 密文源码 `BuiltinParentRelayEndpoint`，不依赖外部 CDN 文件，
 * 换服或维护时通过 `:parent-runtime` 热更自动迁移已配对 `sotv1:<key>` 设备并隔离自建中继。
 */
object ParentRelayEndpoint {
    @Volatile private var builtinLoaded: Boolean = false
    @Volatile private var builtinCached: ResolvedEndpoint? = null
    @Volatile private var testOverrideEnabled: Boolean = false
    @Volatile private var testOverride: ResolvedEndpoint? = null

    data class ResolvedEndpoint(
        val relayUrl: String,
        val fallbackUrls: List<String> = emptyList(),
        val retiredUrls: Set<String> = emptySet(),
        val maintenance: Boolean = false,
        val maintenanceMessage: String = ParentRemoteTunnel.MAINTENANCE_MESSAGE,
        val updatedAt: String = "",
        val source: String = ""
    )

    data class TargetResolution(
        val relayUrl: String,
        val maintenanceMessage: String?,
        val usingOfficial: Boolean
    )

    fun parsePlaintext(plaintextJson: String, source: String = "builtin"): ResolvedEndpoint? {
        val obj = try { JSONObject(plaintextJson) } catch (_: Exception) { return null }
        if (obj.optInt("v", 1) != 1) return null
        val maintenance = obj.optBoolean("maintenance", false)
        val rawRelay = obj.optString("relayUrl").trim()
        val relayUrl = if (rawRelay.isEmpty()) {
            ""
        } else {
            ParentRemoteCrypto.normalizeRelayUrl(rawRelay, defaultRelayUrl = "") ?: return null
        }
        if (!maintenance && relayUrl.isEmpty()) return null
        val fallbacks = parseUrlList(obj.optJSONArray("fallbackUrls")).filter { it != relayUrl }
        val retired = parseUrlList(obj.optJSONArray("retiredUrls")).toSet()
        val msg = obj.optString("maintenanceMessage").trim().ifEmpty { ParentRemoteTunnel.MAINTENANCE_MESSAGE }
        val updatedAt = obj.optString("updatedAt").trim()
        return ResolvedEndpoint(
            relayUrl = relayUrl,
            fallbackUrls = fallbacks,
            retiredUrls = retired,
            maintenance = maintenance,
            maintenanceMessage = msg,
            updatedAt = updatedAt,
            source = source
        )
    }

    private fun parseUrlList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = ArrayList<String>(arr.length())
        for (i in 0 until arr.length()) {
            val norm = ParentRemoteCrypto.normalizeRelayUrl(arr.optString(i), defaultRelayUrl = "")
            if (norm != null && norm !in out) out.add(norm)
        }
        return out
    }

    private fun loadBuiltin(): ResolvedEndpoint? {
        if (builtinLoaded) return builtinCached
        synchronized(this) {
            if (builtinLoaded) return builtinCached
            val raw = try { BuiltinParentRelayEndpoint.payloadJson().trim() } catch (_: Throwable) { "" }
            builtinCached = if (raw.isEmpty()) null else parsePlaintext(raw, source = "builtin")
            builtinLoaded = true
            return builtinCached
        }
    }

    fun current(): ResolvedEndpoint? = if (testOverrideEnabled) testOverride else loadBuiltin()

    fun builtinRelayUrl(): String = current()?.takeIf { !it.maintenance }?.relayUrl.orEmpty()

    fun currentDefaultRelayUrl(): String {
        val cur = current() ?: return ""
        if (cur.relayUrl.isNotEmpty()) return cur.relayUrl
        return ""
    }

    fun usesOfficialRelay(rawPairCode: String, parsedRelayUrl: String): Boolean {
        val trimmed = rawPairCode.trim()
        val rest = if (trimmed.startsWith(ParentRemoteCrypto.PAIR_PREFIX)) {
            trimmed.substring(ParentRemoteCrypto.PAIR_PREFIX.length)
        } else trimmed
        if (!rest.contains('@')) return true
        val norm = ParentRemoteCrypto.normalizeRelayUrl(parsedRelayUrl, defaultRelayUrl = "").orEmpty()
        if (norm.isEmpty()) return true
        val cur = current() ?: return false
        return norm == cur.relayUrl || norm in cur.retiredUrls || norm in cur.fallbackUrls
    }

    fun resolveForPair(rawPairCode: String, parsedRelayUrl: String): TargetResolution {
        val official = usesOfficialRelay(rawPairCode, parsedRelayUrl)
        if (!official) {
            return TargetResolution(relayUrl = parsedRelayUrl, maintenanceMessage = null, usingOfficial = false)
        }
        val cur = current()
        if (cur != null && cur.maintenance) {
            return TargetResolution(relayUrl = "", maintenanceMessage = cur.maintenanceMessage, usingOfficial = true)
        }
        val effective = currentDefaultRelayUrl().ifEmpty { parsedRelayUrl }
        return TargetResolution(relayUrl = effective, maintenanceMessage = null, usingOfficial = true)
    }

    fun resetForTest() {
        testOverrideEnabled = false
        testOverride = null
    }

    fun resetForTest(endpoint: ResolvedEndpoint?) {
        testOverride = endpoint
        testOverrideEnabled = true
    }
}
