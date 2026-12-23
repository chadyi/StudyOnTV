package com.studyontv.parent.runtime

import android.content.Context
import com.studyontv.parent.host.ParentHostBridge
import com.studyontv.parent.host.ParentHostWebSocket
import com.studyontv.parent.host.ParentHostWebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * 家长端远程设备配对存储、在线探测与本机 127.0.0.1 加密代理服务。
 * 通过 HttpOnly 随机 Cookie 隔离本机其他 App 探测，并对 Vite 内容哈希静态资源做本地磁盘缓存，
 * 让 3 Mbps 中继下远程打开后台也接近局域网体验。
 */
object ParentRemoteTunnel {
    private const val KV_REMOTE_DEVICES = "rt_remote_devices_v1"

    data class RemoteDevice(
        val id: String,
        val name: String,
        val pairCode: String,
        val relayUrl: String,
        val roomId: String,
        val version: String,
        val isTv: Boolean,
        val questions: Int,
        val lastSeenAt: Long
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("pairCode", pairCode)
            .put("relayUrl", relayUrl)
            .put("roomId", roomId)
            .put("version", version)
            .put("isTv", isTv)
            .put("questions", questions)
            .put("lastSeenAt", lastSeenAt)
    }

    data class ProbeResult(
        val ok: Boolean,
        val online: Boolean,
        val device: RemoteDevice? = null,
        val error: String = ""
    )

