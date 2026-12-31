package com.studyontv.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramSocket
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 电视端的 P2P 会话管理：只接受经中继 linkKey 加密通道送达的 offer，
 * UDP 直连使用电视长期配对密钥鉴权，每个会话派生独立密钥。
 * 回包优先走直连；直连发送失败或响应过大时，重新交给中继转发，保证请求只执行一次。
 */
object RuntimeP2pHost {
    private const val MAX_SESSIONS = 4
    private const val MAX_TOKEN_LENGTH = 64
    private const val MAX_PATH_LENGTH = 2048
    private const val MAX_CONTENT_TYPE_LENGTH = 256
    private val ALLOWED_METHODS = setOf("GET", "POST", "PUT", "DELETE", "PATCH", "HEAD")
    private val lock = Any()
    private val sessions = LinkedHashMap<String, Session>()

    fun onOffer(
        sid: String,
        p2pId: String,
        offerCandidates: JSONArray?,
        offerVersion: Int,
        pairKey: ByteArray,
        roomId: String,
        isAlive: () -> Boolean,
        sendInner: (JSONObject) -> Boolean,
        executeHttp: (String, String, String, ByteArray) -> Triple<Int, String, ByteArray>,
        sendRelayResponse: (String, Int, String, ByteArray) -> Unit,
        log: (String) -> Unit = {},
        stunServers: List<String> = RemoteP2p.DEFAULT_STUN_SERVERS,
        socketFactory: () -> DatagramSocket = { DatagramSocket() }
    ) {
        if (sid.isEmpty() || sid.length > 256) return
        if (p2pId.isEmpty() || p2pId.length > MAX_TOKEN_LENGTH || !isSafeToken(p2pId)) return
        if (offerVersion != RemoteP2p.VERSION) return
        val candidates = RemoteP2p.parseCandidates(offerCandidates)
        if (candidates.isEmpty()) return
        if (!isAlive()) return

        val session = Session(
            sid, p2pId, pairKey, roomId, isAlive, sendInner, executeHttp, sendRelayResponse, log,
            stunServers, socketFactory
        )
        val evicted = ArrayList<Session>()
        val old: Session?
        synchronized(lock) {
            if (!isAlive()) return
            old = sessions.put(sid, session)
            while (sessions.size > MAX_SESSIONS) {
                val it = sessions.entries.iterator()
                var removed = false
                while (it.hasNext()) {
                    val entry = it.next()
                    if (entry.key != sid) {
                        evicted.add(entry.value)
                        it.remove()
                        removed = true
                        break
                    }
                }
                if (!removed) break
            }
        }
        old?.close()
        for (s in evicted) s.close()
        try {
            session.start(candidates)
        } catch (_: Throwable) {
            session.close()
        }
    }

    fun reset() {
        val list: List<Session>
        synchronized(lock) {
            list = sessions.values.toList()
            sessions.clear()
        }
        for (s in list) {
            try { s.close() } catch (_: Throwable) { }
        }
    }

    private fun isSafeToken(value: String): Boolean {
        if (value.isEmpty()) return false
        for (ch in value) {
            val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '_' || ch == '-'
            if (!ok) return false
        }
        return true
    }

