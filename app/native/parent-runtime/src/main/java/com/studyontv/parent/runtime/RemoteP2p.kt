package com.studyontv.parent.runtime

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketException
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * P2P 通道的对称密钥派生与 AEAD 封装。
 * 鉴权根是电视端长期保存的配对密钥：家庭成员只需配对一次，之后每次 P2P 会话
 * 都会用双方的临时随机数派生独立的会话密钥。房间号与方向绑定到 AAD，
 * 避免跨家庭、跨方向或跨会话复用密文。
 */
object RemoteP2pCrypto {
    private val rng = SecureRandom()
    private const val NONCE_BYTES = 12
    private const val SESSION_NONCE_BYTES = 16
    private const val SESSION_NONCE_HEX_LENGTH = SESSION_NONCE_BYTES * 2
    private const val TAG_BITS = 128

    fun deriveAuthKey(pairKey: ByteArray, roomId: String): ByteArray =
        hmac(pairKey, "sotv-p2p-auth-v2:$roomId")

    fun deriveProbeKey(authKey: ByteArray, roomId: String): ByteArray =
        hmac(authKey, "sotv-p2p-probe-v2:$roomId")

    fun deriveSessionKey(
        authKey: ByteArray,
        roomId: String,
        parentNonce: String,
        deviceNonce: String
    ): ByteArray = hmac(
        authKey,
        "sotv-p2p-session-v2:$roomId:$parentNonce:$deviceNonce"
    )

