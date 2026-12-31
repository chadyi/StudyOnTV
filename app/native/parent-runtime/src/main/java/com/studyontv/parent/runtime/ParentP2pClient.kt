package com.studyontv.parent.runtime

import org.json.JSONObject
import java.net.DatagramSocket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 家长端的 P2P 控制会话：经中继发送 offer、等待电视回传候选地址，
 * 随后用双方长期保存的配对密钥派生会话密钥并建立 UDP 直连。
 * 任何一步失败都会通过 onEnded 通知上层，由上层决定回退中继的时机。
 */
class ParentP2pClient(
    private val pairKey: ByteArray,
    private val roomId: String,
    private val sendInner: (JSONObject) -> Boolean,
    private val onResponse: (JSONObject) -> Unit,
    private val onEnded: (ParentP2pClient) -> Unit,
    private val log: (String) -> Unit = {},
    private val stunServers: List<String> = RemoteP2p.DEFAULT_STUN_SERVERS,
    private val socketFactory: () -> DatagramSocket = { DatagramSocket() }
) {
    enum class SendOutcome { NOT_ATTEMPTED, SENT, FAILED }

    val sessionId: String = ParentRemoteCrypto.randomHex(8)
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val ended = AtomicBoolean(false)
    @Volatile private var answered = false
    @Volatile private var transport: RemoteP2p? = null
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "sotv-par-p2p-ctl").apply { isDaemon = true }
    }

    fun start() {
        if (closed.get() || !started.compareAndSet(false, true)) return
        try {
            executor.execute { doStart() }
        } catch (_: Exception) {
            safeLog("start rejected")
        }
    }

    fun isReady(): Boolean {
        return !closed.get() && !ended.get() && answered && transport?.isConnected == true
    }

    fun trySendRequest(payload: ByteArray, timeoutMs: Long): SendOutcome {
        if (closed.get() || ended.get()) return SendOutcome.NOT_ATTEMPTED
        val t = transport ?: return SendOutcome.NOT_ATTEMPTED
        if (!t.isConnected) return SendOutcome.NOT_ATTEMPTED
        val ok = try { t.sendMessage(payload, timeoutMs) } catch (_: Throwable) { false }
        if (ok) return SendOutcome.SENT
        scheduleEnd("send failed")
        return SendOutcome.FAILED
    }

    fun onAnswer(obj: JSONObject) {
        if (closed.get() || ended.get()) return
        if (obj.optString("id") != sessionId) return
        try {
            executor.execute { applyAnswer(obj) }
        } catch (_: Exception) {
            safeLog("answer rejected")
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        val t = transport
        transport = null
        try { t?.close() } catch (_: Throwable) { }
        try { executor.shutdownNow() } catch (_: Throwable) { }
    }

    private fun doStart() {
        if (closed.get() || ended.get()) return
        try {
            val t = RemoteP2p(
                role = RemoteP2p.ROLE_PARENT,
                pairKey = pairKey,
                roomId = roomId,
                onMessage = { bytes -> handleMessage(bytes) },
                onState = { state -> handleState(state) },
                stunServers = stunServers,
                socket = socketFactory()
            )
            transport = t
            if (closed.get()) {
                try { t.close() } catch (_: Throwable) { }
                return
            }
            val candidates = try { t.gatherCandidates() } catch (_: Throwable) { emptyList() }
            if (closed.get() || ended.get()) {
                try { t.close() } catch (_: Throwable) { }
                return
            }
            if (candidates.isEmpty()) {
                endNow("no candidates")
                return
            }
            val offer = JSONObject()
                .put("k", "p2p")
                .put("id", sessionId)
                .put("v", RemoteP2p.VERSION)
                .put("c", RemoteP2p.candidatesToJson(candidates))
            if (!sendInner(offer)) {
                endNow("offer send failed")
                return
            }
            safeLog("offer sent candidates=${candidates.size}")
            try {
                executor.schedule({
                    if (!closed.get() && !ended.get() && !answered) endNow("answer timeout")
                }, ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: Exception) { }
        } catch (_: Throwable) {
            endNow("start failed")
        }
    }

    private fun applyAnswer(obj: JSONObject) {
        if (closed.get() || ended.get() || answered) return
        val t = transport ?: return
        val candidates = RemoteP2p.parseCandidates(obj.optJSONArray("c"))
        if (candidates.isEmpty()) {
            endNow("answer empty")
            return
        }
        answered = true
        if (!t.startPunch(candidates)) {
            endNow("punch start failed")
            return
        }
        safeLog("answer candidates=${candidates.size}")
    }

    private fun handleMessage(bytes: ByteArray) {
        if (closed.get() || ended.get()) return
        val obj = try { JSONObject(String(bytes, Charsets.UTF_8)) } catch (_: Exception) { return }
        if (obj.optString("k") != "res") return
        try { onResponse(obj) } catch (_: Throwable) { }
    }

    private fun handleState(state: String) {
        if (closed.get() || ended.get()) return
        when (state) {
            "connected" -> safeLog("connected sid=$sessionId")
            "failed", "disconnected" -> scheduleEnd(state)
        }
    }

    private fun scheduleEnd(reason: String) {
        try {
            executor.execute {
                if (!closed.get() && !ended.get()) endNow(reason)
            }
        } catch (_: Exception) { }
    }

    private fun endNow(reason: String) {
        if (closed.get() || !ended.compareAndSet(false, true)) return
        safeLog("ended: $reason")
        val t = transport
        transport = null
        try { t?.close() } catch (_: Throwable) { }
        try { executor.shutdown() } catch (_: Throwable) { }
        try { onEnded(this) } catch (_: Throwable) { }
    }

    private fun safeLog(message: String) {
        try { log(message) } catch (_: Throwable) { }
    }

    companion object {
        private const val ANSWER_TIMEOUT_MS = 6000L
    }
}