    private class Session(
        private val sid: String,
        private val p2pId: String,
        private val pairKey: ByteArray,
        roomId: String,
        private val isAlive: () -> Boolean,
        private val sendInner: (JSONObject) -> Boolean,
        private val executeHttp: (String, String, String, ByteArray) -> Triple<Int, String, ByteArray>,
        private val sendRelayResponse: (String, Int, String, ByteArray) -> Unit,
        private val log: (String) -> Unit,
        stunServers: List<String>,
        socketFactory: () -> DatagramSocket
    ) {
        private val closed = AtomicBoolean(false)
        private val transport = RemoteP2p(
            role = RemoteP2p.ROLE_DEVICE,
            pairKey = pairKey,
            roomId = roomId,
            onMessage = { bytes -> handleMessage(bytes) },
            onState = { state ->
                if (state == "failed" || state == "disconnected") close()
            },
            stunServers = stunServers,
            socket = socketFactory()
        )

        fun start(parentCandidates: List<RemoteP2p.Candidate>) {
            if (closed.get() || !isAlive()) return
            val localCandidates = try { transport.gatherCandidates() } catch (_: Throwable) { emptyList() }
            if (closed.get() || !isAlive()) {
                close()
                return
            }
            if (localCandidates.isEmpty()) {
                close()
                return
            }
            val answer = JSONObject()
                .put("k", "p2p_ans")
                .put("id", p2pId)
                .put("v", RemoteP2p.VERSION)
                .put("c", RemoteP2p.candidatesToJson(localCandidates))
            if (!sendInner(answer)) {
                close()
                return
            }
            log("p2p answer sent candidates=${localCandidates.size} sid=$sid")
            if (!transport.startPunch(parentCandidates)) close()
        }

        private fun handleMessage(bytes: ByteArray) {
            if (closed.get() || !isAlive()) return
            val obj = try { JSONObject(String(bytes, Charsets.UTF_8)) } catch (_: Exception) { return }
            if (obj.optString("k") != "req") return
            val reqId = obj.optString("id", "").trim()
            if (reqId.isEmpty() || reqId.length > MAX_TOKEN_LENGTH || !isSafeToken(reqId)) return
            val method = obj.optString("m", "GET").uppercase(Locale.US)
            if (method !in ALLOWED_METHODS) return
            val path = obj.optString("p", "")
            if (path.isEmpty() || path.length > MAX_PATH_LENGTH) return
            val contentType = obj.optString("ct", "").take(MAX_CONTENT_TYPE_LENGTH)
            val wire = RemoteRelayCrypto.decodeBase64(obj.optString("b")) ?: return
            val body = if (obj.optBoolean("gz", false)) {
                RemoteRelayCrypto.gunzip(wire, RemoteP2p.MAX_REQUEST_BODY_BYTES + 1) ?: run {
                    sendResponse(reqId, 400, "application/json; charset=utf-8", "{\"error\":\"bad_request\"}".toByteArray(Charsets.UTF_8))
                    return
                }
            } else {
                wire
            }
            if (body.size > RemoteP2p.MAX_REQUEST_BODY_BYTES) {
                sendResponse(reqId, 413, "application/json; charset=utf-8", "{\"error\":\"payload_too_large\"}".toByteArray(Charsets.UTF_8))
                return
            }
            val result = try {
                executeHttp(method, path, contentType, body)
            } catch (_: Throwable) {
                Triple(502, "application/json; charset=utf-8", "{\"error\":\"p2p_execute_failed\"}".toByteArray(Charsets.UTF_8))
            }
            if (closed.get() || !isAlive()) return
            sendResponse(reqId, result.first, result.second, result.third)
        }

        private fun sendResponse(reqId: String, status: Int, contentType: String, body: ByteArray) {
            val (wire, gz) = RemoteRelayCrypto.gzipIfSmaller(body, contentType)
            val payload = try {
                JSONObject()
                    .put("k", "res")
                    .put("id", reqId)
                    .put("s", status)
                    .put("ct", contentType)
                    .put("gz", gz)
                    .put("b", RemoteRelayCrypto.encodeBase64(wire))
                    .toString()
                    .toByteArray(Charsets.UTF_8)
            } catch (_: Throwable) {
                return
            }
            if (payload.size <= RemoteP2p.MAX_MESSAGE_BYTES && transport.isConnected) {
                val delivered = try { transport.sendMessage(payload, 12_000L) } catch (_: Throwable) { false }
                if (delivered) return
            }
            if (closed.get() || !isAlive()) return
            try { sendRelayResponse(reqId, status, contentType, body) } catch (_: Throwable) { }
        }

        fun close() {
            if (!closed.compareAndSet(false, true)) return
            try { transport.close() } catch (_: Throwable) { }
        }
    }
}