    fun newNonce(): String {
        val bytes = ByteArray(SESSION_NONCE_BYTES)
        rng.nextBytes(bytes)
        val hex = "0123456789abcdef"
        val sb = StringBuilder(SESSION_NONCE_HEX_LENGTH)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4])
            sb.append(hex[v and 0xF])
        }
        return sb.toString()
    }

    fun isValidNonce(value: String): Boolean {
        if (value.length != SESSION_NONCE_HEX_LENGTH) return false
        for (ch in value) {
            val ok = (ch in '0'..'9') || (ch in 'a'..'f')
            if (!ok) return false
        }
        return true
    }

    private fun hmac(key: ByteArray, text: String): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(text.toByteArray(Charsets.UTF_8))
    }

    fun seal(key: ByteArray, roomId: String, direction: String, plaintext: ByteArray): ByteArray {
        val nonce = ByteArray(NONCE_BYTES)
        rng.nextBytes(nonce)
        return sealWithNonce(key, roomId, direction, nonce, plaintext)
    }

    internal fun sealWithNonce(
        key: ByteArray,
        roomId: String,
        direction: String,
        nonce: ByteArray,
        plaintext: ByteArray
    ): ByteArray {
        require(nonce.size == NONCE_BYTES) { "nonce must be $NONCE_BYTES bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(aad(roomId, direction))
        val body = cipher.doFinal(plaintext)
        return nonce + body
    }

    fun open(key: ByteArray, roomId: String, direction: String, packet: ByteArray): ByteArray? {
        if (packet.size <= NONCE_BYTES + TAG_BITS / 8) return null
        return try {
            val nonce = packet.copyOfRange(0, NONCE_BYTES)
            val body = packet.copyOfRange(NONCE_BYTES, packet.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(aad(roomId, direction))
            cipher.doFinal(body)
        } catch (_: Exception) {
            null
        }
    }

    private fun aad(roomId: String, direction: String): ByteArray =
        "sotv-p2p-v2:$roomId:$direction".toByteArray(Charsets.UTF_8)
}

/**
 * 基于 UDP 的点对点通道：自带探测、保活、分片确认与重传，不依赖 Android API。
 * 中继只负责交换候选地址和兜底转发；UDP 握手与数据分别使用长期配对密钥派生的
 * 探测密钥和带新鲜随机数的会话密钥加密。
 */
class RemoteP2p(
    private val role: String,
    pairKey: ByteArray,
    private val roomId: String,
    private val onMessage: (ByteArray) -> Unit,
    private val onState: (String) -> Unit = {},
    private val stunServers: List<String> = DEFAULT_STUN_SERVERS,
    private val socket: DatagramSocket = DatagramSocket()
) {
    data class Candidate(val host: String, val port: Int)

    private val outDirection = if (role == ROLE_PARENT) "p2d" else "d2p"
    private val inDirection = if (role == ROLE_PARENT) "d2p" else "p2d"
    private val authKey = RemoteP2pCrypto.deriveAuthKey(pairKey, roomId)
    private val probeKey = RemoteP2pCrypto.deriveProbeKey(authKey, roomId)
    private val localNonce = RemoteP2pCrypto.newNonce()
    private val closed = AtomicBoolean(false)
    private val started = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)
    private val sendLock = Any()
    private val rng = SecureRandom()
    private val workers = Executors.newCachedThreadPool { r ->
        Thread(r, "sotv-p2p-work-$role").apply { isDaemon = true }
    }
    private val senders = ConcurrentHashMap<String, SendState>()

    // 仅接收线程读写，使用普通集合即可。
    private val incoming = HashMap<String, Incoming>()
    private val completed = LinkedHashMap<String, Long>()
    private val pendingSessions = LinkedHashMap<String, PendingSession>()

    @Volatile private var sessionKey: ByteArray? = null
    @Volatile private var remoteCandidates: List<InetSocketAddress> = Collections.emptyList()
    @Volatile private var lastRemote: InetSocketAddress? = null
    @Volatile private var lastReceivedAt: Long = 0L
    @Volatile private var startedAt: Long = 0L
    @Volatile private var receiveThread: Thread? = null
    @Volatile private var punchThread: Thread? = null
    @Volatile private var houseThread: Thread? = null

    val localPort: Int get() = socket.localPort
    val isConnected: Boolean get() = !closed.get() && connected.get()

    /**
     * 收集本地候选以及经 STUN 观察到的公网映射。必须在 startPunch 之前调用，
     * 此时接收线程尚未启动，STUN 应答不会被误当作握手包。
     */
    fun gatherCandidates(): List<Candidate> {
        if (closed.get()) return emptyList()
        val out = LinkedHashSet<Candidate>()
        val localPort = socket.localPort
        val bound = socket.localAddress
        if (bound != null && !bound.isAnyLocalAddress) {
            if (bound is Inet4Address) addCandidate(out, bound.hostAddress, localPort)
        } else {
            try {
                val ifs = NetworkInterface.getNetworkInterfaces()
                if (ifs != null) {
                    while (ifs.hasMoreElements()) {
                        val ni = ifs.nextElement()
                        if (!ni.isUp || ni.isLoopback) continue
                        for (ia in ni.inetAddresses) {
                            if (ia is Inet4Address && !ia.isAnyLocalAddress) {
                                addCandidate(out, ia.hostAddress, localPort)
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        if (out.isEmpty()) {
            try {
                val fallback = InetAddress.getByName("127.0.0.1")
                if (bound == null || bound.isAnyLocalAddress) addCandidate(out, fallback.hostAddress, localPort)
            } catch (_: Throwable) {
            }
        }
        if (stunServers.isNotEmpty() && !closed.get()) {
            val deadline = System.currentTimeMillis() + STUN_BUDGET_MS
            for (server in stunServers) {
                if (closed.get()) break
                val remaining = deadline - System.currentTimeMillis()
                if (remaining < 200) break
                val mapped = stunQuery(server, minOf(remaining, STUN_TIMEOUT_MS).toInt()) ?: continue
                val host = mapped.address.hostAddress ?: continue
                addCandidate(out, host, mapped.port)
                break
            }
        }
        return out.toList()
    }

    /**
     * 向对端候选地址发起探测。两端同时调用即可互相打洞；
     * 若 PUNCH_DURATION_MS 内没有收到任何可解密报文则回调 failed 并释放 socket。
     */
    fun startPunch(candidates: List<Candidate>): Boolean {
        if (closed.get() || !started.compareAndSet(false, true)) return false
        val resolved = ArrayList<InetSocketAddress>()
        for (c in candidates) {
            if (c.port !in 1..65535) continue
            try {
                val addr = InetAddress.getByName(c.host)
                if (addr is Inet4Address && !addr.isAnyLocalAddress) {
                    val target = InetSocketAddress(addr, c.port)
                    if (!resolved.contains(target)) resolved.add(target)
                }
            } catch (_: Exception) {
            }
            if (resolved.size >= MAX_REMOTE_CANDIDATES) break
        }
        if (resolved.isEmpty()) {
            shutdown()
            return false
        }
        remoteCandidates = resolved
        startedAt = System.currentTimeMillis()
        startThread("recv") { receiveLoop() }
        startThread("punch") { punchLoop() }
        startThread("house") { housekeepingLoop() }
        return true
    }

    /** 发送一条可靠消息。返回 true 仅表示所有分片都在超时前被对端确认。 */
    fun sendMessage(payload: ByteArray, timeoutMs: Long): Boolean {
        if (payload.isEmpty() || payload.size > MAX_MESSAGE_BYTES || !isConnected) return false
        val target = lastRemote ?: return false
        val total = (payload.size + FRAGMENT_BYTES - 1) / FRAGMENT_BYTES
        if (total <= 0 || total > MAX_FRAGMENTS) return false
        val mid = randomId()
        val state = SendState(total)
        senders[mid] = state
        var base = 0
        try {
            val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(200L)
            val lastSent = LongArray(total)
            var next = 0
            state.lock.lock()
            try {
                while (!closed.get() && base < total) {
                    val now = System.currentTimeMillis()
                    if (now >= deadline) break
                    while (base < total && state.acked[base]) base++
                    if (base >= total) break
                    val remote = lastRemote ?: break
                    while (next < total && next - base < WINDOW) {
                        sendFragment(mid, next, total, payload, remote)
                        lastSent[next] = now
                        next++
                    }
                    var i = base
                    while (i < next) {
                        if (!state.acked[i] && now - lastSent[i] >= RTO_MS) {
                            sendFragment(mid, i, total, payload, remote)
                            lastSent[i] = now
                        }
                        i++
                    }
                    // 即使窗口已发满也短暂等待 ACK，避免空转占满CPU。
                    try {
                        state.changed.await(25, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                while (base < total && state.acked[base]) base++
            } finally {
                state.lock.unlock()
            }
            return base >= total && !closed.get()
        } finally {
            senders.remove(mid)
        }
    }

    fun close() {
        shutdown()
    }

    private fun receiveLoop() {
        val buf = ByteArray(1600)
        while (!closed.get()) {
            try {
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val addr = packet.socketAddress as? InetSocketAddress ?: continue
                val copy = packet.data.copyOf(packet.length)
                if (copy.isEmpty()) continue
                val sealed = copy.copyOfRange(1, copy.size)
                when (copy[0]) {
                    MAGIC_HANDSHAKE -> {
                        val plain = RemoteP2pCrypto.open(probeKey, roomId, inDirection, sealed) ?: continue
                        val obj = parsePacket(plain) ?: continue
                        handleHandshakePacket(obj, addr)
                    }
                    MAGIC_SESSION -> {
                        val obj = openSessionPacket(sealed) ?: continue
                        handleSessionPacket(obj, addr)
                    }
                }
            } catch (_: SocketException) {
                break
            } catch (_: Throwable) {
                if (closed.get()) break
            }
        }
    }

    private fun parsePacket(plain: ByteArray): JSONObject? {
        val obj = try { JSONObject(String(plain, Charsets.UTF_8)) } catch (_: Exception) { return null }
        if (obj.optInt("v", 0) != VERSION) return null
        return obj
    }

    private fun handleHandshakePacket(obj: JSONObject, addr: InetSocketAddress) {
        when (obj.optString("t")) {
            "probe" -> {
                if (connected.get()) return
                val peerNonce = obj.optString("n")
                if (!RemoteP2pCrypto.isValidNonce(peerNonce)) return
                val key = deriveSessionKey(peerNonce)
                val now = System.currentTimeMillis()
                pendingSessions.entries.removeAll { now - it.value.createdAt > PENDING_SESSION_MS }
                if (pendingSessions.size >= MAX_PENDING_SESSIONS) {
                    val oldest = pendingSessions.entries.minByOrNull { it.value.createdAt }
                    if (oldest != null) pendingSessions.remove(oldest.key)
                }
                pendingSessions[peerNonce] = PendingSession(key, now)
                sendHandshake(
                    JSONObject()
                        .put("v", VERSION)
                        .put("t", "probe_ack")
                        .put("n", localNonce)
                        .put("to", peerNonce),
                    addr
                )
            }
            "probe_ack" -> {
                if (connected.get()) return
                if (obj.optString("to") != localNonce) return
                val peerNonce = obj.optString("n")
                if (!RemoteP2pCrypto.isValidNonce(peerNonce)) return
                sessionKey = deriveSessionKey(peerNonce)
                lastRemote = addr
                lastReceivedAt = System.currentTimeMillis()
                pendingSessions.clear()
                if (connected.compareAndSet(false, true)) notifyState("connected")
                sendSession(JSONObject().put("v", VERSION).put("t", "confirm"), addr)
            }
        }
    }

    private fun deriveSessionKey(peerNonce: String): ByteArray {
        val parentNonce = if (role == ROLE_PARENT) localNonce else peerNonce
        val deviceNonce = if (role == ROLE_PARENT) peerNonce else localNonce
        return RemoteP2pCrypto.deriveSessionKey(authKey, roomId, parentNonce, deviceNonce)
    }

    private fun openSessionPacket(sealed: ByteArray): JSONObject? {
        val active = sessionKey
        if (active != null) {
            val plain = RemoteP2pCrypto.open(active, roomId, inDirection, sealed) ?: return null
            return parsePacket(plain)
        }
        val now = System.currentTimeMillis()
        val copy = pendingSessions.entries.toList()
        for (entry in copy) {
            if (now - entry.value.createdAt > PENDING_SESSION_MS) continue
            val plain = RemoteP2pCrypto.open(entry.value.key, roomId, inDirection, sealed) ?: continue
            val obj = parsePacket(plain) ?: continue
            sessionKey = entry.value.key
            pendingSessions.clear()
            return obj
        }
        return null
    }

    private fun handleSessionPacket(obj: JSONObject, addr: InetSocketAddress) {
        val now = System.currentTimeMillis()
        lastReceivedAt = now
        lastRemote = addr
        if (connected.compareAndSet(false, true)) notifyState("connected")
        when (obj.optString("t")) {
            "confirm" -> { }
            "keepalive" -> sendSession(JSONObject().put("v", VERSION).put("t", "keepalive_ack"), addr)
            "keepalive_ack" -> { }
            "data" -> handleData(obj, addr)
            "ack" -> {
                val mid = obj.optString("mid")
                val seq = obj.optInt("seq", -1)
                senders[mid]?.onAck(seq)
            }
        }
    }

    private fun handleData(obj: JSONObject, addr: InetSocketAddress) {
        val mid = obj.optString("mid")
        if (!isSafeMid(mid)) return
        val seq = obj.optInt("seq", -1)
        val total = obj.optInt("total", 0)
        if (total !in 1..MAX_FRAGMENTS || seq !in 0 until total) return
        val fragment = ParentRemoteCrypto.decodeBase64(obj.optString("d")) ?: return
        if (fragment.size > FRAGMENT_BYTES) return
        sendSession(JSONObject().put("v", VERSION).put("t", "ack").put("mid", mid).put("seq", seq), addr)
        val now = System.currentTimeMillis()
        if (completed.containsKey(mid)) return
        var complete: ByteArray? = null
        var inc = incoming[mid]
        if (inc == null) {
            if (incoming.size >= MAX_INCOMING_MESSAGES) {
                val oldest = incoming.entries.minByOrNull { it.value.createdAt }
                if (oldest != null) incoming.remove(oldest.key)
            }
            inc = Incoming(total, now)
            incoming[mid] = inc
        }
        if (inc.total != total) return
        synchronized(inc) {
            if (inc.parts[seq] == null) {
                inc.parts[seq] = fragment
                inc.received++
            }
            if (inc.received == inc.total) {
                val merged = ByteArrayOutputStream()
                var ok = true
                for (part in inc.parts) {
                    if (part == null) { ok = false; break }
                    merged.write(part)
                    if (merged.size() > MAX_MESSAGE_BYTES) { ok = false; break }
                }
                if (ok) complete = merged.toByteArray()
            }
        }
        if (complete != null) {
            incoming.remove(mid)
            completed[mid] = now
            if (completed.size > MAX_COMPLETED_IDS) {
                val it = completed.entries.iterator()
                var remove = completed.size - MAX_COMPLETED_IDS / 2
                while (it.hasNext() && remove > 0) {
                    it.next()
                    it.remove()
                    remove--
                }
            }
            val payload = complete!!
            try {
                workers.execute {
                    try { onMessage(payload) } catch (_: Throwable) { }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun sendFragment(
        mid: String,
        seq: Int,
        total: Int,
        payload: ByteArray,
        addr: InetSocketAddress
    ) {
        val start = seq * FRAGMENT_BYTES
        val end = minOf(payload.size, start + FRAGMENT_BYTES)
        val slice = if (start < end) payload.copyOfRange(start, end) else ByteArray(0)
        val obj = JSONObject()
            .put("v", VERSION)
            .put("t", "data")
            .put("mid", mid)
            .put("seq", seq)
            .put("total", total)
            .put("d", ParentRemoteCrypto.encodeBase64(slice))
        sendSession(obj, addr)
    }

    private fun sendHandshake(obj: JSONObject, addr: InetSocketAddress): Boolean =
        sendSealed(MAGIC_HANDSHAKE, probeKey, obj, addr)

    private fun sendSession(obj: JSONObject, addr: InetSocketAddress): Boolean {
        val key = sessionKey ?: return false
        return sendSealed(MAGIC_SESSION, key, obj, addr)
    }

    private fun sendSealed(magic: Byte, key: ByteArray, obj: JSONObject, addr: InetSocketAddress): Boolean {
        if (closed.get()) return false
        return try {
            val sealed = RemoteP2pCrypto.seal(
                key,
                roomId,
                outDirection,
                obj.toString().toByteArray(Charsets.UTF_8)
            )
            if (sealed.size + 1 > MAX_DATAGRAM_BYTES) return false
            val packet = ByteArray(sealed.size + 1)
            packet[0] = magic
            System.arraycopy(sealed, 0, packet, 1, sealed.size)
            synchronized(sendLock) {
                socket.send(DatagramPacket(packet, packet.size, addr))
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun punchLoop() {
        var lastSent = 0L
        while (!closed.get() && !connected.get()) {
            val now = System.currentTimeMillis()
            if (now - startedAt >= PUNCH_DURATION_MS) break
            if (now - lastSent >= PUNCH_INTERVAL_MS) {
                lastSent = now
                val probe = JSONObject().put("v", VERSION).put("t", "probe").put("n", localNonce)
                for (c in remoteCandidates) sendHandshake(probe, c)
            }
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                if (closed.get()) return
            }
        }
        if (!closed.get() && !connected.get()) {
            notifyState("failed")
            shutdown()
        }
    }

    private fun housekeepingLoop() {
        var lastKeepalive = 0L
        while (!closed.get()) {
            try {
                Thread.sleep(500)
            } catch (_: InterruptedException) {
                if (closed.get()) return
            }
            if (closed.get()) break
            val now = System.currentTimeMillis()
            if (!connected.get()) continue
            val remote = lastRemote ?: continue
            if (now - lastReceivedAt > IDLE_TIMEOUT_MS) {
                if (connected.compareAndSet(true, false)) {
                    notifyState("disconnected")
                    shutdown()
                }
                break
            }
            if (now - lastKeepalive >= KEEPALIVE_INTERVAL_MS) {
                lastKeepalive = now
                sendSession(JSONObject().put("v", VERSION).put("t", "keepalive"), remote)
            }
        }
    }

    private fun startThread(name: String, body: () -> Unit) {
        val thread = Thread({
            try {
                body()
            } catch (_: Throwable) {
            }
        }, "sotv-p2p-$role-$name-$localPort")
        thread.isDaemon = true
        when (name) {
            "recv" -> receiveThread = thread
            "punch" -> punchThread = thread
            "house" -> houseThread = thread
        }
        thread.start()
    }

    private fun shutdown() {
        if (!closed.compareAndSet(false, true)) return
        connected.set(false)
        try { socket.close() } catch (_: Throwable) { }
        val current = Thread.currentThread()
        val r = receiveThread
        if (r != null && r !== current) r.interrupt()
        val p = punchThread
        if (p != null && p !== current) p.interrupt()
        val h = houseThread
        if (h != null && h !== current) h.interrupt()
        try { workers.shutdownNow() } catch (_: Throwable) { }
    }

    private fun notifyState(state: String) {
        try { onState(state) } catch (_: Throwable) { }
    }

    private fun stunQuery(server: String, timeoutMs: Int): InetSocketAddress? {
        val colon = server.lastIndexOf(':')
        if (colon <= 0) return null
        val host = server.substring(0, colon).trim()
        val port = server.substring(colon + 1).trim().toIntOrNull() ?: return null
        if (port !in 1..65535 || host.isEmpty()) return null
        val serverAddr = try {
            InetAddress.getAllByName(host).firstOrNull { it is Inet4Address }
        } catch (_: Exception) {
            null
        } ?: return null
        val tx = ByteArray(12)
        rng.nextBytes(tx)
        val request = ByteArray(20)
        putU16(request, 0, 0x0001)
        putU16(request, 2, 0)
        putU32(request, 4, 0x2112A442)
        System.arraycopy(tx, 0, request, 8, 12)
        var oldTimeout = 0
        try {
            oldTimeout = socket.soTimeout
            val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(100)
            socket.soTimeout = timeoutMs.coerceAtLeast(100)
            synchronized(sendLock) {
                socket.send(DatagramPacket(request, request.size, InetSocketAddress(serverAddr, port)))
            }
            while (!closed.get()) {
                val remain = deadline - System.currentTimeMillis()
                if (remain <= 0) break
                socket.soTimeout = remain.toInt().coerceAtLeast(50)
                val buf = ByteArray(1500)
                val packet = DatagramPacket(buf, buf.size)
                socket.receive(packet)
                val parsed = parseStunResponse(packet.data.copyOf(packet.length), tx)
                if (parsed != null) return parsed
            }
        } catch (_: Exception) {
        } finally {
            try {
                if (!socket.isClosed) socket.soTimeout = oldTimeout
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun addCandidate(out: MutableSet<Candidate>, host: String?, port: Int) {
        if (host == null || out.size >= MAX_LOCAL_CANDIDATES) return
        if (!isIpv4Literal(host) || port !in 1..65535) return
        out.add(Candidate(host, port))
    }

    private fun randomId(): String {
        val bytes = ByteArray(8)
        rng.nextBytes(bytes)
        val hex = "0123456789abcdef"
        val sb = StringBuilder(16)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4])
            sb.append(hex[v and 0xF])
        }
        return sb.toString()
    }

    private fun isSafeMid(mid: String): Boolean {
        if (mid.isEmpty() || mid.length > 64) return false
        for (ch in mid) {
            val ok = (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9') || ch == '_' || ch == '-'
            if (!ok) return false
        }
        return true
    }

    private class SendState(val total: Int) {
        val acked = BooleanArray(total)
        val lock = ReentrantLock()
        val changed = lock.newCondition()

        fun onAck(seq: Int) {
            if (seq !in acked.indices) return
            lock.lock()
            try {
                if (!acked[seq]) {
                    acked[seq] = true
                    changed.signalAll()
                }
            } finally {
                lock.unlock()
            }
        }
    }

    private class Incoming(val total: Int, val createdAt: Long) {
        val parts = arrayOfNulls<ByteArray>(total)
        var received = 0
    }

    private class PendingSession(val key: ByteArray, val createdAt: Long)

    companion object {
        const val VERSION = 2
        const val ROLE_PARENT = "parent"
        const val ROLE_DEVICE = "device"
        const val MAX_MESSAGE_BYTES = 512 * 1024
        const val MAX_REQUEST_BODY_BYTES = 16 * 1024
        const val FRAGMENT_BYTES = 768
        const val MAX_FRAGMENTS = MAX_MESSAGE_BYTES / FRAGMENT_BYTES + 1
        private const val MAGIC_HANDSHAKE: Byte = 'P'.code.toByte()
        private const val MAGIC_SESSION: Byte = 'S'.code.toByte()
        private const val MAX_PENDING_SESSIONS = 4
        private const val PENDING_SESSION_MS = 35_000L
        private const val WINDOW = 16
        private const val RTO_MS = 320L
        private const val PUNCH_INTERVAL_MS = 220L
        private const val PUNCH_DURATION_MS = 8000L
        private const val KEEPALIVE_INTERVAL_MS = 10_000L
        private const val IDLE_TIMEOUT_MS = 35_000L
        private const val STUN_TIMEOUT_MS = 1200L
        private const val STUN_BUDGET_MS = 2800L
        private const val MAX_LOCAL_CANDIDATES = 8
        private const val MAX_REMOTE_CANDIDATES = 10
        private const val MAX_COMPLETED_IDS = 256
        private const val MAX_INCOMING_MESSAGES = 64
        private const val MAX_DATAGRAM_BYTES = 1400
        private val MAGIC_COOKIE_BYTES = byteArrayOf(0x21, 0x12, 0xA4.toByte(), 0x42)

        val DEFAULT_STUN_SERVERS = listOf(
            "stun.cloudflare.com:3478",
            "stun.qq.com:3478",
            "stun.l.google.com:19302"
        )

        fun candidatesToJson(list: List<Candidate>): JSONArray {
            val arr = JSONArray()
            for (c in list.take(MAX_REMOTE_CANDIDATES)) {
                arr.put(JSONObject().put("a", c.host).put("p", c.port))
            }
            return arr
        }

        /** 只接受 IPv4 字面量，避免把任意域名交给 InetAddress 解析而引入额外外联。 */
        fun parseCandidates(arr: JSONArray?): List<Candidate> {
            if (arr == null) return emptyList()
            val out = LinkedHashSet<Candidate>()
            var i = 0
            while (i < arr.length() && out.size < MAX_REMOTE_CANDIDATES) {
                val obj = arr.optJSONObject(i)
                i++
                if (obj == null) continue
                val host = obj.optString("a", "").trim()
                val port = obj.optInt("p", 0)
                if (isIpv4Literal(host) && port in 1..65535) out.add(Candidate(host, port))
            }
            return out.toList()
        }

        private fun isIpv4Literal(host: String): Boolean {
            if (host.isEmpty() || host.length > 15) return false
            val parts = host.split('.')
            if (parts.size != 4) return false
            var allZero = true
            for (part in parts) {
                if (part.isEmpty() || part.length > 3) return false
                for (ch in part) if (ch !in '0'..'9') return false
                val v = part.toIntOrNull() ?: return false
                if (v !in 0..255) return false
                if (v != 0) allZero = false
            }
            return !allZero
        }

        /**
         * 解析 STUN Binding 成功响应中的 XOR-MAPPED-ADDRESS（兼容 MAPPED-ADDRESS）。
         * 仅处理 IPv4；校验事务 ID 与协议头，返回 null 表示不是本次请求的可用应答。
         */
        fun parseStunResponse(data: ByteArray, expectedTx: ByteArray): InetSocketAddress? {
            if (data.size < 20 || expectedTx.size != 12) return null
            if (readU16(data, 0) != 0x0101) return null
            if (readU32(data, 4) != 0x2112A442) return null
            var same = true
            for (i in 0 until 12) if (data[8 + i] != expectedTx[i]) { same = false; break }
            if (!same) return null
            val msgLen = readU16(data, 2)
            val end = minOf(data.size, 20 + msgLen)
            var off = 20
            while (off + 4 <= end) {
                val type = readU16(data, off)
                val len = readU16(data, off + 2)
                val valueOff = off + 4
                if (valueOff + len > end) break
                if ((type == 0x0020 || type == 0x0001) && len >= 8) {
                    val family = data[valueOff + 1].toInt() and 0xFF
                    if (family == 0x01) {
                        val encodedPort = readU16(data, valueOff + 2)
                        val port = if (type == 0x0020) encodedPort xor 0x2112 else encodedPort
                        val addrBytes = ByteArray(4)
                        for (i in 0 until 4) {
                            val b = data[valueOff + 4 + i]
                            addrBytes[i] = if (type == 0x0020) (b.toInt() xor MAGIC_COOKIE_BYTES[i].toInt()).toByte() else b
                        }
                        return try {
                            InetSocketAddress(InetAddress.getByAddress(addrBytes), port)
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
                off = valueOff + ((len + 3) and 3.inv())
            }
            return null
        }

        private fun readU16(data: ByteArray, off: Int): Int =
            ((data[off].toInt() and 0xFF) shl 8) or (data[off + 1].toInt() and 0xFF)

        private fun readU32(data: ByteArray, off: Int): Int =
            ((data[off].toInt() and 0xFF) shl 24) or
                ((data[off + 1].toInt() and 0xFF) shl 16) or
                ((data[off + 2].toInt() and 0xFF) shl 8) or
                (data[off + 3].toInt() and 0xFF)

        private fun putU16(data: ByteArray, off: Int, value: Int) {
            data[off] = ((value ushr 8) and 0xFF).toByte()
            data[off + 1] = (value and 0xFF).toByte()
        }

        private fun putU32(data: ByteArray, off: Int, value: Int) {
            data[off] = ((value ushr 24) and 0xFF).toByte()
            data[off + 1] = ((value ushr 16) and 0xFF).toByte()
            data[off + 2] = ((value ushr 8) and 0xFF).toByte()
            data[off + 3] = (value and 0xFF).toByte()
        }
    }
}
