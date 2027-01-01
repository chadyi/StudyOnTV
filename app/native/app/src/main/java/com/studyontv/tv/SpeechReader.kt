package com.studyontv.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.studyontv.runtime.RuntimeCloudSpeech
import com.studyontv.runtime.RuntimeSpeechAudioPlayer
import com.studyontv.runtime.RuntimeSpeechEngine
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection

/**
 * 朗读与音频播放薄壳：全部引擎调度、云端合成、解码、音频复用与超时恢复均托管至 `:runtime`（[RuntimeSpeechEngine]），
 * 宿主仅保留入口转发与 WebView 回调桥接。
 */
object SpeechReader {
    val LANGUAGES: List<String> get() = RuntimeCloudSpeech.LANGUAGES
    val whitelist: List<String> get() = RuntimeSpeechEngine.whitelist
    val DEEPSEEK_VOICES: List<String> get() = RuntimeCloudSpeech.DEEPSEEK_VOICES
    val RECOGNIZE_MODES: List<String> get() = RuntimeCloudSpeech.RECOGNIZE_MODES
    val READ_SCOPES: List<String> get() = RuntimeCloudSpeech.READ_SCOPES
    internal const val START_TIMEOUT_MS = RuntimeSpeechEngine.START_TIMEOUT_MS

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var activeNotice: ((JSONObject) -> Unit)? = null

    private fun callRuntime(action: String, payload: JSONObject = JSONObject()): JSONObject? {
        val raw = try {
            RuntimeManager.withFallback { it.handleBridge(action, payload.toString()) }
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            JSONObject(raw).takeIf { it.optBoolean("handled") }
        } catch (_: Exception) {
            null
        }
    }

    internal fun deliverRuntimeNotice(payloadJson: String) {
        val callback = activeNotice ?: return
        val copy = try { JSONObject(payloadJson) } catch (_: Exception) { return }
        main.post { try { callback(copy) } catch (_: Exception) { } }
    }

    fun settings(store: LocalStore): JSONObject = SpeechSettings.settings(store)

    fun save(store: LocalStore, input: JSONObject): JSONObject =
        SpeechSettings.save(store, input) {
            if (callRuntime("speech_clear_caches") == null) RuntimeCloudSpeech.clearCaches()
        }

    fun read(context: Context, text: String, language: String = "", notice: ((JSONObject) -> Unit)? = null, rate: Double = -1.0) {
        if (text.isBlank()) return
        activeNotice = notice
        val req = JSONObject().put("text", text).put("language", language).put("rate", rate)
        if (callRuntime("speech_read", req) == null) {
            RuntimeSpeechEngine.read(context, text, language, rate)
        }
    }

    fun playAudio(context: Context, url: String, notice: ((JSONObject) -> Unit)? = null) {
        activeNotice = notice
        if (callRuntime("speech_play_audio", JSONObject().put("url", url)) == null) {
            RuntimeSpeechEngine.playAudio(context, url)
        }
    }

    fun stop() {
        activeNotice = null
        if (callRuntime("speech_stop") == null) RuntimeSpeechEngine.stop()
    }

    fun status(): JSONObject {
        val obj = callRuntime("speech_status")
        if (obj != null) {
            obj.remove("handled")
            return obj
        }
        return RuntimeSpeechEngine.status()
    }

    fun speaking(): Boolean =
        callRuntime("speech_speaking_state")?.optBoolean("speaking") ?: RuntimeSpeechEngine.speaking()

    fun speakingRecently(graceMs: Long = 2500L): Boolean =
        callRuntime("speech_speaking_state", JSONObject().put("graceMs", graceMs))?.optBoolean("speakingRecently")
            ?: RuntimeSpeechEngine.speakingRecently(graceMs)

    fun failureNotice(mode: String, reason: String, requested: String, language: String, degraded: Boolean, message: String): JSONObject =
        RuntimeSpeechEngine.failureNotice(mode, reason, requested, language, degraded, message)

    fun normalizeLanguageTag(raw: String): String = RuntimeSpeechEngine.normalizeLanguageTag(raw)
    fun defaultLanguage(): String = RuntimeSpeechEngine.defaultLanguage()

    fun resolveLanguage(requested: String, fallback: String = defaultLanguage(), available: (String) -> Int?): RuntimeSpeechEngine.LanguagePlan =
        RuntimeSpeechEngine.resolveLanguage(requested, fallback, available)

    fun recognitionLanguage(requested: String): String = RuntimeSpeechEngine.recognitionLanguage(requested)

    internal fun currentGeneration(): Int = RuntimeSpeechEngine.currentGeneration()
    internal fun bumpGeneration(): Int = RuntimeSpeechEngine.bumpGeneration()

