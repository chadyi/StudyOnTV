package com.studyontv.parent.runtime

import com.studyontv.parent.host.ParentHostBridge
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 家长端动态远程中继端点配置解析与多 CDN 加密拉取器（AES-256-GCM）。
 *
 * 与设备端 `RelayEndpointConfig` 字节级兼容同一份 `data/channel-meta.json` 密文信封，
 * 换服或挂维护公告时所有已配对 `sotv1:<key>` 设备无需重新配对即可自动切换。
 */
object ParentRelayEndpoint {
    const val AAD_PREFIX = "sotv-relay-endpoint"
    private const val KV_CACHE_KEY = "rt_parent_relay_endpoint_cache_v1"
    private const val CACHE_TTL_MS = 15L * 60L * 1000L
    private const val FORCE_COOLDOWN_MS = 60L * 1000L

    val CDN_URLS = listOf(
        "https://cdn.jsdelivr.net/gh/chadyi/StudyOnTV@main/data/channel-meta.json",
        "https://fastly.jsdelivr.net/gh/chadyi/StudyOnTV@main/data/channel-meta.json",
        "https://gcore.jsdelivr.net/gh/chadyi/StudyOnTV@main/data/channel-meta.json",
        "https://raw.githubusercontent.com/chadyi/StudyOnTV/main/data/channel-meta.json"
    )

    private val rng = SecureRandom()
    private val fetchLock = Any()

    @Volatile private var cached: ResolvedEndpoint? = null
    @Volatile private var lastFetchedAt: Long = 0L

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

