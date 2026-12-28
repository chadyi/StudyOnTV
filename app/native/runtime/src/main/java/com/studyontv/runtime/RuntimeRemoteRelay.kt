package com.studyontv.runtime

import com.studyontv.host.HostBridge
import com.studyontv.host.HostWebSocket
import com.studyontv.host.HostWebSocketListener
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * 电视/平板端反向加密中继客户端（运行在 `:runtime` 内，支持原地热更新）。
 * 密钥保存在 `rt_secret_remote_relay`（自动被备份导出与多设备同步脱敏过滤），
 * EU 仅本地隐私版（localOnly = true）严格禁用且绝不外联。
 */
object RuntimeRemoteRelay {
    const val MAINTENANCE_MESSAGE = "正在维护中，请稍后再试。"
    private const val KV_KEY = "rt_secret_remote_relay"
    private const val HEARTBEAT_SEC = 30L
    private const val STALE_MS = 95_000L
    private const val PENDING_REQ_TTL_MS = 45_000L
    private const val PARENT_SID_TTL_MS = 20L * 60L * 1000L
    private const val EVENT_COALESCE_MS = 1_500L
    private const val INTERNET_CHECK_TTL_MS = 20_000L
    private val INTERNET_PROBE_URLS = listOf(
        "https://connect.rom.miui.com/generate_204",
        "https://www.baidu.com"
    )

    private enum class RelayFailureKind {
        DEFINITE_SERVER,
        POSSIBLE_UNREACHABLE,
        OTHER
    }

    private data class RelayConfig(
        val enabled: Boolean,
        val relayUrl: String,
        val keyBase64Url: String,
        val everConnected: Boolean = false,
        val customUrl: Boolean? = null
    )

    private class PendingUpload(
        val method: String,
        val path: String,
        val contentType: String,
        val gzipped: Boolean,
        val totalChunks: Int,
        val createdAt: Long = System.currentTimeMillis()
    ) {
        val chunks = arrayOfNulls<ByteArray>(totalChunks)
        var received = 0
    }

    private val lock = Any()
    private val internetCheckLock = Any()
    @Volatile private var lastInternetCheckAt: Long = 0L
    @Volatile private var lastInternetCheckOk: Boolean = false
    @Volatile private var bridge: HostBridge? = null
    @Volatile private var config: RelayConfig = RelayConfig(false, RemoteRelayCrypto.DEFAULT_RELAY_URL, "")
    @Volatile private var derived: RemoteRelayCrypto.DerivedKeys? = null
    @Volatile private var activeLinkKey: ByteArray? = null
    @Volatile private var activeWs: HostWebSocket? = null
    @Volatile private var state: String = "disabled"
    @Volatile private var lastError: String = ""
    @Volatile private var connectedAt: Long = 0L
    @Volatile private var lastActivityAt: Long = 0L
    @Volatile private var onlineParents: Int = 0
    @Volatile private var cachedUiHash: String? = null
    @Volatile private var parentRegistry: RuntimeParentRegistry? = null
    @Volatile private var remoteAudit: RuntimeRemoteAudit? = null

    private val generation = AtomicLong(0L)
    private val lastEventPushAt = AtomicLong(0L)
    private val backoffSec = AtomicInteger(2)
    private val pendingUploads = ConcurrentHashMap<String, PendingUpload>()
    private val activeParentSids = ConcurrentHashMap<String, Long>()

    private var scheduler: ScheduledExecutorService? = null
    private var workerPool = Executors.newCachedThreadPool { r ->
        Thread(r, "sotv-relay-dispatch").apply { isDaemon = true }
    }
    private var reconnectTask: ScheduledFuture<*>? = null
    private var heartbeatTask: ScheduledFuture<*>? = null

    fun start(hostBridge: HostBridge) {
        // 提前加载断线重连与探测任务类，避免热更替换旧包后后台回调才首次加载匿名 Lambda 触发 NoClassDefFoundError
        ReconnectTask::class.java
        RefreshEndpointTask::class.java
        InternetCheckTask::class.java
        synchronized(lock) {
            bridge = hostBridge
            if (scheduler == null || scheduler?.isShutdown == true) {
                scheduler = Executors.newSingleThreadScheduledExecutor { r ->
                    Thread(r, "sotv-relay-sched").apply { isDaemon = true }
                }
            }
            if (workerPool.isShutdown) {
                workerPool = Executors.newCachedThreadPool { r ->
                    Thread(r, "sotv-relay-dispatch").apply { isDaemon = true }
                }
            }
            RelayEndpointConfig.loadCached(hostBridge)
            config = loadConfig(hostBridge)
            if (!hostBridge.env.localOnly) {
                workerPool.execute {
                    if (RelayEndpointConfig.refresh(hostBridge, force = false)) {
                        onEndpointRefreshed(hostBridge)
                    }
                }
            }
            if (hostBridge.env.localOnly || !config.enabled || config.keyBase64Url.isEmpty()) {
                disconnectLocked("disabled", "")
                return
            }
            connectLocked(resetBackoff = true)
        }
    }

