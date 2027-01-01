package com.studyontv.tv

import com.studyontv.runtime.RuntimeEdgeTts
import java.io.InputStream
import java.net.InetAddress

/** 微软 Edge 在线朗读薄壳，完整协议与连接重试逻辑由 `:runtime` 的 [RuntimeEdgeTts] 承载。 */
object EdgeTts {
    val VOICES: List<String> get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().voices }

    fun defaultVoice(language: String): String =
        RuntimeManager.withFallback { it.protocols.defaultEdgeVoice(language) }

    internal fun hasSpeakableContent(text: String): Boolean = RuntimeEdgeTts.hasSpeakableContent(text)

    internal fun resolveEffectiveVoice(text: String, configuredVoice: String, language: String): String =
        RuntimeManager.withFallback { it.protocols.resolveEdgeVoice(text, configuredVoice, language) }

    internal fun requireOnlineAllowed(localOnly: Boolean = LocalOnlyGuard.enabled) =
        RuntimeEdgeTts.requireOnlineAllowed(localOnly)

    internal fun shouldRetryAfter403(usedNowMs: Long, serverMs: Long?): Boolean =
        RuntimeEdgeTts.shouldRetryAfter403(usedNowMs, serverMs)

    internal fun orderAddressesIpv4First(addresses: List<InetAddress>): List<InetAddress> =
        RuntimeEdgeTts.orderAddressesIpv4First(addresses)

    fun synthesize(text: String, voice: String, language: String = "", rate: Double = 1.0): ByteArray =
        RuntimeEdgeTts.synthesize(text, voice, language, rate, LocalOnlyGuard.enabled)

    internal fun secMsGec(nowMillis: Long = System.currentTimeMillis()): String = RuntimeEdgeTts.secMsGec(nowMillis)
    internal fun parseHttpDate(value: String?): Long? = RuntimeEdgeTts.parseHttpDate(value)
    internal fun parseHttpStatusCode(statusLine: String): Int? = RuntimeEdgeTts.parseHttpStatusCode(statusLine)
    internal fun expectedAccept(wsKey: String): String = RuntimeEdgeTts.expectedAccept(wsKey)
    internal fun validateHandshakeResponse(statusLine: String, headers: Map<String, String>, wsKey: String) =
        RuntimeEdgeTts.validateHandshakeResponse(statusLine, headers, wsKey)
    internal fun parseCloseInfo(payload: ByteArray): Pair<Int?, String> = RuntimeEdgeTts.parseCloseInfo(payload)
    internal fun readMessage(input: InputStream, onControl: (RuntimeEdgeTts.Frame) -> Boolean = { it.opcode != 0x8 }): RuntimeEdgeTts.Frame? =
        RuntimeEdgeTts.readMessage(input, onControl)
    internal fun readFrame(input: InputStream): RuntimeEdgeTts.Frame? = RuntimeEdgeTts.readFrame(input)
    internal fun encodeFrame(opcode: Int, payload: ByteArray, masked: Boolean = true, fin: Boolean = true): ByteArray =
        RuntimeEdgeTts.encodeFrame(opcode, payload, masked, fin)
    internal fun escapeXml(s: String): String = RuntimeManager.withFallback { it.protocols.escapeXml(s) }
}
