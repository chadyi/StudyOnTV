package com.studyontv.runtime

import com.studyontv.host.HostBridge
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 动态远程中继端点配置解析与多 CDN 加密拉取器（AES-256-GCM）。
 *
 * 公开仓库仅托管 `data/channel-meta.json` 密文信封，解密密钥在构建期从本地私有配置注入；
 * 客户端经 jsDelivr / GitHub Raw 拉取并校验 GCM 认证标签后缓存到本地，换服或停服维护无需重发客户端。
 */
object RelayEndpointConfig {
    const val AAD_PREFIX = "sotv-relay-endpoint"
    private const val KV_CACHE_KEY = "rt_relay_endpoint_cache_v1"
    private const val CACHE_TTL_MS = 15L * 60L * 1000L
    private const val FORCE_COOLDOWN_MS = 15L * 1000L

    val CDN_URLS = listOf(
        "https://cdn.jsdelivr.net/gh/chadyi/StudyOnTV@main/data/channel-meta.json",
        "https://fastly.jsdelivr.net/gh/chadyi/StudyOnTV@main/data/channel-meta.json",
        "https://gcore.jsdelivr.net/gh/chadyi/StudyOnTV@main/data/channel-meta.json",
        "https://raw.githubusercontent.com/chadyi/StudyOnTV/main/data/channel-meta.json"
    )

    private val rng = SecureRandom()
    private val fetchLock = Any()
    private val monoStartNano = System.nanoTime()

    private fun defaultMonotonicMs(): Long {
        val elapsed = try { android.os.SystemClock.elapsedRealtime() } catch (_: Throwable) { 0L }
        return if (elapsed > 0L) elapsed else ((System.nanoTime() - monoStartNano) / 1_000_000L) + 1_000L
    }

    var monotonicMsProvider: () -> Long = { defaultMonotonicMs() }

    @Volatile private var cached: ResolvedEndpoint? = null
    @Volatile private var lastFetchedAt: Long = 0L