    private fun onEndpointRefreshed(hostBridge: HostBridge) {
        synchronized(lock) {
            if (bridge !== hostBridge || !config.enabled || hostBridge.env.localOnly) return
            val target = RelayEndpointConfig.resolveTarget(config.relayUrl, config.customUrl)
            if (!target.usingOfficial) return
            if (target.maintenanceMessage != null) {
                if (state != "error" || lastError != target.maintenanceMessage || activeWs != null) {
                    connectLocked(resetBackoff = false)
                }
                return
            }
            if (target.relayUrl.isNotEmpty() && (activeWs == null || target.relayUrl != config.relayUrl)) {
                if (target.relayUrl != config.relayUrl) {
                    config = config.copy(relayUrl = target.relayUrl, customUrl = false)
                    saveConfig(hostBridge, config)
                }
                connectLocked(resetBackoff = true)
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            disconnectLocked("disabled", "")
            bridge = null
            pendingUploads.clear()
            try { scheduler?.shutdownNow() } catch (_: Exception) { }
            scheduler = null
            try { workerPool.shutdownNow() } catch (_: Exception) { }
        }
    }

    private fun registryFor(hostBridge: HostBridge): RuntimeParentRegistry {
        parentRegistry?.let { return it }
        synchronized(lock) {
            parentRegistry?.let { return it }
            return RuntimeParentRegistry(hostBridge).also { parentRegistry = it }
        }
    }

    private fun auditFor(hostBridge: HostBridge): RuntimeRemoteAudit {
        remoteAudit?.let { return it }
        synchronized(lock) {
            remoteAudit?.let { return it }
            return RuntimeRemoteAudit(hostBridge).also { remoteAudit = it }
        }
    }

    fun handleApi(request: RuntimeApiRequest, hostBridge: HostBridge?): RuntimeApiResponse? {
        val path = request.path
        if (path != "/api/remote-relay" && path != "/api/remote-relay/parents" &&
            path != "/api/remote-relay/parents/revoke" && path != "/api/remote-relay/audit"
        ) return null
        if (hostBridge == null) return RuntimeApiResponse(503, """{"error":"runtime_not_ready"}""")
        if (!request.isParent) return RuntimeApiResponse(403, """{"error":"forbidden"}""")
        if (path == "/api/remote-relay/audit") {
            if (request.method != "GET") return RuntimeApiResponse(405, """{"error":"method_not_allowed"}""")
            if (hostBridge.env.localOnly) {
                return RuntimeApiResponse(403, """{"error":"local_only","message":"仅本地隐私版不支持远程中继"}""")
            }
            return RuntimeApiResponse(200, auditFor(hostBridge).snapshotJson().toString())
        }

        if (path == "/api/remote-relay/parents") {
            if (request.method == "GET") {
                return RuntimeApiResponse(200, registryFor(hostBridge).snapshotJson().toString())
            }
            if (request.method == "POST") {
                if (hostBridge.env.localOnly) {
                    return RuntimeApiResponse(403, """{"error":"local_only","message":"仅本地隐私版不支持远程中继"}""")
                }
                val body = try { JSONObject(request.body.ifBlank { "{}" }) } catch (_: Exception) {
                    return RuntimeApiResponse(400, """{"error":"invalid_json"}""")
                }
                val registry = registryFor(hostBridge)
                val targetId = body.optString("deviceId").trim()
                val targetName = body.optString("name").trim()
                val err = registry.registerByAdmin(targetId, targetName, body.optString("publicKey").trim())
                val actor = RuntimeRemoteAudit.currentActor() ?: RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_LAN)
                auditFor(hostBridge).recordPairing(
                    action = "register",
                    success = err == null,
                    actor = actor,
                    targetId = targetId,
                    targetName = if (err == null) registry.nameOf(targetId) else targetName,
                    reason = err.orEmpty()
                )
                if (err != null) return RuntimeApiResponse(400, JSONObject().put("error", err).toString())
                return RuntimeApiResponse(200, registry.snapshotJson().toString())
            }
            return RuntimeApiResponse(405, """{"error":"method_not_allowed"}""")
        }
        if (path == "/api/remote-relay/parents/revoke") {
            if (request.method != "POST") return RuntimeApiResponse(405, """{"error":"method_not_allowed"}""")
            if (hostBridge.env.localOnly) {
                return RuntimeApiResponse(403, """{"error":"local_only","message":"仅本地隐私版不支持远程中继"}""")
            }
            val body = try { JSONObject(request.body.ifBlank { "{}" }) } catch (_: Exception) {
                return RuntimeApiResponse(400, """{"error":"invalid_json"}""")
            }
            val id = body.optString("deviceId").trim()
            if (id.isEmpty()) return RuntimeApiResponse(400, """{"error":"device_id_required"}""")
            val registry = registryFor(hostBridge)
            val targetName = registry.nameOf(id)
            val removed = registry.revoke(id)
            val actor = RuntimeRemoteAudit.currentActor() ?: RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_LAN)
            auditFor(hostBridge).recordPairing(
                action = "revoke",
                success = removed,
                actor = actor,
                targetId = id,
                targetName = targetName,
                reason = if (removed) "" else "not_found",
                status = if (removed) 200 else 404
            )
            // 撤销立即生效：清掉进行中的上传和所有现有 P2P 会话，后续请求重新校验长期证明。
            pendingUploads.clear()
            RuntimeP2pHost.reset()
            return RuntimeApiResponse(200, registry.snapshotJson().toString())
        }

