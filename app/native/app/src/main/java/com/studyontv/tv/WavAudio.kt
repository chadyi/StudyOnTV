package com.studyontv.tv

import com.studyontv.runtime.RuntimeAudioCodec

/** WAV / PCM 编解码薄壳，核心实现由 `:runtime` 的 [RuntimeAudioCodec] 承载。 */
object WavAudio {
    fun isWave(bytes: ByteArray): Boolean = RuntimeAudioCodec.isWave(bytes)
    fun parse(bytes: ByteArray): RuntimeAudioCodec.Pcm? = RuntimeAudioCodec.parseWav(bytes)
    fun normalizePcm(
        pcm: RuntimeAudioCodec.Pcm,
        targetRms: Double = 0.16,
        maxGain: Double = 3.5,
        peakCeiling: Double = 0.92
    ): RuntimeAudioCodec.Pcm = RuntimeAudioCodec.normalizePcm(pcm, targetRms, maxGain, peakCeiling)
}