    fun decodeKey(rawKey: String = BuildConfig.RELAY_ENDPOINT_KEY): ByteArray? {
        val clean = rawKey.trim()
        if (clean.isEmpty()) return null
        if (clean.length == 64 && clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            val out = ByteArray(32)
            for (i in 0 until 32) {
                out[i] = clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return out
        }
        val urlDecoded = ParentRemoteCrypto.decodeBase64Url(clean)
        if (urlDecoded != null && urlDecoded.size == 32) return urlDecoded
        val stdDecoded = ParentRemoteCrypto.decodeBase64(clean)
        if (stdDecoded != null && stdDecoded.size == 32) return stdDecoded
        return null
    }

    fun encryptEnvelope(plaintextJson: String, keyBytes: ByteArray, kid: String = "k1"): String {
        require(keyBytes.size == 32) { "endpoint key must be 32 bytes" }
        val cleanKid = kid.trim().ifEmpty { "k1" }
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("$AAD_PREFIX:v1:$cleanKid".toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(plaintextJson.toByteArray(Charsets.UTF_8))
        return JSONObject()
            .put("v", 1)
            .put("alg", "A256GCM")
            .put("kid", cleanKid)
            .put("iv", ParentRemoteCrypto.encodeBase64Url(iv))
            .put("ct", ParentRemoteCrypto.encodeBase64Url(sealed))
            .toString()
    }

    fun decryptEnvelope(
        envelopeJson: String,
        keyBytes: ByteArray,
        source: String = ""
    ): ResolvedEndpoint? {
        if (keyBytes.size != 32 || envelopeJson.isBlank()) return null
        return try {
            val env = JSONObject(envelopeJson)
            if (env.optInt("v", 0) != 1) return null
            if (!env.optString("alg").equals("A256GCM", ignoreCase = true)) return null
            val kid = env.optString("kid").trim().ifEmpty { "k1" }
            val iv = ParentRemoteCrypto.decodeBase64Url(env.optString("iv")) ?: return null
            val ct = ParentRemoteCrypto.decodeBase64Url(env.optString("ct")) ?: return null
            if (iv.size != 12 || ct.size < 16) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            cipher.updateAAD("$AAD_PREFIX:v1:$kid".toByteArray(Charsets.UTF_8))
            val plainBytes = cipher.doFinal(ct)
            parsePlaintext(String(plainBytes, Charsets.UTF_8), source)
        } catch (_: Exception) {
            null
        }
    }

    private fun parsePlaintext(plaintextJson: String, source: String): ResolvedEndpoint? {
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

    fun current(): ResolvedEndpoint? = cached

    fun currentDefaultRelayUrl(): String {
        val cur = cached
        if (cur != null) {
            if (cur.relayUrl.isNotEmpty()) return cur.relayUrl
            if (cur.maintenance) return ""
        }
        return ParentRemoteCrypto.DEFAULT_RELAY_URL
    }

    fun usesOfficialRelay(rawPairCode: String, parsedRelayUrl: String): Boolean {
        val trimmed = rawPairCode.trim()
        val rest = if (trimmed.startsWith(ParentRemoteCrypto.PAIR_PREFIX)) {
            trimmed.substring(ParentRemoteCrypto.PAIR_PREFIX.length)
        } else trimmed
        if (!rest.contains('@')) return true
        val norm = ParentRemoteCrypto.normalizeRelayUrl(parsedRelayUrl, defaultRelayUrl = "").orEmpty()
        if (norm.isEmpty()) return true
        if (ParentRemoteCrypto.DEFAULT_RELAY_URL.isNotEmpty() && norm == ParentRemoteCrypto.DEFAULT_RELAY_URL) return true
        val cur = cached ?: return false
        return norm == cur.relayUrl || norm in cur.retiredUrls || norm in cur.fallbackUrls
    }

    fun resolveForPair(rawPairCode: String, parsedRelayUrl: String): TargetResolution {
        val official = usesOfficialRelay(rawPairCode, parsedRelayUrl)
        if (!official) {
            return TargetResolution(relayUrl = parsedRelayUrl, maintenanceMessage = null, usingOfficial = false)
        }
        val cur = cached
        if (cur != null && cur.maintenance) {
            return TargetResolution(relayUrl = "", maintenanceMessage = cur.maintenanceMessage, usingOfficial = true)
        }
        val effective = currentDefaultRelayUrl().ifEmpty { parsedRelayUrl }
        return TargetResolution(relayUrl = effective, maintenanceMessage = null, usingOfficial = true)
    }

    fun loadCached(bridge: ParentHostBridge, keyRaw: String = BuildConfig.RELAY_ENDPOINT_KEY): ResolvedEndpoint? {
        if (bridge.env.localOnly) {
            cached = null
            return null
        }
        val keyBytes = decodeKey(keyRaw) ?: return cached
        val raw = bridge.kvGet(KV_CACHE_KEY)
        if (raw.isBlank()) return cached
        val parsed = decryptEnvelope(raw, keyBytes, source = "cache") ?: return cached
        cached = parsed
        return parsed
    }

    fun refresh(
        bridge: ParentHostBridge,
        force: Boolean = false,
        keyRaw: String = BuildConfig.RELAY_ENDPOINT_KEY,
        urls: List<String> = CDN_URLS
    ): Boolean {
        if (bridge.env.localOnly) return false
        val keyBytes = decodeKey(keyRaw) ?: return false
        val now = System.currentTimeMillis()
        val minInterval = if (force) FORCE_COOLDOWN_MS else CACHE_TTL_MS
        if (lastFetchedAt > 0L && now - lastFetchedAt < minInterval) return false

        synchronized(fetchLock) {
            val freshNow = System.currentTimeMillis()
            if (lastFetchedAt > 0L && freshNow - lastFetchedAt < minInterval) return false
            lastFetchedAt = freshNow
            for (url in urls) {
                val rawResp = try {
                    val req = JSONObject()
                        .put("method", "GET")
                        .put("url", url)
                        .put("timeoutMs", 5_000)
                        .toString()
                    bridge.httpRequest(req)
                } catch (_: Exception) {
                    ""
                }
                if (rawResp.isBlank()) continue
                val respObj = try { JSONObject(rawResp) } catch (_: Exception) { continue }
                if (!respObj.optBoolean("ok", false) || respObj.optInt("status", 0) !in 200..299) continue
                val body = respObj.optString("body").trim()
                val resolved = decryptEnvelope(body, keyBytes, source = url) ?: continue
                val prev = cached
                cached = resolved
                bridge.kvSet(KV_CACHE_KEY, body)
                val changed = prev == null ||
                    prev.relayUrl != resolved.relayUrl ||
                    prev.maintenance != resolved.maintenance ||
                    prev.maintenanceMessage != resolved.maintenanceMessage
                if (changed) {
                    bridge.log(
                        "info",
                        "ParentRelay",
                        "endpoint updated via $url maintenance=${resolved.maintenance} hasUrl=${resolved.relayUrl.isNotEmpty()}"
                    )
                }
                return changed
            }
            return false
        }
    }

    fun refreshAsync(bridge: ParentHostBridge, force: Boolean = false) {
        if (bridge.env.localOnly || decodeKey() == null) return
        Thread {
            try { refresh(bridge, force = force) } catch (_: Throwable) { }
        }.apply { isDaemon = true; name = "sotv-par-endpoint" }.start()
    }

    fun resetForTest(endpoint: ResolvedEndpoint? = null) {
        cached = endpoint
        lastFetchedAt = 0L
    }
}
