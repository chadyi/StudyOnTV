package com.studyontv.runtime

import android.os.Build
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 微软 Edge 在线朗读 WebSocket 客户端与协议编解码（迁入 `:runtime` 后支持热更新）。
 * 除时钟偏差 403 自动校准外，针对国内网络高发的 TLS 对端重置与读超时支持自动切下一个 IPv4 地址重试一次。
 */
object RuntimeEdgeTts {
    const val MAX_AUDIO_BYTES = 4 * 1024 * 1024
    private const val PORT = 443
    private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
    private val HTTP_STATUS_LINE_RE = Regex("^HTTP/\\d+\\.\\d+\\s+(\\d{3})(?:\\s.*)?$")
    private val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray()

    @Volatile private var clockSkewMs = 0L

    class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)
    class Handshake403Exception(message: String, val serverMillis: Long?) : IllegalStateException(message)
    class HandshakeTransientHttpException(val statusCode: Int, message: String) : IllegalStateException(message)

    val VOICES: List<String> get() = RuntimeMessagingProtocol.edgeTtsConfig().voices
    private val cfg get() = RuntimeMessagingProtocol.edgeTtsConfig()

    fun defaultVoice(language: String): String = RuntimeMessagingProtocol.defaultEdgeVoice(language)
    fun resolveEffectiveVoice(text: String, configuredVoice: String, language: String): String =
        RuntimeMessagingProtocol.resolveEdgeVoice(text, configuredVoice, language)
    fun escapeXml(s: String): String = RuntimeMessagingProtocol.escapeXml(s)

    fun hasSpeakableContent(text: String): Boolean {
        for (ch in text) if (Character.isLetterOrDigit(ch)) return true
        return false
    }

    fun requireOnlineAllowed(localOnly: Boolean = isLocalOnly()) {
        if (localOnly) throw IllegalStateException("仅本地隐私版（EU Local-Only）已禁用 Edge 在线语音")
    }

    private fun isLocalOnly(): Boolean = RuntimeOsController.currentKernel()?.env?.localOnly == true

    fun shouldRetryAfter403(usedNowMs: Long, serverMs: Long?): Boolean {
        if (serverMs == null) return false
        return secMsGec(serverMs) != secMsGec(usedNowMs) || kotlin.math.abs(serverMs - usedNowMs) >= 60_000L
    }

    fun isTransientNetworkError(error: Throwable): Boolean =
        error is SocketException ||
            error is EOFException ||
            error is SSLException ||
            error is SocketTimeoutException ||
            error is HandshakeTransientHttpException

    fun orderAddressesIpv4First(addresses: List<InetAddress>): List<InetAddress> {
        val v4 = addresses.filterIsInstance<Inet4Address>()
        val other = addresses.filter { it !is Inet4Address }
        return v4 + other
    }

    fun encodeBase64(bytes: ByteArray): String {
        val out = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i++].toInt() and 0xFF
            val has1 = i < bytes.size
            val b1 = if (has1) bytes[i++].toInt() and 0xFF else 0
            val has2 = i < bytes.size
            val b2 = if (has2) bytes[i++].toInt() and 0xFF else 0
            out.append(B64_CHARS[b0 ushr 2])
            out.append(B64_CHARS[((b0 and 0x03) shl 4) or (b1 ushr 4)])
            out.append(if (has1) B64_CHARS[((b1 and 0x0F) shl 2) or (b2 ushr 6)] else '=')
            out.append(if (has2) B64_CHARS[b2 and 0x3F] else '=')
        }
        return out.toString()
    }

    fun secMsGec(nowMillis: Long = System.currentTimeMillis()): String {
        var ticks = (nowMillis / 1000L) + 11_644_473_600L
        ticks -= ticks % 300L
        ticks *= 10_000_000L
        val raw = "$ticks${cfg.trustedToken}".toByteArray(Charsets.US_ASCII)
        return RuntimeEdgeGecV2.encode(raw)
    }

    fun parseHttpDate(value: String?): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val formats = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEEE, dd-MMM-yy HH:mm:ss zzz",
            "EEE MMM d HH:mm:ss yyyy"
        )
        for (pattern in formats) {
            try {
                val fmt = SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("GMT") }
                return fmt.parse(text)?.time
            } catch (_: Exception) { }
        }
        return null
    }

    fun parseHttpStatusCode(statusLine: String): Int? =
        HTTP_STATUS_LINE_RE.matchEntire(statusLine.trim())?.groupValues?.get(1)?.toIntOrNull()

    fun expectedAccept(wsKey: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest((wsKey + WS_GUID).toByteArray(Charsets.US_ASCII))
        return encodeBase64(digest)
    }

    fun validateHandshakeResponse(statusLine: String, headers: Map<String, String>, wsKey: String) {
        val code = parseHttpStatusCode(statusLine)
        if (code == 403) {
            throw Handshake403Exception("Edge 语音握手失败：$statusLine", parseHttpDate(headers["date"]))
        }
        if (code != null && code in listOf(429, 500, 502, 503, 504)) {
            throw HandshakeTransientHttpException(code, "Edge 语音握手失败：$statusLine")
        }
        require(code == 101) { "Edge 语音握手失败：$statusLine" }
        val accept = headers["sec-websocket-accept"].orEmpty().trim()
        require(accept == expectedAccept(wsKey)) { "Edge 语音握手校验失败（Sec-WebSocket-Accept 不匹配）" }
    }

    fun parseCloseInfo(payload: ByteArray): Pair<Int?, String> {
        if (payload.size < 2) return null to ""
        val code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        val reason = if (payload.size > 2) String(payload, 2, payload.size - 2, Charsets.UTF_8).trim() else ""
        return code to reason
    }

    fun readMessage(input: InputStream, onControl: (Frame) -> Boolean = { it.opcode != 0x8 }): Frame? {
        var fragOpcode = -1
        val fragBuffer = ByteArrayOutputStream()
        while (true) {
            val frame = readFrame(input) ?: return null
            if (frame.opcode >= 0x8) {
                if (!onControl(frame)) return null
                continue
            }
            if (frame.opcode != 0x0) {
                require(fragOpcode == -1) { "Edge WebSocket 分片未结束又收到新消息帧" }
                if (frame.fin) return frame
                fragOpcode = frame.opcode
                fragBuffer.reset()
                fragBuffer.write(frame.payload)
            } else {
                require(fragOpcode != -1) { "Edge WebSocket 收到孤立的连续分片帧" }
                require(fragBuffer.size() + frame.payload.size <= MAX_AUDIO_BYTES) { "Edge 帧过大" }
                fragBuffer.write(frame.payload)
                if (frame.fin) return Frame(true, fragOpcode, fragBuffer.toByteArray())
            }
        }
    }

    fun readFrame(input: InputStream): Frame? {
        val first = input.read()
        if (first < 0) return null
        val second = input.read()
        if (second < 0) return null
        val fin = (first and 0x80) != 0
        val opcode = first and 0x0F
        val masked = (second and 0x80) != 0
        var len = (second and 0x7F).toLong()
        if (len == 126L) {
            val b1 = input.read(); val b2 = input.read()
            if (b1 < 0 || b2 < 0) throw EOFException()
            len = (((b1 and 0xFF) shl 8) or (b2 and 0xFF)).toLong()
        } else if (len == 127L) {
            var v = 0L
            for (i in 0 until 8) {
                val b = input.read(); if (b < 0) throw EOFException()
                v = (v shl 8) or (b.toLong() and 0xFFL)
            }
            len = v
        }
        require(len in 0..MAX_AUDIO_BYTES) { "Edge 帧过大" }
        val mask = if (masked) readExact(input, 4) else null
        val payload = readExact(input, len.toInt())
        if (mask != null) {
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        return Frame(fin, opcode, payload)
    }

    fun encodeFrame(opcode: Int, payload: ByteArray, masked: Boolean = true, fin: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write((if (fin) 0x80 else 0x00) or (opcode and 0x0F))
        val maskBit = if (masked) 0x80 else 0x00
        val len = payload.size
        when {
            len <= 125 -> out.write(maskBit or len)
            len <= 65535 -> {
                out.write(maskBit or 126)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(maskBit or 127)
                for (shift in 56 downTo 0 step 8) out.write(((len.toLong() ushr shift) and 0xFF).toInt())
            }
        }
        if (masked) {
            val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
            out.write(mask)
            val maskedPayload = ByteArray(len) { i -> (payload[i].toInt() xor mask[i % 4].toInt()).toByte() }
            out.write(maskedPayload)
        } else {
            out.write(payload)
        }
        return out.toByteArray()
    }

    fun synthesize(text: String, voice: String, language: String = "", rate: Double = 1.0, localOnly: Boolean = isLocalOnly()): ByteArray {
        requireOnlineAllowed(localOnly)
        require(hasSpeakableContent(text)) { "朗读内容不含可发声文字" }
        val chosenVoice = resolveEffectiveVoice(text, voice, language)
        val pct = (((rate.coerceIn(0.6, 1.5)) - 1.0) * 100.0).toInt()
        val rateStr = if (pct >= 0) "+${pct}%" else "${pct}%"
        return synthesizeWithRetry(text, chosenVoice, rateStr, addressOffset = 0, transientRetriesLeft = 2)
    }

    private fun synthesizeWithRetry(
        text: String,
        chosenVoice: String,
        rateStr: String,
        addressOffset: Int,
        transientRetriesLeft: Int
    ): ByteArray {
        val usedNowMs = System.currentTimeMillis() + clockSkewMs
        return try {
            synthesizeOnce(text, chosenVoice, rateStr, usedNowMs, addressOffset)
        } catch (e: Handshake403Exception) {
            val serverMs = e.serverMillis
            if (serverMs == null || !shouldRetryAfter403(usedNowMs, serverMs)) {
                throw IllegalStateException(e.message ?: "Edge 语音握手被拒绝（HTTP 403）")
            }
            clockSkewMs = serverMs - System.currentTimeMillis()
            try {
                synthesizeOnce(text, chosenVoice, rateStr, serverMs, addressOffset)
            } catch (retryErr: Handshake403Exception) {
                throw IllegalStateException(retryErr.message ?: "Edge 语音握手被拒绝（HTTP 403）")
            }
        } catch (e: Throwable) {
            if (transientRetriesLeft <= 0 || !isTransientNetworkError(e)) throw e
            if (e is HandshakeTransientHttpException) {
                try { Thread.sleep(if (transientRetriesLeft >= 2) 250L else 600L) } catch (_: InterruptedException) { }
            }
            synthesizeWithRetry(text, chosenVoice, rateStr, addressOffset = addressOffset + 1, transientRetriesLeft = transientRetriesLeft - 1)
        }
    }

    private fun openTlsSocket(addressOffset: Int): SSLSocket {
        val host = cfg.host
        val resolved = orderAddressesIpv4First(InetAddress.getAllByName(host).toList())
        val candidates = if (resolved.isEmpty()) {
            listOf<InetAddress?>(null)
        } else {
            val n = resolved.size
            val shift = ((addressOffset % n) + n) % n
            (0 until minOf(n, 4)).map { i -> resolved[(shift + i) % n] }
        }
        var lastError: Throwable? = null
        for (addr in candidates) {
            val raw = Socket()
            try {
                val target = if (addr != null) InetSocketAddress(addr, PORT) else InetSocketAddress(host, PORT)
                raw.connect(target, 4_500)
                raw.soTimeout = 15_000
                val sslFactory = SSLSocketFactory.getDefault() as SSLSocketFactory
                return (sslFactory.createSocket(raw, host, PORT, true) as SSLSocket).apply {
                    soTimeout = 15_000
                    configureTlsSocket(this, host)
                    startHandshake()
                    if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, session)) {
                        throw SSLPeerUnverifiedException("Hostname $host not verified")
                    }
                }
            } catch (e: Throwable) {
                try { raw.close() } catch (_: Exception) { }
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("无法连接 Edge 语音服务")
    }

    private fun configureTlsSocket(socket: SSLSocket, host: String) {
        val supported = socket.supportedProtocols.orEmpty()
        val preferred = listOf("TLSv1.3", "TLSv1.2").filter { it in supported }
        if (preferred.isNotEmpty()) {
            try { socket.enabledProtocols = preferred.toTypedArray() } catch (_: Throwable) { }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            socket.sslParameters = socket.sslParameters.apply {
                serverNames = listOf(SNIHostName(host))
                endpointIdentificationAlgorithm = "HTTPS"
            }
        } else {
            try { socket.javaClass.getMethod("setHostname", String::class.java).invoke(socket, host) } catch (_: Throwable) { }
            try { socket.javaClass.getMethod("setUseSessionTickets", Boolean::class.javaPrimitiveType).invoke(socket, true) } catch (_: Throwable) { }
        }
    }

    private fun synthesizeOnce(
        text: String,
        chosenVoice: String,
        rateStr: String,
        nowMillis: Long,
        addressOffset: Int
    ): ByteArray {
        val c = cfg
        val connId = UUID.randomUUID().toString().replace("-", "")
        val muid = randomHex(16)
        val path = "/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=${c.trustedToken}" +
            "&Sec-MS-GEC=${secMsGec(nowMillis)}" +
            "&Sec-MS-GEC-Version=2-${c.chromiumVersion}" +
            "&ConnectionId=$connId"

        val socket = openTlsSocket(addressOffset)
        try {
            val out = socket.outputStream
            val input = BufferedInputStream(socket.inputStream, 16 * 1024)
            handshake(input, out, path, muid)

            val ts = isoTimestamp(nowMillis)
            sendTextFrame(out, RuntimeMessagingProtocol.buildEdgeConfigMessage(ts))

            val reqId = UUID.randomUUID().toString().replace("-", "")
            sendTextFrame(out, RuntimeMessagingProtocol.buildEdgeSsmlMessage(reqId, ts, chosenVoice, rateStr, text))

            val audio = ByteArrayOutputStream()
            var closeDetail = ""
            while (true) {
                val message = readMessage(input) { control ->
                    when (control.opcode) {
                        0x8 -> {
                            val (code, reason) = parseCloseInfo(control.payload)
                            closeDetail = listOfNotNull(code?.let { "code=$it" }, reason.takeIf { it.isNotEmpty() }).joinToString(" ")
                            false
                        }
                        0x9 -> {
                            sendFrame(out, 0xA, control.payload)
                            true
                        }
                        else -> true
                    }
                } ?: break
                when (message.opcode) {
                    0x1 -> {
                        val msg = String(message.payload, Charsets.UTF_8)
                        if (msg.contains("Path:turn.end")) break
                    }
                    0x2 -> {
                        val data = message.payload
                        if (data.size >= 2) {
                            val headerLen = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
                            val bodyStart = 2 + headerLen
                            if (bodyStart < data.size) {
                                require(audio.size() + (data.size - bodyStart) <= MAX_AUDIO_BYTES) { "Edge 语音返回数据过大" }
                                audio.write(data, bodyStart, data.size - bodyStart)
                            }
                        }
                    }
                }
            }
            try { sendFrame(out, 0x8, ByteArray(0)) } catch (_: Exception) { }
            val result = audio.toByteArray()
            require(result.isNotEmpty()) {
                if (closeDetail.isNotEmpty()) "Edge 语音返回空音频（$closeDetail）" else "Edge 语音返回空音频"
            }
            return result
        } finally {
            try { socket.close() } catch (_: Exception) { }
        }
    }

    private fun handshake(input: BufferedInputStream, out: OutputStream, path: String, muid: String) {
        val c = cfg
        val keyBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val wsKey = encodeBase64(keyBytes)
        val req = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\n")
            append("Host: ").append(c.host).append("\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Key: ").append(wsKey).append("\r\n")
            append("Sec-WebSocket-Version: 13\r\n")
            append("Origin: ").append(c.origin).append("\r\n")
            append("User-Agent: ").append(c.userAgent).append("\r\n")
            append("Pragma: no-cache\r\n")
            append("Cache-Control: no-cache\r\n")
            append("Cookie: muid=").append(muid).append(";\r\n\r\n")
        }
        out.write(req.toByteArray(Charsets.US_ASCII))
        out.flush()

        val statusLine = readHttpLine(input)
        val headers = HashMap<String, String>()
        while (true) {
            val line = readHttpLine(input)
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase(Locale.US)] = line.substring(colon + 1).trim()
        }
        validateHandshakeResponse(statusLine, headers, wsKey)
    }

    private fun readHttpLine(input: BufferedInputStream): String {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) throw EOFException("Edge 语音连接意外关闭")
            if (b == '\n'.code) {
                val arr = buf.toByteArray()
                val len = if (arr.isNotEmpty() && arr[arr.size - 1] == '\r'.code.toByte()) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.UTF_8)
            }
            buf.write(b)
            require(buf.size() <= 8192) { "Edge 响应头过长" }
        }
    }

    private fun readExact(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var off = 0
        while (off < size) {
            val n = input.read(out, off, size - off)
            if (n < 0) throw EOFException()
            off += n
        }
        return out
    }

    private fun sendTextFrame(out: OutputStream, text: String) = sendFrame(out, 0x1, text.toByteArray(Charsets.UTF_8))

    private fun sendFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        val encoded = encodeFrame(opcode, payload, masked = true, fin = true)
        synchronized(out) {
            out.write(encoded)
            out.flush()
        }
    }

    private fun isoTimestamp(nowMillis: Long): String {
        val fmt = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date(nowMillis))
    }

    private fun randomHex(bytes: Int): String =
        ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02X".format(Locale.US, it) }
}