    internal fun notify(
        ok: Boolean, mode: String, reason: String, requested: String, language: String,
        degraded: Boolean, message: String, request: Int? = null
    ) = RuntimeSpeechEngine.notify(ok, mode, reason, requested, language, degraded, message, request)

    internal fun evaluateStartTimeout(
        requestGen: Int, currentGen: Int, started: Boolean, alreadyRetried: Boolean, engineSpeaking: Boolean
    ): RuntimeSpeechEngine.StartTimeoutAction = RuntimeSpeechEngine.evaluateStartTimeout(requestGen, currentGen, started, alreadyRetried, engineSpeaking)

    internal fun shouldRebuildOnStartTimeout(
        requestGen: Int, currentGen: Int, started: Boolean, alreadyRetried: Boolean, engineSpeaking: Boolean = false
    ): Boolean = RuntimeSpeechEngine.shouldRebuildOnStartTimeout(requestGen, currentGen, started, alreadyRetried, engineSpeaking)

    internal fun safeTruncate(text: String, maxChars: Int): String = RuntimeSpeechEngine.safeTruncate(text, maxChars)
    fun cloudChunks(text: String, mode: String = "azure"): List<String> = RuntimeSpeechEngine.cloudChunks(text, mode)

    internal fun resolveDeepseekKey(config: JSONObject, gradingJsonProvider: () -> String): String =
        SpeechSettings.resolveDeepseekKey(config, gradingJsonProvider)
    fun deepseekKey(config: JSONObject = currentSettings(), store: LocalStore? = null): String =
        SpeechSettings.deepseekKey(config, store)
    internal fun resolveRecognizeKey(localOnly: Boolean, speechJson: String, gradingJsonProvider: () -> String): String =
        SpeechSettings.resolveRecognizeKey(localOnly, speechJson, gradingJsonProvider)
    fun recognizeKey(store: LocalStore): String = SpeechSettings.recognizeKey(store)
    internal fun applySpeechKeyMutations(next: JSONObject, input: JSONObject) = SpeechSettings.applySpeechKeyMutations(next, input)

    internal fun requireCloudHttpAllowed(what: String, localOnly: Boolean = LocalOnlyGuard.enabled) =
        CloudSpeechProviders.requireCloudHttpAllowed(what, localOnly)
    internal fun openCloudConnection(url: String, what: String, localOnly: Boolean = LocalOnlyGuard.enabled): HttpURLConnection =
        CloudSpeechProviders.openCloudConnection(url, what, localOnly)
    internal fun formatDeepSeekError(what: String, code: Int, rawDetail: String?): String =
        CloudSpeechProviders.formatDeepSeekError(what, code, rawDetail)

    fun transcribe(key: String, wav: ByteArray): String {
        val b64 = try { android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP) } catch (_: Throwable) { "" }
        val res = if (b64.isNotEmpty()) callRuntime("speech_transcribe", JSONObject().put("key", key).put("wavBase64", b64)) else null
        if (res != null) {
            if (res.optBoolean("ok")) return res.optString("text")
            throw IllegalStateException(res.optString("error").ifBlank { "语音识别失败" })
        }
        return RuntimeCloudSpeech.transcribe(key, wav, LocalOnlyGuard.enabled)
    }

    internal fun isValidCachedAudio(mode: String, bytes: ByteArray): Boolean = CloudSpeechProviders.isValidCachedAudio(mode, bytes)
    internal fun readDiskCacheFromDir(dir: File, mode: String, cacheKey: String): ByteArray? =
        CloudSpeechProviders.readDiskCacheFromDir(dir, mode, cacheKey)
    internal fun writeDiskCacheToDir(dir: File, cacheKey: String, bytes: ByteArray) =
        CloudSpeechProviders.writeDiskCacheToDir(dir, cacheKey, bytes)
    internal fun synthWithCacheCore(cacheDir: File, mode: String, cacheKey: String, synthesize: () -> ByteArray): ByteArray =
        CloudSpeechProviders.synthWithCacheCore(cacheDir, mode, cacheKey, synthesize)

    internal fun validatePcmBufferSize(minBytes: Int): Int = RuntimeSpeechAudioPlayer.validatePcmBufferSize(minBytes)
    internal fun validateAudioTrackState(state: Int) = RuntimeSpeechAudioPlayer.validateAudioTrackState(state)
    internal fun validatePcmWrite(written: Int, isCurrent: Boolean): Int = RuntimeSpeechAudioPlayer.validatePcmWrite(written, isCurrent)

    private fun currentSettings(): JSONObject = try { JSONObject(DeviceRuntime.store.get("speech_settings", "{}")) } catch (_: Exception) { JSONObject() }
}
