package com.studyontv.tv

import com.studyontv.runtime.RuntimeSpeechAudioPlayer
import org.json.JSONObject

/** 语音音频路由与 PCM 播放薄壳，完整逻辑由 `:runtime` 的 [RuntimeSpeechAudioPlayer] 承载。 */
internal object SpeechAudioPlayer {
    internal fun resolveAudioUsage(
        musicMuted: Boolean,
        sdkInt: Int,
        accessibilityAudible: Boolean,
        alarmAudible: Boolean,
        notificationAudible: Boolean,
        avoidAccessibilityStream: Boolean = false
    ): Int = RuntimeSpeechAudioPlayer.resolveAudioUsage(
        musicMuted, sdkInt, accessibilityAudible, alarmAudible, notificationAudible, avoidAccessibilityStream
    )

    internal fun computeFallbackGain(usage: Int, musicRatio: Float?, fallbackRatio: Float?): Float =
        RuntimeSpeechAudioPlayer.computeFallbackGain(usage, musicRatio, fallbackRatio)

    internal fun fallbackStreamRecentlyActive(graceMs: Long = 5_000L): Boolean {
        val raw = try {
            RuntimeManager.withFallback {
                it.handleBridge("speech_speaking_state", JSONObject().put("fallbackGraceMs", graceMs).toString())
            }
        } catch (_: Throwable) {
            null
        }
        if (!raw.isNullOrEmpty()) {
            try {
                val obj = JSONObject(raw)
                if (obj.optBoolean("handled")) return obj.optBoolean("fallbackStreamRecentlyActive")
            } catch (_: Exception) { }
        }
        return RuntimeSpeechAudioPlayer.fallbackStreamRecentlyActive(graceMs)
    }

    fun validatePcmBufferSize(minBytes: Int): Int = RuntimeSpeechAudioPlayer.validatePcmBufferSize(minBytes)
    fun validateAudioTrackState(state: Int) = RuntimeSpeechAudioPlayer.validateAudioTrackState(state)
    fun validatePcmWrite(written: Int, isCurrent: Boolean): Int = RuntimeSpeechAudioPlayer.validatePcmWrite(written, isCurrent)
}