        if (request.method == "GET") {
            synchronized(lock) {
                if (bridge == null) start(hostBridge)
                return RuntimeApiResponse(200, statusJson(hostBridge).toString())
            }
        }
        if (request.method == "PUT") {
            if (hostBridge.env.localOnly) {
                return RuntimeApiResponse(403, """{"error":"local_only","message":"仅本地隐私版不支持远程中继"}""")
            }
            val body = try { JSONObject(request.body.ifBlank { "{}" }) } catch (_: Exception) {
                return RuntimeApiResponse(400, """{"error":"invalid_json"}""")
            }
            synchronized(lock) {
                if (bridge == null) start(hostBridge)
                val current = loadConfig(hostBridge)
                val nextEnabled = if (body.has("enabled")) body.optBoolean("enabled", current.enabled) else current.enabled
                val defaultRelay = RelayEndpointConfig.currentDefaultRelayUrl().ifEmpty {
                    RelayEndpointConfig.refresh(hostBridge, force = true)
                    RelayEndpointConfig.currentDefaultRelayUrl()
                }
                val nextCustomUrl: Boolean
                val nextUrl: String
                if (body.has("relayUrl")) {
                    val rawUrl = body.optString("relayUrl").trim()
                    if (rawUrl.isEmpty()) {
                        nextUrl = defaultRelay
                        nextCustomUrl = false
                    } else {
                        val norm = RemoteRelayCrypto.normalizeRelayUrl(rawUrl, defaultRelay)
                            ?: return RuntimeApiResponse(400, """{"error":"invalid_relay_url","message":"中继地址需以 ws:// 或 wss:// 开头"}""")
                        nextUrl = norm
                        nextCustomUrl = !RelayEndpointConfig.isOfficialUrl(norm, customUrl = null)
                    }
                } else {
                    val keepOfficial = RelayEndpointConfig.isOfficialUrl(current.relayUrl, current.customUrl)
                    nextCustomUrl = !keepOfficial
                    nextUrl = if (keepOfficial) defaultRelay.ifEmpty { current.relayUrl } else current.relayUrl
                }
                val inOfficialMaintenance = !nextCustomUrl && RelayEndpointConfig.current()?.maintenance == true
                if (nextEnabled && nextUrl.isEmpty() && !inOfficialMaintenance) {
                    return RuntimeApiResponse(400, """{"error":"relay_url_required","message":"未配置中继服务器地址"}""")
                }
                val resetKey = body.optBoolean("resetKey", false)
                val nextKey = when {
                    resetKey -> RemoteRelayCrypto.generateKeyBase64Url()
                    current.keyBase64Url.isNotEmpty() -> current.keyBase64Url
                    nextEnabled -> RemoteRelayCrypto.generateKeyBase64Url()
                    else -> ""
                }
                val keepEverConnected = current.everConnected && !resetKey && (nextUrl == current.relayUrl || !nextCustomUrl)
                val updated = RelayConfig(nextEnabled, nextUrl, nextKey, keepEverConnected, nextCustomUrl)
                saveConfig(hostBridge, updated)
                config = updated
                val actor = RuntimeRemoteAudit.currentActor() ?: RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_LAN)
                val configAction = when {
                    resetKey -> "reset_key"
                    nextUrl != current.relayUrl || nextCustomUrl != current.customUrl -> "relay_url"
                    nextEnabled && !current.enabled -> "enable"
                    !nextEnabled && current.enabled -> "disable"
                    else -> "update"
                }
                auditFor(hostBridge).recordConfig(configAction, actor)
                val respBody = statusJson(hostBridge).toString()
                if (updated.enabled && updated.keyBase64Url.isNotEmpty()) {
                    // 先立刻置为连接中并返回 200，建连放到后台线程，避免开关点击后等待握手卡顿
                    state = "connecting"
                    lastError = ""
                    val okBody = statusJson(hostBridge).toString()
                    val expectedKey = updated.keyBase64Url
                    val expectedUrl = updated.relayUrl
                    workerPool.execute {
                        synchronized(lock) {
                            if (config.enabled && config.keyBase64Url == expectedKey && config.relayUrl == expectedUrl) {
                                connectLocked(resetBackoff = true)
                            }
                        }
                    }
                    return RuntimeApiResponse(200, okBody)
                } else {
                    // 若家长正经远程隧道关闭开关，留 300ms 让 200 响应先发回再断线
                    val hadWs = activeWs != null
                    state = "disabled"
                    lastError = ""
                    val offBody = statusJson(hostBridge).toString()
                    if (hadWs && scheduler != null && scheduler?.isShutdown == false) {
                        val expectedGen = generation.get()
                        scheduler?.schedule({
                            synchronized(lock) {
                                if (generation.get() == expectedGen && !config.enabled) {
                                    disconnectLocked("disabled", "")
                                }
                            }
                        }, 300, TimeUnit.MILLISECONDS)
                    } else {
                        disconnectLocked("disabled", "")
                    }
                    return RuntimeApiResponse(200, if (offBody.isNotEmpty()) offBody else respBody)
                }
            }
        }
        return RuntimeApiResponse(405, """{"error":"method_not_allowed"}""")
    }

    private fun statusJson(hostBridge: HostBridge): JSONObject {
        val localOnly = hostBridge.env.localOnly
        val cfg = config
        val target = RelayEndpointConfig.resolveTarget(cfg.relayUrl, cfg.customUrl)
        val defaultUrl = RelayEndpointConfig.currentDefaultRelayUrl()
        val displayUrl = if (target.usingOfficial) defaultUrl else target.relayUrl
        val pairCode = if (!localOnly && cfg.enabled && cfg.keyBase64Url.isNotEmpty()) {
            if (target.usingOfficial) {
                "${RemoteRelayCrypto.PAIR_PREFIX}${cfg.keyBase64Url}"
            } else if (target.relayUrl.isNotEmpty()) {
                RemoteRelayCrypto.formatPairCode(cfg.keyBase64Url, target.relayUrl, defaultUrl)
            } else ""
        } else ""
        return JSONObject()
            .put("localOnly", localOnly)
            .put("enabled", !localOnly && cfg.enabled)
            .put("relayUrl", displayUrl)
            .put("defaultRelayUrl", defaultUrl)
            .put("maintenance", !localOnly && target.maintenanceMessage != null)
            .put("pairCode", pairCode)
            .put("status", if (localOnly) "disabled" else state)
            .put("connectedAt", connectedAt)
            .put("lastError", lastError)
            .put("onlineParents", onlineParents)
    }

    private fun loadConfig(hostBridge: HostBridge): RelayConfig {
        val defaultUrl = RelayEndpointConfig.currentDefaultRelayUrl()
        val raw = hostBridge.kvGet(KV_KEY, childScoped = false)
        if (raw.isBlank()) return RelayConfig(false, defaultUrl, "", customUrl = false)
        return try {
            val obj = JSONObject(raw)
            val enabled = obj.optBoolean("enabled", false)
            val customUrl: Boolean? = if (obj.has("customUrl")) obj.optBoolean("customUrl", false) else null
            val storedUrl = RemoteRelayCrypto.normalizeRelayUrl(obj.optString("relayUrl"), defaultRelayUrl = "").orEmpty()
            val effectiveUrl = if (RelayEndpointConfig.isOfficialUrl(storedUrl, customUrl)) {
                defaultUrl.ifEmpty { storedUrl }
            } else storedUrl
            val key = obj.optString("key").trim()
            val validKey = if (RemoteRelayCrypto.decodeBase64Url(key)?.size == 32) key else ""
            val everConnected = obj.optBoolean("everConnected", false)
            val canStayEnabled = validKey.isNotEmpty() && (effectiveUrl.isNotEmpty() || RelayEndpointConfig.isOfficialUrl(storedUrl, customUrl))
            RelayConfig(enabled && canStayEnabled, effectiveUrl, validKey, everConnected && validKey.isNotEmpty(), customUrl)
        } catch (_: Exception) {
            RelayConfig(false, defaultUrl, "", customUrl = false)
        }
    }

    private fun saveConfig(hostBridge: HostBridge, cfg: RelayConfig) {
        val json = JSONObject()
            .put("enabled", cfg.enabled)
            .put("relayUrl", cfg.relayUrl)
            .put("key", cfg.keyBase64Url)
            .put("everConnected", cfg.everConnected)
        if (cfg.customUrl != null) json.put("customUrl", cfg.customUrl)
        hostBridge.kvSet(KV_KEY, json.toString(), childScoped = false)
    }

    private fun disconnectLocked(newState: String, errorMsg: String) {
        generation.incrementAndGet()
        reconnectTask?.cancel(false)
        reconnectTask = null
        heartbeatTask?.cancel(false)
        heartbeatTask = null
        val old = activeWs
        activeWs = null
        derived = null
        activeLinkKey = null
        state = newState
        lastError = errorMsg
        connectedAt = 0L
        onlineParents = 0
        pendingUploads.clear()
        activeParentSids.clear()
        RuntimeP2pHost.reset()
        try { old?.close(1000, "stop") } catch (_: Exception) { }
    }

    private fun connectLocked(resetBackoff: Boolean) {
        val hostBridge = bridge ?: return
        if (hostBridge.env.localOnly || !config.enabled) return
        val rawKey = RemoteRelayCrypto.decodeBase64Url(config.keyBase64Url) ?: return
        if (rawKey.size != 32) return
        val target = RelayEndpointConfig.resolveTarget(config.relayUrl, config.customUrl)
        val gen = generation.incrementAndGet()
        reconnectTask?.cancel(false)
        reconnectTask = null
        heartbeatTask?.cancel(false)
        heartbeatTask = null
        try { activeWs?.close(1000, "reconnect") } catch (_: Exception) { }
        activeWs = null
        activeLinkKey = null
        connectedAt = 0L
        onlineParents = 0
        activeParentSids.clear()
        RuntimeP2pHost.reset()
        if (target.maintenanceMessage != null || target.relayUrl.isEmpty()) {
            state = "error"
            lastError = target.maintenanceMessage ?: MAINTENANCE_MESSAGE
            if (target.usingOfficial && !workerPool.isShutdown) {
                workerPool.execute {
                    if (RelayEndpointConfig.refresh(hostBridge, force = true)) {
                        onEndpointRefreshed(hostBridge)
                    }
                }
            }
            scheduleReconnectLocked(gen, minDelaySec = 60L)
            return
        }
        val keys = RemoteRelayCrypto.deriveKeys(rawKey)
        val preserveMaintenance = !resetBackoff && state == "error" && lastError == MAINTENANCE_MESSAGE
        derived = keys
        if (!preserveMaintenance) {
            state = "connecting"
            lastError = ""
        }
        if (resetBackoff) backoffSec.set(2)

        val relayUrl = target.relayUrl
        val ecdh = RemoteRelayCrypto.EphemeralEcdh()
        val wsReady = java.util.concurrent.CountDownLatch(1)
        val listener = object : HostWebSocketListener {
            override fun onOpen() {
                try {
                    try { wsReady.await(3, TimeUnit.SECONDS) } catch (_: InterruptedException) { return }
                    if (generation.get() != gen) return
                    lastActivityAt = System.currentTimeMillis()
                    val reg = JSONObject()
                        .put("t", "reg")
                        .put("role", "device")
                        .put("room", keys.roomId)
                        .put("devAuth", keys.devAuth)
                        .put("parAuthHash", keys.parAuthHash)
                        .put("pub", ecdh.publicKeyBase64)
                        .toString()
                    activeWs?.sendText(reg)
                } catch (_: Throwable) { }
            }

            override fun onText(text: String) {
                try {
                    if (generation.get() != gen) return
                    lastActivityAt = System.currentTimeMillis()
                    handleWireText(gen, keys, ecdh, text)
                } catch (_: Throwable) { }
            }

            override fun onClosed(code: Int, reason: String) {
                try {
                    if (generation.get() != gen) return
                    onSocketLost(gen, if (code == 4001) "连接已被新会话接管" else reason.ifBlank { "连接已断开" })
                } catch (_: Throwable) { }
            }

            override fun onFailure(message: String) {
                try {
                    if (generation.get() != gen) return
                    onSocketLost(gen, message.take(120))
                } catch (_: Throwable) { }
            }
        }
        val ws = hostBridge.openWebSocket(relayUrl, "{}", listener)
        if (ws == null) {
            wsReady.countDown()
            onSocketLost(gen, "无法连接中继服务器")
            return
        }
        activeWs = ws
        wsReady.countDown()
        heartbeatTask = scheduler?.scheduleAtFixedRate(
            { sendHeartbeat(gen) },
            HEARTBEAT_SEC,
            HEARTBEAT_SEC,
            TimeUnit.SECONDS
        )
    }

    private fun sendHeartbeat(gen: Long) {
        if (generation.get() != gen) return
        val ws = activeWs ?: return
        val now = System.currentTimeMillis()
        if (connectedAt > 0L && now - connectedAt > 15_000L) {
            backoffSec.set(2)
        }
        if (lastActivityAt > 0L && now - lastActivityAt > STALE_MS) {
            onSocketLost(gen, "心跳超时")
            return
        }
        cleanupExpiredUploads(now)
        if (!ws.sendText("""{"t":"ping"}""")) {
            onSocketLost(gen, "心跳发送失败")
        }
    }

    private fun classifyRelayFailure(errorMsg: String): RelayFailureKind {
        val m = errorMsg.trim().lowercase(Locale.US)
        if (m.isEmpty()) return RelayFailureKind.OTHER
        if (m.contains("local_only") || m.contains("仅本地隐私版") || m.contains("新会话接管")) {
            return RelayFailureKind.OTHER
        }
        if (m.contains("econnrefused") ||
            m.contains("connection refused") ||
            m.contains("ws handshake failed") ||
            m.contains("ws upgrade failed") ||
            m.contains("handshake eof") ||
            m.contains("header eof") ||
            m.contains(" 502") ||
            m.contains(" 503") ||
            m.contains(" 504")
        ) {
            return RelayFailureKind.DEFINITE_SERVER
        }
        if (m.contains("timed out") ||
            m.contains("timeout") ||
            m.contains("连接超时") ||
            m.contains("failed to connect") ||
            m.contains("unable to connect") ||
            m.contains("无法连接中继服务器") ||
            m.contains("ehostunreach") ||
            m.contains("enetunreach") ||
            m.contains("no route to host") ||
            m.contains("econnreset") ||
            m.contains("connection reset") ||
            m.contains("broken pipe") ||
            m.contains("connectexception") ||
            m.contains("sockettimeoutexception")
        ) {
            return RelayFailureKind.POSSIBLE_UNREACHABLE
        }
        return RelayFailureKind.OTHER
    }

    private fun checkGeneralInternet(hostBridge: HostBridge): Boolean {
        if (hostBridge.env.localOnly) return false
        val now = System.currentTimeMillis()
        if (now - lastInternetCheckAt < INTERNET_CHECK_TTL_MS) return lastInternetCheckOk
        synchronized(internetCheckLock) {
            val freshNow = System.currentTimeMillis()
            if (freshNow - lastInternetCheckAt < INTERNET_CHECK_TTL_MS) return lastInternetCheckOk
            var reachable = false
            for (url in INTERNET_PROBE_URLS) {
                val raw = try {
                    val req = JSONObject()
                        .put("method", "HEAD")
                        .put("url", url)
                        .put("timeoutMs", 1_800)
                        .toString()
                    hostBridge.httpRequest(req)
                } catch (_: Exception) { "" }
                val status = try { JSONObject(raw).optInt("status", 0) } catch (_: Exception) { 0 }
                if (status in 200..499) {
                    reachable = true
                    break
                }
            }
            lastInternetCheckAt = System.currentTimeMillis()
            lastInternetCheckOk = reachable
            return reachable
        }
    }

    private fun onSocketLost(gen: Long, reason: String) {
        var needInternetCheck: HostBridge? = null
        synchronized(lock) {
            if (generation.get() != gen) return
            heartbeatTask?.cancel(false)
            heartbeatTask = null
            try { activeWs?.close(1000, "lost") } catch (_: Exception) { }
            activeWs = null
            connectedAt = 0L
            onlineParents = 0
            activeParentSids.clear()
            RuntimeP2pHost.reset()
            val hostBridge = bridge
            if (!config.enabled || hostBridge == null || hostBridge.env.localOnly) {
                state = "disabled"
                lastError = ""
                return
            }
            val kind = if (config.everConnected) classifyRelayFailure(reason) else RelayFailureKind.OTHER
            when (kind) {
                RelayFailureKind.DEFINITE_SERVER -> {
                    state = "error"
                    lastError = MAINTENANCE_MESSAGE
                }
                RelayFailureKind.POSSIBLE_UNREACHABLE -> {
                    if (state != "error" || lastError != MAINTENANCE_MESSAGE) {
                        state = "reconnecting"
                        lastError = reason
                    }
                    needInternetCheck = hostBridge
                }
                RelayFailureKind.OTHER -> {
                    if (state != "error" || lastError != MAINTENANCE_MESSAGE) {
                        state = "reconnecting"
                        lastError = reason
                    }
                }
            }
            scheduleReconnectLocked(gen)
        }
        val currentBridge = bridge
        if (currentBridge != null && !currentBridge.env.localOnly && !workerPool.isShutdown &&
            RelayEndpointConfig.isOfficialUrl(config.relayUrl, config.customUrl)
        ) {
            try { workerPool.execute(RefreshEndpointTask(currentBridge)) } catch (_: Throwable) { }
        }
        val checkBridge = needInternetCheck
        if (checkBridge != null && !workerPool.isShutdown) {
            try { workerPool.execute(InternetCheckTask(checkBridge, gen)) } catch (_: Throwable) { }
        }
    }

    private class RefreshEndpointTask(private val hostBridge: HostBridge) : Runnable {
        override fun run() {
            try {
                if (RelayEndpointConfig.refresh(hostBridge, force = true)) {
                    onEndpointRefreshed(hostBridge)
                }
            } catch (_: Throwable) { }
        }
    }

    private class InternetCheckTask(private val hostBridge: HostBridge, private val gen: Long) : Runnable {
        override fun run() {
            try {
                if (checkGeneralInternet(hostBridge)) {
                    synchronized(lock) {
                        if (generation.get() == gen && config.enabled && config.everConnected && connectedAt == 0L) {
                            state = "error"
                            lastError = MAINTENANCE_MESSAGE
                        }
                    }
                }
            } catch (_: Throwable) { }
        }
    }

    private class ReconnectTask(private val expectedGen: Long) : Runnable {
        override fun run() {
            try {
                synchronized(lock) {
                    if (generation.get() == expectedGen && config.enabled && bridge?.env?.localOnly == false) {
                        connectLocked(resetBackoff = false)
                    }
                }
            } catch (_: Throwable) { }
        }
    }

    private fun scheduleReconnectLocked(expectedGen: Long, minDelaySec: Long = 0L) {
        reconnectTask?.cancel(false)
        // Android 5/6 (API 21-23) 不存在 java.util.function.IntUnaryOperator，禁止用 AtomicInteger.getAndUpdate
        var cur = backoffSec.get()
        while (!backoffSec.compareAndSet(cur, (cur * 2).coerceAtMost(30))) {
            cur = backoffSec.get()
        }
        val computed = cur.toLong()
        val delay = if (minDelaySec > computed) minDelaySec else computed
        val sched = scheduler ?: return
        if (sched.isShutdown) return
        reconnectTask = try {
            sched.schedule(ReconnectTask(expectedGen), delay, TimeUnit.SECONDS)
        } catch (_: Throwable) {
            null
        }
    }

    private fun handleWireText(
        gen: Long,
        keys: RemoteRelayCrypto.DerivedKeys,
        ecdh: RemoteRelayCrypto.EphemeralEcdh,
        text: String
    ) {
        val env = try { JSONObject(text) } catch (_: Exception) { return }
        when (env.optString("t")) {
            "ready" -> {
                val linkKey = ecdh.deriveLinkKey(keys.roomId, env.optString("pub"))
                if (linkKey == null) {
                    onSocketLost(gen, "密钥协商失败")
                    return
                }
                activeLinkKey = linkKey
                state = "connected"
                lastError = ""
                connectedAt = System.currentTimeMillis()
                onlineParents = env.optInt("parents", 0).coerceAtLeast(0)
                synchronized(lock) {
                    if (!config.everConnected) {
                        config = config.copy(everConnected = true)
                        bridge?.let { saveConfig(it, config) }
                    }
                }
                bridge?.log("info", "RemoteRelay", "connected to ${config.relayUrl}")
            }
            "peer" -> {
                val online = env.optBoolean("online", false)
                onlineParents = (onlineParents + if (online) 1 else -1).coerceAtLeast(0)
                if (onlineParents == 0) activeParentSids.clear()
            }
            "err" -> {
                val code = env.optString("code", "relay_error")
                onSocketLost(gen, code)
            }
            "msg" -> {
                val linkKey = activeLinkKey ?: return
                val sid = env.optString("sid").trim()
                val cipher = env.optString("d")
                if (sid.isEmpty() || cipher.isEmpty()) return
                activeParentSids[sid] = System.currentTimeMillis()
                val plain = RemoteRelayCrypto.decrypt(linkKey, keys.roomId, "s2c", cipher) ?: return
                val inner = try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { return }
                // 首次登记必须先于同一连接上的业务请求完成，避免新家长端首页请求抢跑被拒。
                if (inner.optString("k") == "enroll") {
                    val hostBridge = bridge ?: return
                    if (gen == generation.get()) {
                        val registry = registryFor(hostBridge)
                        val deviceId = inner.optString("pd").trim()
                        val ok = registry.enrollFromMessage(inner)
                        val name = if (ok) registry.nameOf(deviceId) else ""
                        auditFor(hostBridge).recordPairing(
                            action = "enroll",
                            success = ok,
                            actor = RemoteAuditActor(RuntimeRemoteAudit.CHANNEL_RELAY, deviceId, name),
                            targetId = deviceId,
                            targetName = name,
                            reason = if (ok) "" else "rejected",
                            status = if (ok) 200 else 403
                        )
                    }
                    return
                }
                workerPool.execute { dispatchInnerMessage(gen, keys, linkKey, sid, inner) }
            }
        }
    }

    private fun dispatchInnerMessage(
        gen: Long,
        keys: RemoteRelayCrypto.DerivedKeys,
        linkKey: ByteArray,
        sid: String,
        inner: JSONObject
    ) {
        val hostBridge = bridge ?: return
        val reqId = inner.optString("id").trim()
        if (reqId.isEmpty() || reqId.length > 64) return
        val kind = inner.optString("k")
        if (kind == "enroll") {
            registryFor(hostBridge).enrollFromMessage(inner)
            return
        }
        var auditActor: RemoteAuditActor? = null
        if (kind == "req" || kind == "p2p") {
            val auth = registryFor(hostBridge).authorize(kind, inner, keys.roomId, linkKey)
            if (!auth.allowed) {
                auditFor(hostBridge).recordAuthFailure(
                    kind = kind,
                    method = if (kind == "req") inner.optString("m", "GET") else "P2P",
                    rawPath = if (kind == "req") inner.optString("p", "") else "p2p_offer",
                    reason = auth.reason,
                    actorId = inner.optString("pd", ""),
                    actorName = auth.name.orEmpty()
                )
                if (kind == "req") {
                    val body = JSONObject()
                        .put("error", "parent_unauthorized")
                        .put("message", "该家长端已被移除或未获得授权")
                        .toString()
                        .toByteArray(Charsets.UTF_8)
                    sendChunkedResponse(gen, keys, sid, reqId, 403, "application/json; charset=utf-8", body)
                }
                return
            }
            auditActor = RemoteAuditActor(
                channel = if (kind == "p2p") RuntimeRemoteAudit.CHANNEL_P2P else RuntimeRemoteAudit.CHANNEL_RELAY,
                deviceId = auth.deviceId ?: "legacy",
                name = auth.name.orEmpty()
            )
        }
        when (kind) {
            "ping" -> {
                val hello = try {
                    val raw = hostBridge.localApi("GET", "/api/hello", "", asParent = false)
                    JSONObject(JSONObject(raw).optString("body", "{}"))
                } catch (_: Exception) { JSONObject() }
                val pong = JSONObject()
                    .put("k", "pong")
                    .put("id", reqId)
                    .put("deviceId", hello.optString("id").ifBlank { hello.optString("deviceId") })
                    .put("name", hello.optString("name").ifBlank { hello.optString("deviceName") })
                    .put("version", hello.optString("version").ifBlank { hostBridge.env.versionName })
                    .put("runtimeVersion", BuildConfig.RUNTIME_VERSION)
                    .put("isTv", hello.optBoolean("isTv", hostBridge.isTv()))
                    .put("questions", hello.optInt("questions", 0))
                val uiHash = resolveLocalUiHash(hostBridge)
                if (uiHash.isNotEmpty()) pong.put("uiHash", uiHash)
                sendEncrypted(gen, keys, sid, pong.toString().toByteArray(Charsets.UTF_8))
            }
            "req" -> RuntimeRemoteAudit.withActor(auditActor) {
                handleHttpTunnelRequest(gen, keys, sid, reqId, inner, hostBridge)
            }
            "p2p" -> {
                val linkKey = activeLinkKey ?: return
                val p2pActor = auditActor ?: RemoteAuditActor(
                    RuntimeRemoteAudit.CHANNEL_P2P, "legacy", ""
                )
                val offerCandidates = inner.optJSONArray("c")
                val generationAtOffer = gen
                RuntimeP2pHost.onOffer(
                    sid = sid,
                    p2pId = reqId,
                    offerCandidates = offerCandidates,
                    offerVersion = inner.optInt("v", 0),
                    pairKey = keys.rawKey,
                    roomId = keys.roomId,
                    isAlive = { generation.get() == generationAtOffer && activeLinkKey === linkKey },
                    sendInner = { obj ->
                        sendEncrypted(gen, keys, sid, obj.toString().toByteArray(Charsets.UTF_8))
                    },
                    executeHttp = { method, path, contentType, body ->
                        RuntimeRemoteAudit.withActor(p2pActor) {
                            executeLocalHttp(hostBridge, method, path, contentType, body)
                        }
                    },
                    sendRelayResponse = { responseId, status, contentType, body ->
                        sendChunkedResponse(gen, keys, sid, responseId, status, contentType, body)
                    },
                    log = { message ->
                        try { hostBridge.log("info", "RemoteP2p", message) } catch (_: Throwable) { }
                    }
                )
            }
        }
    }

    private fun handleHttpTunnelRequest(
        gen: Long,
        keys: RemoteRelayCrypto.DerivedKeys,
        sid: String,
        reqId: String,
        inner: JSONObject,
        hostBridge: HostBridge
    ) {
        val idx = inner.optInt("i", 0)
        val total = inner.optInt("n", 1).coerceIn(1, 128)
        val chunkBytes = RemoteRelayCrypto.decodeBase64(inner.optString("b")) ?: ByteArray(0)
        val method: String
        val path: String
        val contentType: String
        val rawBody: ByteArray

        if (total == 1) {
            method = inner.optString("m", "GET").uppercase(Locale.US)
            path = inner.optString("p", "/admin/")
            contentType = inner.optString("ct", "")
            val gz = inner.optBoolean("gz", false)
            rawBody = if (gz) RemoteRelayCrypto.gunzip(chunkBytes) ?: return else chunkBytes
        } else {
            val key = "$sid:$reqId"
            // Android 5/6 (API 21-23) 不存在 java.util.function.Function，用 putIfAbsent 替代 computeIfAbsent
            var upload = pendingUploads[key]
            if (upload == null) {
                val fresh = PendingUpload(
                    method = inner.optString("m", "POST").uppercase(Locale.US),
                    path = inner.optString("p", ""),
                    contentType = inner.optString("ct", ""),
                    gzipped = inner.optBoolean("gz", false),
                    totalChunks = total
                )
                upload = pendingUploads.putIfAbsent(key, fresh) ?: fresh
            }
            if (idx !in 0 until upload.totalChunks) return
            val completeBytes: ByteArray? = synchronized(upload) {
                if (upload.chunks[idx] == null) {
                    upload.chunks[idx] = chunkBytes
                    upload.received++
                }
                if (upload.received < upload.totalChunks) null
                else {
                    val merged = ByteArrayOutputStream()
                    for (part in upload.chunks) {
                        if (part != null) merged.write(part)
                        if (merged.size() > RemoteRelayCrypto.MAX_PAYLOAD_BYTES) return
                    }
                    merged.toByteArray()
                }
            }
            if (completeBytes == null) return
            pendingUploads.remove(key)
            method = upload.method
            path = upload.path
            contentType = upload.contentType
            rawBody = if (upload.gzipped) RemoteRelayCrypto.gunzip(completeBytes) ?: return else completeBytes
        }

        val (status, respCt, respBytes) = executeLocalHttp(hostBridge, method, path, contentType, rawBody)
        sendChunkedResponse(gen, keys, sid, reqId, status, respCt, respBytes)
        if (status in 200..299 && (method == "POST" || method == "PUT" || method == "DELETE") &&
            path.startsWith("/api/") && activeParentSids.size > 1
        ) {
            notifyStateChanged("api", excludeSid = sid)
        }
    }

    /** 是否有在线家长端正在连接远程面板，无连接时门禁 tick 零开销跳过事件推送。 */
    fun hasActiveParents(): Boolean =
        onlineParents > 0 && activeParentSids.isNotEmpty() && activeWs != null && activeLinkKey != null

    /** 向当前已连接的远程家长端推送轻量状态变更事件（约 80 字节，1.5s 合并限频），让前端降频轮询下仍秒级同步。 */
    fun notifyStateChanged(reason: String, excludeSid: String = "") {
        if (!hasActiveParents()) return
        val now = System.currentTimeMillis()
        // Android 5/6 (API 21-23) 禁止 java.util.function，使用 CAS 循环实现合并限频
        while (true) {
            val prev = lastEventPushAt.get()
            if (now - prev < EVENT_COALESCE_MS) return
            if (lastEventPushAt.compareAndSet(prev, now)) break
        }
        val gen = generation.get()
        val keys = derived ?: return
        val targets = ArrayList<String>()
        val it = activeParentSids.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (now - entry.value > PARENT_SID_TTL_MS) {
                it.remove()
            } else if (entry.key != excludeSid) {
                targets.add(entry.key)
            }
        }
        if (targets.isEmpty() || workerPool.isShutdown) return
        val payload = JSONObject()
            .put("k", "evt")
            .put("type", "state_changed")
            .put("reason", reason)
            .put("ts", now)
            .toString()
            .toByteArray(Charsets.UTF_8)
        workerPool.execute {
            for (targetSid in targets) {
                sendEncrypted(gen, keys, targetSid, payload)
            }
        }
    }

    private fun resolveLocalUiHash(hostBridge: HostBridge): String {
        cachedUiHash?.let { return it }
        return try {
            val port = try { JSONObject(hostBridge.deviceSnapshotJson()).optInt("localPort", 8099) } catch (_: Exception) { 8099 }
            val raw = hostBridge.httpRequest(
                JSONObject()
                    .put("method", "GET")
                    .put("url", "http://127.0.0.1:$port/admin/index.html")
                    .put("timeoutMs", 2_000)
                    .toString()
            )
            val body = JSONObject(raw).optString("body")
            val m = Regex("/admin/assets/index-([A-Za-z0-9_-]{6,20})\\.js").find(body)
            val hash = m?.groupValues?.getOrNull(1).orEmpty()
            if (hash.isNotEmpty()) cachedUiHash = hash
            hash
        } catch (_: Exception) {
            ""
        }
    }

    fun sanitizeTunnelPath(rawPath: String): String? {
        val trimmed = rawPath.trim()
        val mapped = if (trimmed.isEmpty() || trimmed == "/") "/admin/" else trimmed
        if (!mapped.startsWith("/") || mapped.startsWith("//") ||
            mapped.contains("..") || mapped.any { it == '\r' || it == '\n' || it == '\u0000' || it == ' ' || it == '\t' }
        ) return null
        val pathOnly = mapped.substringBefore('?')
        val allowed = pathOnly.startsWith("/api/") ||
            pathOnly == "/admin" ||
            pathOnly.startsWith("/admin/") ||
            pathOnly == "/favicon.ico"
        if (!allowed) return null
        return if (pathOnly == "/admin") "/admin/" + mapped.substring(6) else mapped
    }

    private fun executeLocalHttp(
        hostBridge: HostBridge,
        method: String,
        rawPath: String,
        contentType: String,
        bodyBytes: ByteArray
    ): Triple<Int, String, ByteArray> {
        val cleanPath = sanitizeTunnelPath(rawPath)
            ?: return Triple(400, "application/json; charset=utf-8", """{"error":"invalid_path"}""".toByteArray())
        val pathOnly = cleanPath.substringBefore('?')
        if (pathOnly.startsWith("/api/")) {
            val bodyStr = if (bodyBytes.isNotEmpty()) String(bodyBytes, Charsets.UTF_8) else ""
            val raw = hostBridge.localApi(method, cleanPath, bodyStr, asParent = true)
            val res = try { JSONObject(raw) } catch (_: Exception) {
                return Triple(502, "application/json; charset=utf-8", """{"error":"local_api_failed"}""".toByteArray())
            }
            val status = res.optInt("status", 500)
            val ct = res.optString("contentType", "application/json; charset=utf-8").ifBlank { "application/json; charset=utf-8" }
            val bytes = if (res.has("bodyBase64") && res.optString("bodyBase64").isNotEmpty()) {
                RemoteRelayCrypto.decodeBase64(res.optString("bodyBase64")) ?: ByteArray(0)
            } else {
                res.optString("body", "").toByteArray(Charsets.UTF_8)
            }
            auditFor(hostBridge).recordApi(
                actor = RuntimeRemoteAudit.currentActor(),
                method = method,
                rawPath = cleanPath,
                status = status
            )
            return Triple(status, ct, bytes)
        }
        val port = try { JSONObject(hostBridge.deviceSnapshotJson()).optInt("localPort", 8099) } catch (_: Exception) { 8099 }
        val reqObj = JSONObject()
            .put("method", if (method == "HEAD") "HEAD" else "GET")
            .put("url", "http://127.0.0.1:$port$cleanPath")
            .put("binaryResponse", true)
            .put("timeoutMs", 15_000)
        if (contentType.isNotBlank()) reqObj.put("headers", JSONObject().put("Accept", "*/*"))
        val raw = hostBridge.httpRequest(reqObj.toString())
        val res = try { JSONObject(raw) } catch (_: Exception) {
            return Triple(502, "text/plain; charset=utf-8", "bad gateway".toByteArray())
        }
        val status = res.optInt("status", 502)
        val ct = res.optJSONObject("headers")?.optString("content-type").orEmpty().ifBlank { guessMime(pathOnly) }
        val bytes = RemoteRelayCrypto.decodeBase64(res.optString("bodyBase64")) ?: ByteArray(0)
        return Triple(status, ct, bytes)
    }

    private fun sendChunkedResponse(
        gen: Long,
        keys: RemoteRelayCrypto.DerivedKeys,
        sid: String,
        reqId: String,
        status: Int,
        contentType: String,
        bodyBytes: ByteArray
    ) {
        val (wireBytes, gz) = RemoteRelayCrypto.gzipIfSmaller(bodyBytes, contentType)
        val chunkSize = RemoteRelayCrypto.CHUNK_RAW_BYTES
        val total = ((wireBytes.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
        for (i in 0 until total) {
            val start = i * chunkSize
            val end = minOf(wireBytes.size, start + chunkSize)
            val slice = if (start < end) wireBytes.copyOfRange(start, end) else ByteArray(0)
            val payload = JSONObject()
                .put("k", "res")
                .put("id", reqId)
                .put("i", i)
                .put("n", total)
                .put("b", RemoteRelayCrypto.encodeBase64(slice))
            if (i == 0) {
                payload.put("s", status).put("ct", contentType).put("gz", gz)
            }
            if (!sendEncrypted(gen, keys, sid, payload.toString().toByteArray(Charsets.UTF_8))) return
        }
    }

    private fun sendEncrypted(
        gen: Long,
        keys: RemoteRelayCrypto.DerivedKeys,
        sid: String,
        plaintext: ByteArray
    ): Boolean {
        if (generation.get() != gen) return false
        val ws = activeWs ?: return false
        val linkKey = activeLinkKey ?: return false
        val cipher = RemoteRelayCrypto.encrypt(linkKey, keys.roomId, "c2s", plaintext)
        val envelope = JSONObject()
            .put("t", "msg")
            .put("sid", sid)
            .put("d", cipher)
            .toString()
        return ws.sendText(envelope)
    }

    private fun cleanupExpiredUploads(now: Long) {
        val it = pendingUploads.entries.iterator()
        while (it.hasNext()) {
            if (now - it.next().value.createdAt > PENDING_REQ_TTL_MS) it.remove()
        }
    }

    private fun guessMime(path: String): String = when {
        path.endsWith(".html") || path.endsWith("/") -> "text/html; charset=utf-8"
        path.endsWith(".js") || path.endsWith(".mjs") -> "application/javascript; charset=utf-8"
        path.endsWith(".css") -> "text/css; charset=utf-8"
        path.endsWith(".svg") -> "image/svg+xml"
        path.endsWith(".png") -> "image/png"
        path.endsWith(".ico") -> "image/x-icon"
        path.endsWith(".json") -> "application/json; charset=utf-8"
        else -> "application/octet-stream"
    }
}
