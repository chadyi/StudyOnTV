package com.studyontv.tv

import com.studyontv.runtime.RuntimeEdgeTts

/** Edge TTS 协议参数委托薄壳，核心编解码由 `:runtime` 的 [RuntimeEdgeTts] 承载。 */
internal object EdgeTtsProtocol {
    val HOST: String get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().host }
    val TRUSTED_TOKEN: String get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().trustedToken }
    val CHROMIUM_VERSION: String get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().chromiumVersion }
    val USER_AGENT: String get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().userAgent }
    val ORIGIN: String get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().origin }
    val OUTPUT_FORMAT: String get() = RuntimeManager.withFallback { it.protocols.edgeTtsConfig().outputFormat }
    const val MAX_AUDIO_BYTES = RuntimeEdgeTts.MAX_AUDIO_BYTES
}