    data class ResolvedEndpoint(
        val relayUrl: String,
        val fallbackUrls: List<String> = emptyList(),
        val retiredUrls: Set<String> = emptySet(),
        val maintenance: Boolean = false,
        val maintenanceMessage: String = RuntimeRemoteRelay.MAINTENANCE_MESSAGE,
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
        val urlDecoded = RemoteRelayCrypto.decodeBase64Url(clean)
        if (urlDecoded != null && urlDecoded.size == 32) return urlDecoded
        val stdDecoded = RemoteRelayCrypto.decodeBase64(clean)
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
            .put("iv", RemoteRelayCrypto.encodeBase64Url(iv))
            .put("ct", RemoteRelayCrypto.encodeBase64Url(sealed))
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
            val iv = RemoteRelayCrypto.decodeBase64Url(env.optString("iv")) ?: return null
            val ct = RemoteRelayCrypto.decodeBase64Url(env.optString("ct")) ?: return null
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
            RemoteRelayCrypto.normalizeRelayUrl(rawRelay, defaultRelayUrl = "") ?: return null
        }
        if (!maintenance && relayUrl.isEmpty()) return null
        val fallbacks = parseUrlList(obj.optJSONArray("fallbackUrls")).filter { it != relayUrl }
        val retired = parseUrlList(obj.optJSONArray("retiredUrls")).toSet()
        val msg = obj.optString("maintenanceMessage").trim().ifEmpty { RuntimeRemoteRelay.MAINTENANCE_MESSAGE }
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
            val norm = RemoteRelayCrypto.normalizeRelayUrl(arr.optString(i), defaultRelayUrl = "")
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
        return RemoteRelayCrypto.DEFAULT_RELAY_URL
    }

    fun isOfficialUrl(storedUrl: String, customUrl: Boolean?): Boolean {
        if (customUrl == true) return false
        if (customUrl == false) return true
        val norm = RemoteRelayCrypto.normalizeRelayUrl(storedUrl, defaultRelayUrl = "").orEmpty()
        if (norm.isEmpty()) return true
        if (RemoteRelayCrypto.DEFAULT_RELAY_URL.isNotEmpty() && norm == RemoteRelayCrypto.DEFAULT_RELAY_URL) return true
        val cur = cached ?: return false
        return norm == cur.relayUrl || norm in cur.retiredUrls || norm in cur.fallbackUrls
    }

    fun resolveTarget(storedUrl: String, customUrl: Boolean?): TargetResolution {
        val official = isOfficialUrl(storedUrl, customUrl)
        if (!official) {
            val clean = RemoteRelayCrypto.normalizeRelayUrl(storedUrl, defaultRelayUrl = "").orEmpty()
            return TargetResolution(relayUrl = clean, maintenanceMessage = null, usingOfficial = false)
        }
        val cur = cached
        if (cur != null && cur.maintenance) {
            return TargetResolution(relayUrl = "", maintenanceMessage = cur.maintenanceMessage, usingOfficial = true)
        }
        val effective = currentDefaultRelayUrl()
        return TargetResolution(relayUrl = effective, maintenanceMessage = null, usingOfficial = true)
    }

    fun loadCached(bridge: HostBridge, keyRaw: String = BuildConfig.RELAY_ENDPOINT_KEY): ResolvedEndpoint? {
        if (bridge.env.localOnly) {
            cached = null
            return null
        }
        val keyBytes = decodeKey(keyRaw) ?: return cached
        val raw = bridge.kvGet(KV_CACHE_KEY, childScoped = false)
        if (raw.isBlank()) return cached
        val parsed = decryptEnvelope(raw, keyBytes, source = "cache") ?: return cached
        cached = parsed
        return parsed
    }

    internal fun isOlderThan(candidate: ResolvedEndpoint, baseline: ResolvedEndpoint): Boolean {
        val c = candidate.updatedAt.trim()
        val b = baseline.updatedAt.trim()
        if (c.isEmpty() || b.isEmpty()) return false
        return c < b
    }

    /**
     * 经宿主受控 HTTP 通道并发拉取全部 CDN 镜像，按 updatedAt 取最新版本，避免单个边缘节点残留旧缓存导致回退到已下线服务器。
     * EU 隐私版严格跳过。
     */
    fun refresh(
        bridge: HostBridge,
        force: Boolean = false,
        keyRaw: String = BuildConfig.RELAY_ENDPOINT_KEY,
        urls: List<String> = CDN_URLS
    ): Boolean {
        if (bridge.env.localOnly) return false
        val keyBytes = decodeKey(keyRaw) ?: return false
        if (urls.isEmpty()) return false
        val now = monotonicMsProvider()
        val minInterval = if (force) FORCE_COOLDOWN_MS else CACHE_TTL_MS
        if (lastFetchedAt > 0L && now >= lastFetchedAt && now - lastFetchedAt < minInterval) return false

        synchronized(fetchLock) {
            val freshNow = monotonicMsProvider()
            if (lastFetchedAt > 0L && freshNow >= lastFetchedAt && freshNow - lastFetchedAt < minInterval) return false
            lastFetchedAt = freshNow

            val results = Collections.synchronizedList(ArrayList<Pair<ResolvedEndpoint, String>>())
            val latch = CountDownLatch(urls.size)
            for (url in urls) {
                Thread({
                    try {
                        val rawResp = try {
                            val req = JSONObject()
                                .put("method", "GET")
                                .put("url", url)
                                .put("timeoutMs", 4_500)
                                .toString()
                            bridge.httpRequest(req)
                        } catch (_: Exception) {
                            ""
                        }
                        if (rawResp.isNotBlank()) {
                            val respObj = try { JSONObject(rawResp) } catch (_: Exception) { null }
                            if (respObj != null && respObj.optBoolean("ok", false) && respObj.optInt("status", 0) in 200..299) {
                                val body = respObj.optString("body").trim()
                                val resolved = decryptEnvelope(body, keyBytes, source = url)
                                if (resolved != null) results.add(resolved to body)
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }, "sotv-ep-fetch").apply { isDaemon = true }.start()
            }
            try { latch.await(5_000L, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { }

            val snapshot = synchronized(results) { ArrayList(results) }
            if (snapshot.isEmpty()) return false
            var bestPair = snapshot[0]
            for (i in 1 until snapshot.size) {
                val cand = snapshot[i]
                if (isOlderThan(bestPair.first, cand.first)) {
                    bestPair = cand
                }
            }
            val resolved = bestPair.first
            val body = bestPair.second
            val prev = cached
            if (prev != null && isOlderThan(resolved, prev)) {
                return false
            }
            cached = resolved
            bridge.kvSet(KV_CACHE_KEY, body, childScoped = false)
            val changed = prev == null ||
                prev.relayUrl != resolved.relayUrl ||
                prev.maintenance != resolved.maintenance ||
                prev.maintenanceMessage != resolved.maintenanceMessage
            if (changed) {
                bridge.log(
                    "info",
                    "RemoteRelay",
                    "endpoint updated via ${resolved.source} updatedAt=${resolved.updatedAt} maintenance=${resolved.maintenance}"
                )
            }
            return changed
        }
    }

    fun resetForTest(endpoint: ResolvedEndpoint? = null) {
        cached = endpoint
        lastFetchedAt = 0L
        monotonicMsProvider = { defaultMonotonicMs() }
    }
}
