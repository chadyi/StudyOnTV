package com.studyontv.tv

import android.content.Context
import com.studyontv.runtime.RuntimeTtsProbe
import org.json.JSONArray
import org.json.JSONObject

/** 本地 TTS 引擎探测薄壳，完整探测与诊断逻辑由 `:runtime` 的 [RuntimeTtsProbe] 承载。 */
object TtsProbe {
    const val TIMEOUT_MS = RuntimeTtsProbe.TIMEOUT_MS
    const val STATUS_INIT_FAILED = RuntimeTtsProbe.STATUS_INIT_FAILED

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

    fun defaultEngine(context: Context): String =
        callRuntime("speech_engines")?.optString("defaultEngine") ?: RuntimeTtsProbe.defaultEngine(context)

    fun installedEngines(context: Context): JSONArray =
        callRuntime("speech_engines")?.optJSONArray("engines") ?: RuntimeTtsProbe.installedEngines(context)

    internal fun evaluateInitStatus(
        initStatus: Int,
        engine: String,
        tag: String,
        checkLanguage: () -> Int
    ): RuntimeTtsProbe.ProbeOutcome = RuntimeTtsProbe.evaluateInitStatus(initStatus, engine, tag, checkLanguage)

    fun probe(context: Context, language: String = "zh-CN", timeoutMs: Long = TIMEOUT_MS): JSONObject {
        val res = callRuntime("speech_probe", JSONObject().put("language", language).put("timeoutMs", timeoutMs))
        if (res != null) {
            res.remove("handled")
            return res
        }
        return RuntimeTtsProbe.probe(context, language, timeoutMs)
    }

    fun openInstallVoiceData(context: Context): Boolean =
        callRuntime("speech_install_voice")?.optBoolean("ok") ?: RuntimeTtsProbe.openInstallVoiceData(context)
}