    fun loadSaved(bridge: ParentHostBridge): List<RemoteDevice> {
        if (bridge.env.localOnly) return emptyList()
        val raw = bridge.kvGet(KV_REMOTE_DEVICES)
        val arr = try { JSONArray(raw.ifBlank { "[]" }) } catch (_: Exception) { return emptyList() }
        val out = ArrayList<RemoteDevice>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val pairCode = o.optString("pairCode").trim()
            val parsed = ParentRemoteCrypto.parsePairCode(pairCode) ?: continue
            val keys = ParentRemoteCrypto.deriveKeys(parsed.rawKey)
            val id = o.optString("id").trim().ifEmpty { "remote:${keys.roomId.take(12)}" }
            out.add(
                RemoteDevice(
                    id = id,
                    name = o.optString("name").trim().ifEmpty { "远程设备" },
                    pairCode = parsed.normalizedCode,
                    relayUrl = parsed.relayUrl,
                    roomId = keys.roomId,
                    version = LanDeviceUpgrader.cleanVersion(o.optString("version")),
                    isTv = o.optBoolean("isTv", true),
                    questions = o.optInt("questions", 0).coerceAtLeast(0),
                    lastSeenAt = o.optLong("lastSeenAt", 0L)
                )
            )
        }
        return out
    }

    private val remoteStoreLock = Any()

    fun saveOrUpdate(bridge: ParentHostBridge, dev: RemoteDevice): List<RemoteDevice> = synchronized(remoteStoreLock) {
        val current = loadSaved(bridge)
        val idx = current.indexOfFirst { it.roomId == dev.roomId || it.id == dev.id }
        val next = if (idx >= 0) {
            val out = ArrayList<RemoteDevice>(current.size)
            for (i in current.indices) {
                val item = current[i]
                if (i == idx) out.add(dev)
                else if (item.roomId != dev.roomId && item.id != dev.id) out.add(item)
            }
            out
        } else {
            (current + dev).takeLast(16)
        }
        persistList(bridge, next)
        next
    }

    fun removeByRoomOrId(bridge: ParentHostBridge, idOrRoom: String): List<RemoteDevice> = synchronized(remoteStoreLock) {
        val next = loadSaved(bridge).filter { it.id != idOrRoom && it.roomId != idOrRoom }
        persistList(bridge, next)
        next
    }

    private fun persistList(bridge: ParentHostBridge, list: List<RemoteDevice>) {
        val arr = JSONArray()
        for (item in list) arr.put(item.toJson())
        bridge.kvSet(KV_REMOTE_DEVICES, arr.toString())
    }

    /** 探测远程配对码对应设备是否在线，并拉取加密设备信息。 */
    fun probeRemote(
        bridge: ParentHostBridge,
        rawPairCode: String,
        timeoutMs: Long = 5_000L,
        existing: RemoteDevice? = null
    ): ProbeResult {
        if (bridge.env.localOnly) return ProbeResult(ok = false, online = false, error = "仅本地隐私版不支持远程连接")
        val parsed = ParentRemoteCrypto.parsePairCode(rawPairCode)
            ?: return ProbeResult(ok = false, online = false, error = "配对码格式无效")
        val keys = ParentRemoteCrypto.deriveKeys(parsed.rawKey)
        val ecdh = ParentRemoteCrypto.EphemeralEcdh()
        val linkKeyRef = AtomicReference<ByteArray?>(null)
        val relayConfirmedOnline = AtomicBoolean(false)
        val reqId = ParentRemoteCrypto.randomHex(8)
        val latch = CountDownLatch(1)
        val resultRef = AtomicReference<ProbeResult?>(null)
        val wsRef = AtomicReference<ParentHostWebSocket?>(null)
        val wsReady = CountDownLatch(1)

        fun fallbackId(): String =
            existing?.id?.takeIf { it.isNotBlank() } ?: "remote:${keys.roomId.take(12)}"

        fun finish(res: ProbeResult) {
            if (resultRef.compareAndSet(null, res)) latch.countDown()
        }

        val ws = bridge.openWebSocket(parsed.relayUrl, "{}", object : ParentHostWebSocketListener {
            override fun onOpen() {
                try { wsReady.await(2, TimeUnit.SECONDS) } catch (_: InterruptedException) { return }
                val reg = JSONObject()
                    .put("t", "reg")
                    .put("role", "parent")
                    .put("room", keys.roomId)
                    .put("parAuth", keys.parAuth)
                    .put("pub", ecdh.publicKeyBase64)
                    .toString()
                wsRef.get()?.sendText(reg)
            }

            override fun onText(text: String) {
                val env = try { JSONObject(text) } catch (_: Exception) { return }
                when (env.optString("t")) {
                    "err" -> finish(ProbeResult(ok = false, online = false, error = env.optString("code", "auth_failed")))
                    "ready" -> {
                        val linkKey = ecdh.deriveLinkKey(keys.roomId, env.optString("pub"))
                        if (linkKey == null) {
                            finish(ProbeResult(ok = false, online = false, error = "密钥协商失败"))
                            return
                        }
                        linkKeyRef.set(linkKey)
                        if (!env.optBoolean("online", false)) {
                            finish(
                                ProbeResult(
                                    ok = true,
                                    online = false,
                                    device = existing ?: RemoteDevice(
                                        id = fallbackId(),
                                        name = "远程设备",
                                        pairCode = parsed.normalizedCode,
                                        relayUrl = parsed.relayUrl,
                                        roomId = keys.roomId,
                                        version = "",
                                        isTv = true,
                                        questions = 0,
                                        lastSeenAt = 0L
                                    )
                                )
                            )
                            return
                        }
                        relayConfirmedOnline.set(true)
                        val ping = JSONObject().put("k", "ping").put("id", reqId).toString()
                        val cipher = ParentRemoteCrypto.encrypt(linkKey, keys.roomId, "c2s", ping.toByteArray(Charsets.UTF_8))
                        wsRef.get()?.sendText(JSONObject().put("t", "msg").put("d", cipher).toString())
                    }
                    "msg" -> {
                        val linkKey = linkKeyRef.get() ?: return
                        val plain = ParentRemoteCrypto.decrypt(linkKey, keys.roomId, "s2c", env.optString("d")) ?: return
                        val obj = try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { return }
                        if (obj.optString("k") == "pong" && obj.optString("id") == reqId) {
                            val devId = obj.optString("deviceId").trim().ifEmpty { fallbackId() }
                            val devName = obj.optString("name").trim().ifEmpty { existing?.name?.takeIf { it.isNotBlank() } ?: "远程设备" }
                            val devVer = LanDeviceUpgrader.cleanVersion(obj.optString("version")).ifBlank { existing?.version.orEmpty() }
                            val devQ = obj.optInt("questions", existing?.questions ?: 0).coerceAtLeast(0)
                            val devIsTv = if (obj.has("isTv")) obj.optBoolean("isTv", existing?.isTv ?: true) else (existing?.isTv ?: true)
                            finish(
                                ProbeResult(
                                    ok = true,
                                    online = true,
                                    device = RemoteDevice(
                                        id = devId,
                                        name = devName,
                                        pairCode = parsed.normalizedCode,
                                        relayUrl = parsed.relayUrl,
                                        roomId = keys.roomId,
                                        version = devVer,
                                        isTv = devIsTv,
                                        questions = devQ,
                                        lastSeenAt = System.currentTimeMillis()
                                    )
                                )
                            )
                        }
                    }
                }
            }

            override fun onFailure(message: String) = finish(ProbeResult(ok = false, online = false, error = message.take(120)))
            override fun onClosed(code: Int, reason: String) = finish(ProbeResult(ok = false, online = false, error = reason.ifBlank { "连接已断开" }))
        })
        wsRef.set(ws)
        wsReady.countDown()
        if (ws == null) return ProbeResult(ok = false, online = false, error = "无法连接中继服务器")
        try {
            latch.await(timeoutMs.coerceIn(1_500L, 12_000L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
        } finally {
            try { ws.close(1000, "probe_done") } catch (_: Exception) { }
        }
        resultRef.get()?.let { return it }
        // 若中继已明确回告设备在线，但设备休眠唤醒较慢未能及时回 pong，仍保留在线状态
        if (relayConfirmedOnline.get()) {
            val merged = (existing ?: RemoteDevice(
                id = fallbackId(),
                name = "远程设备",
                pairCode = parsed.normalizedCode,
                relayUrl = parsed.relayUrl,
                roomId = keys.roomId,
                version = "",
                isTv = true,
                questions = 0,
                lastSeenAt = System.currentTimeMillis()
            )).copy(lastSeenAt = System.currentTimeMillis())
            return ProbeResult(ok = true, online = true, device = merged)
        }
        return ProbeResult(ok = false, online = false, error = "连接超时")
    }

    /** 本机 127.0.0.1 反向 HTTP 代理，把 WebView 请求端到端加密后经中继转发至目标电视/平板。 */
    class RemoteLoopbackProxy(
        context: Context,
        private val bridge: ParentHostBridge,
        pairCode: String,
        private val onStatusChange: (String) -> Unit
    ) {
        private class TunnelResponse(val status: Int, val contentType: String, val body: ByteArray)

        private class PendingCall {
            val latch = CountDownLatch(1)
            var status = 502
            var contentType = "text/plain; charset=utf-8"
            var gzipped = false
            var totalChunks = 1
            var chunks: Array<ByteArray?>? = null
            var received = 0
            @Volatile var result: TunnelResponse? = null
        }

        private val parsed = requireNotNull(ParentRemoteCrypto.parsePairCode(pairCode)) { "invalid pair code" }
        private val keys = ParentRemoteCrypto.deriveKeys(parsed.rawKey)
        private val authSecret = ParentRemoteCrypto.randomHex(16)
        private val cacheDir = File(context.cacheDir, "sotv-remote-assets").apply { mkdirs() }
        private val closed = AtomicBoolean(false)
        private val peerOnline = AtomicBoolean(false)
        private val onlineLatchRef = AtomicReference(CountDownLatch(1))
        private val pending = ConcurrentHashMap<String, PendingCall>()
        private val wsLock = Any()
        @Volatile private var ws: ParentHostWebSocket? = null
        @Volatile private var activeLinkKey: ByteArray? = null
        @Volatile private var serverSocket: ServerSocket? = null
        private val acceptPool = Executors.newCachedThreadPool { r -> Thread(r, "sotv-par-proxy").apply { isDaemon = true } }
        private val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sotv-par-ws").apply { isDaemon = true } }
        private var pingTask: ScheduledFuture<*>? = null

        var port: Int = 0
            private set

        val entryUrl: String get() = "http://127.0.0.1:$port/__sotv_auth?k=$authSecret"

        fun start(): Int {
            val srv = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            serverSocket = srv
            port = srv.localPort
            connectWs()
            acceptPool.execute {
                while (!closed.get()) {
                    val client = try { srv.accept() } catch (_: Exception) { break }
                    acceptPool.execute { handleHttpClient(client) }
                }
            }
            return port
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            pingTask?.cancel(false)
            try { serverSocket?.close() } catch (_: Exception) { }
            synchronized(wsLock) {
                try { ws?.close(1000, "dialog_closed") } catch (_: Exception) { }
                ws = null
            }
            for (call in pending.values) call.latch.countDown()
            pending.clear()
            try { scheduler.shutdownNow() } catch (_: Exception) { }
            try { acceptPool.shutdownNow() } catch (_: Exception) { }
        }

        private fun connectWs() {
            if (closed.get()) return
            onStatusChange("connecting")
            peerOnline.set(false)
            activeLinkKey = null
            onlineLatchRef.set(CountDownLatch(1))
            val ecdh = ParentRemoteCrypto.EphemeralEcdh()
            val wsReady = CountDownLatch(1)
            val created = bridge.openWebSocket(parsed.relayUrl, "{}", object : ParentHostWebSocketListener {
                override fun onOpen() {
                    try { wsReady.await(2, TimeUnit.SECONDS) } catch (_: InterruptedException) { return }
                    if (closed.get()) return
                    val reg = JSONObject()
                        .put("t", "reg")
                        .put("role", "parent")
                        .put("room", keys.roomId)
                        .put("parAuth", keys.parAuth)
                        .put("pub", ecdh.publicKeyBase64)
                        .toString()
                    synchronized(wsLock) { ws?.sendText(reg) }
                }

                override fun onText(text: String) {
                    if (closed.get()) return
                    handleRelayFrame(ecdh, text)
                }

                override fun onClosed(code: Int, reason: String) {
                    handleWsDrop("reconnecting")
                }

                override fun onFailure(message: String) {
                    handleWsDrop("reconnecting")
                }
            })
            synchronized(wsLock) { ws = created }
            wsReady.countDown()
            if (created == null) {
                scheduleReconnect()
                return
            }
            pingTask?.cancel(false)
            pingTask = scheduler.scheduleAtFixedRate({
                if (!closed.get()) {
                    val ok = synchronized(wsLock) { ws?.sendText("""{"t":"ping"}""") == true }
                    if (!ok) handleWsDrop("reconnecting")
                }
            }, 25, 25, TimeUnit.SECONDS)
        }

        private fun handleWsDrop(status: String) {
            if (closed.get()) return
            peerOnline.set(false)
            onStatusChange(status)
            synchronized(wsLock) {
                try { ws?.close(1000, "drop") } catch (_: Exception) { }
                ws = null
            }
            for (call in pending.values) call.latch.countDown()
            scheduleReconnect()
        }

        private fun scheduleReconnect() {
            if (closed.get()) return
            try {
                scheduler.schedule({ if (!closed.get()) connectWs() }, 2, TimeUnit.SECONDS)
            } catch (_: Exception) { }
        }

        private fun handleRelayFrame(ecdh: ParentRemoteCrypto.EphemeralEcdh, text: String) {
            val env = try { JSONObject(text) } catch (_: Exception) { return }
            when (env.optString("t")) {
                "ready" -> {
                    val linkKey = ecdh.deriveLinkKey(keys.roomId, env.optString("pub"))
                    if (linkKey == null) {
                        handleWsDrop("error")
                        return
                    }
                    activeLinkKey = linkKey
                    val on = env.optBoolean("online", false)
                    peerOnline.set(on)
                    if (on) {
                        onlineLatchRef.get().countDown()
                        onStatusChange("online")
                    } else {
                        onStatusChange("offline")
                    }
                }
                "peer" -> {
                    val on = env.optBoolean("online", false)
                    peerOnline.set(on)
                    if (on) {
                        onlineLatchRef.get().countDown()
                        onStatusChange("online")
                    } else {
                        onStatusChange("offline")
                    }
                }
                "err" -> onStatusChange("error")
                "msg" -> {
                    val linkKey = activeLinkKey ?: return
                    val plain = ParentRemoteCrypto.decrypt(linkKey, keys.roomId, "s2c", env.optString("d")) ?: return
                    val obj = try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { return }
                    if (obj.optString("k") != "res") return
                    val reqId = obj.optString("id")
                    val call = pending[reqId] ?: return
                    val idx = obj.optInt("i", 0)
                    val total = obj.optInt("n", 1).coerceIn(1, 128)
                    val chunk = ParentRemoteCrypto.decodeBase64(obj.optString("b")) ?: ByteArray(0)
                    synchronized(call) {
                        if (idx == 0) {
                            call.status = obj.optInt("s", 200)
                            call.contentType = obj.optString("ct", "application/octet-stream")
                            call.gzipped = obj.optBoolean("gz", false)
                        }
                        if (call.chunks == null) {
                            call.totalChunks = total
                            call.chunks = arrayOfNulls(total)
                        }
                        val arr = call.chunks ?: return
                        if (idx in arr.indices && arr[idx] == null) {
                            arr[idx] = chunk
                            call.received++
                        }
                        if (call.received >= call.totalChunks) {
                            val merged = ByteArrayOutputStream()
                            for (part in arr) if (part != null) merged.write(part)
                            val raw = merged.toByteArray()
                            val finalBytes = if (call.gzipped) ParentRemoteCrypto.gunzip(raw) ?: raw else raw
                            call.result = TunnelResponse(call.status, call.contentType, finalBytes)
                            call.latch.countDown()
                        }
                    }
                }
            }
        }

        private fun handleHttpClient(sock: Socket) {
            try {
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream())
                val reqLine = readLine(input) ?: return
                val parts = reqLine.split(' ')
                if (parts.size < 2) return
                val method = parts[0].uppercase(Locale.US)
                val target = parts[1]
                var contentLength = 0
                var contentType = ""
                var cookieHeader = ""
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val colon = line.indexOf(':')
                    if (colon <= 0) continue
                    val k = line.substring(0, colon).trim().lowercase(Locale.US)
                    val v = line.substring(colon + 1).trim()
                    when (k) {
                        "content-length" -> contentLength = v.toIntOrNull()?.coerceIn(0, ParentRemoteCrypto.MAX_PAYLOAD_BYTES) ?: 0
                        "content-type" -> contentType = v
                        "cookie" -> cookieHeader = v
                    }
                }
                val reqBody = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)

                if (target.startsWith("/__sotv_auth?k=")) {
                    val token = target.substringAfter("?k=").substringBefore('&')
                    if (!ParentRemoteCrypto.constantTimeEquals(token, authSecret)) {
                        writeHttp(sock, 403, "text/plain; charset=utf-8", "forbidden".toByteArray())
                        return
                    }
                    val resp = "HTTP/1.1 302 Found\r\n" +
                        "Location: /admin/\r\n" +
                        "Set-Cookie: sotv_local=$authSecret; Path=/; HttpOnly; SameSite=Strict\r\n" +
                        "Content-Length: 0\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                    return
                }

                if (!hasValidLocalCookie(cookieHeader)) {
                    writeHttp(sock, 403, "text/plain; charset=utf-8", "forbidden".toByteArray())
                    return
                }

                if (method == "GET") {
                    readCachedAsset(target)?.let { (ct, bytes) ->
                        writeHttp(sock, 200, ct, bytes, immutableCache = true)
                        return
                    }
                }

                val tunnelResp = invokeOverTunnel(method, target, contentType, reqBody)
                if (tunnelResp == null) {
                    val body = if (target.startsWith("/api/")) """{"error":"remote_offline","message":"设备暂不在线，请稍后重试"}""" else "设备暂不在线"
                    writeHttp(sock, 503, if (target.startsWith("/api/")) "application/json; charset=utf-8" else "text/plain; charset=utf-8", body.toByteArray())
                    return
                }
                if (method == "GET" && tunnelResp.status == 200) {
                    maybeCacheAsset(target, tunnelResp.contentType, tunnelResp.body)
                }
                writeHttp(sock, tunnelResp.status, tunnelResp.contentType, tunnelResp.body, immutableCache = isImmutableAssetPath(target))
            } catch (_: Exception) {
            } finally {
                try { sock.close() } catch (_: Exception) { }
            }
        }

        private fun invokeOverTunnel(method: String, path: String, contentType: String, body: ByteArray): TunnelResponse? {
            if (!peerOnline.get()) {
                try { onlineLatchRef.get().await(5, TimeUnit.SECONDS) } catch (_: InterruptedException) { return null }
                if (!peerOnline.get()) return null
            }
            val reqId = ParentRemoteCrypto.randomHex(8)
            val call = PendingCall()
            pending[reqId] = call
            try {
                val (wireBytes, gz) = ParentRemoteCrypto.gzipIfSmaller(body, contentType)
                val chunkSize = ParentRemoteCrypto.CHUNK_RAW_BYTES
                val total = ((wireBytes.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
                for (i in 0 until total) {
                    val start = i * chunkSize
                    val end = minOf(wireBytes.size, start + chunkSize)
                    val slice = if (start < end) wireBytes.copyOfRange(start, end) else ByteArray(0)
                    val inner = JSONObject()
                        .put("k", "req")
                        .put("id", reqId)
                        .put("i", i)
                        .put("n", total)
                        .put("b", ParentRemoteCrypto.encodeBase64(slice))
                    if (i == 0) {
                        inner.put("m", method).put("p", path).put("ct", contentType).put("gz", gz)
                    }
                    val linkKey = activeLinkKey ?: return null
                    val cipher = ParentRemoteCrypto.encrypt(linkKey, keys.roomId, "c2s", inner.toString().toByteArray(Charsets.UTF_8))
                    val sent = synchronized(wsLock) { ws?.sendText(JSONObject().put("t", "msg").put("d", cipher).toString()) == true }
                    if (!sent) return null
                }
                val timeoutSec = if (path.startsWith("/api/grading/") || path.startsWith("/api/questions/generate")) 90L else 25L
                call.latch.await(timeoutSec, TimeUnit.SECONDS)
                return call.result
            } catch (_: InterruptedException) {
                return null
            } finally {
                pending.remove(reqId)
            }
        }

        private fun hasValidLocalCookie(cookieHeader: String): Boolean {
            if (cookieHeader.isBlank()) return false
            for (part in cookieHeader.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k == "sotv_local" && ParentRemoteCrypto.constantTimeEquals(v, authSecret)) return true
            }
            return false
        }

        private fun isImmutableAssetPath(path: String): Boolean {
            if (!path.startsWith("/admin/assets/") || path.contains("?") || path.contains("..")) return false
            val name = path.substringAfterLast('/')
            return name.contains('-') && (name.endsWith(".js") || name.endsWith(".mjs") || name.endsWith(".css"))
        }

        private fun cacheFileFor(path: String): File? {
            if (!isImmutableAssetPath(path)) return null
            val safe = path.removePrefix("/admin/assets/").replace('/', '_')
            if (safe.isEmpty() || safe.length > 120 || safe.any { it !in 'a'..'z' && it !in 'A'..'Z' && it !in '0'..'9' && it != '.' && it != '-' && it != '_' }) return null
            return File(cacheDir, safe)
        }

        private fun readCachedAsset(path: String): Pair<String, ByteArray>? {
            val f = cacheFileFor(path) ?: return null
            if (!f.isFile || f.length() <= 0L) return null
            return try {
                val ct = when {
                    path.endsWith(".css") -> "text/css; charset=utf-8"
                    else -> "application/javascript; charset=utf-8"
                }
                ct to f.readBytes()
            } catch (_: Exception) { null }
        }

        private fun maybeCacheAsset(path: String, contentType: String, bytes: ByteArray) {
            val f = cacheFileFor(path) ?: return
            if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) return
            if (!contentType.contains("javascript") && !contentType.contains("css")) return
            try {
                val tmp = File(cacheDir, f.name + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) {
                    f.writeBytes(bytes)
                    tmp.delete()
                }
            } catch (_: Exception) { }
        }

        private fun writeHttp(sock: Socket, status: Int, contentType: String, body: ByteArray, immutableCache: Boolean = false) {
            val reason = when (status) {
                200 -> "OK"
                204 -> "No Content"
                400 -> "Bad Request"
                401 -> "Unauthorized"
                403 -> "Forbidden"
                404 -> "Not Found"
                502 -> "Bad Gateway"
                503 -> "Service Unavailable"
                else -> "Status"
            }
            val cacheHeader = if (immutableCache) "public, max-age=31536000, immutable" else "no-store"
            val hdr = "HTTP/1.1 $status $reason\r\n" +
                "Content-Type: ${contentType.ifBlank { "application/octet-stream" }}\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: $cacheHeader\r\n" +
                "Connection: close\r\n\r\n"
            val out = sock.getOutputStream()
            out.write(hdr.toByteArray(Charsets.UTF_8))
            if (body.isNotEmpty()) out.write(body)
            out.flush()
        }

        private fun readLine(input: InputStream): String? {
            val out = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b < 0) return if (out.size() == 0) null else out.toString("UTF-8")
                if (b == '\n'.code) {
                    val arr = out.toByteArray()
                    val len = if (prev == '\r'.code && arr.isNotEmpty()) arr.size - 1 else arr.size
                    return String(arr, 0, len, Charsets.UTF_8)
                }
                out.write(b)
                prev = b
            }
        }

        private fun readExact(input: InputStream, n: Int): ByteArray {
            val buf = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(buf, off, n - off)
                if (r < 0) break
                off += r
            }
            return if (off == n) buf else buf.copyOf(off)
        }
    }
}
