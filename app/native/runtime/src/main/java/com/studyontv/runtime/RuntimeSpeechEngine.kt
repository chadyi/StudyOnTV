package com.studyontv.runtime

import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.KeyEvent
import android.widget.Toast
import com.studyontv.host.HostBridge
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * 设备端朗读、TTS 引擎生命周期与遥控器快捷键映射总控（迁入 `:runtime` 后支持热更新）：
 * - 修复讯飞 3.0 等系统 TTS 冷启动 `onInit` 永不回调导致后续静默卡死（新增 5 秒初始化看门狗）；
 * - 将 `speak-error` 与 `init-timeout` 纳入屏幕 Toast 提示，失败不再静默；
 * - 统一处理 `/api/speech*` 接口与 `speech_*` / `remote_key_js` 桥接动作。
 */
object RuntimeSpeechEngine {
    const val START_TIMEOUT_MS = 4500L
    const val INIT_TIMEOUT_MS = 5000L
    private val RECOGNITION_LANGUAGES = listOf("zh-CN", "zh-HK", "zh-TW", "en-US", "en-GB")
    val whitelist: List<String> get() = RECOGNITION_LANGUAGES
    private val TOAST_REASONS = setOf(
        "engine-unavailable", "language-unavailable", "language-check-failed",
        "utterance-error", "cloud-unavailable", "speak-error", "init-timeout"
    )
    private val SENTENCE_ENDS = "。！？!?；;\n"

    enum class StartTimeoutAction { IGNORE, REBUILD, FAIL }
    data class LanguagePlan(val requested: String, val language: String, val accepted: Boolean, val degraded: Boolean, val reason: String)

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var generation = 0
    @Volatile private var engineInstanceSeq = 0
    @Volatile private var activeEngineInstanceSeq = 0
    private var system: TextToSpeech? = null
    private var ready = false
    private var pending: (() -> Unit)? = null
    @Volatile private var last: JSONObject? = null
    @Volatile private var lastRequestGen = 0
    @Volatile private var speaking = false
    @Volatile private var lastSpokeAt = 0L
    private var cachedContext: Context? = null
    @Volatile private var currentText = ""
    @Volatile private var currentLanguage = ""
    @Volatile private var currentRate = -1.0
    @Volatile private var lastUtteranceId = ""
    @Volatile private var retriedDefault = false
    @Volatile private var retriedSpeakError = false
    @Volatile private var retriedInitTimeout = false
    @Volatile private var utteranceStarted = false
    @Volatile private var startWatchdog: Runnable? = null
    @Volatile private var initWatchdog: Runnable? = null
    @Volatile private var allowEdgeFallback = false
    @Volatile private var activeSpeechConfig: JSONObject? = null
    @Volatile private var activeGradingJson = "{}"
    @Volatile private var activeLocalOnly = false

    private fun log(level: String, msg: String) {
        try { RuntimeOsController.currentKernel()?.log(level, "Speech", msg) } catch (_: Throwable) { }
    }

    fun hasSpeechDelegateCapability(): Boolean {
        val caps = try { RuntimeOsController.currentKernel()?.bootloader?.capabilities() } catch (_: Throwable) { null }
        return caps != null && "speech_media_delegate" in caps
    }

    /** 遥控器非方向/确认/返回键映射：菜单键或播放暂停键在答题页一键重播或停读当前题。 */
    fun mapRemoteKeyJs(keyCode: Int): String = when (keyCode) {
        KeyEvent.KEYCODE_MENU,
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
        KeyEvent.KEYCODE_MEDIA_PLAY -> "replay()"
        KeyEvent.KEYCODE_MEDIA_STOP -> "stopSpeech()"
        else -> ""
    }

    fun markSpeaking(active: Boolean) {
        val wasSpeaking = speaking
        speaking = active
        if (active || wasSpeaking) {
            lastSpokeAt = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { 0L }
        }
    }

    fun speaking(): Boolean = speaking

    fun speakingRecently(graceMs: Long = 2500L): Boolean {
        if (speaking) return true
        val at = lastSpokeAt
        if (at <= 0L) return false
        val now = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { return false }
        return now - at < graceMs
    }

    fun currentGeneration(): Int = generation

    fun bumpGeneration(): Int {
        pending = null
        cancelInitWatchdog()
        cancelStartWatchdog()
        return ++generation
    }

    fun status(): JSONObject = (last?.let { JSONObject(it.toString()) } ?: JSONObject()
        .put("ok", true).put("mode", "").put("requested", "").put("language", "").put("degraded", false)
        .put("reason", "idle").put("message", "").put("at", 0L))
        .put("speaking", speaking)

    fun failureNotice(mode: String, reason: String, requested: String, language: String, degraded: Boolean, message: String): JSONObject =
        JSONObject().put("ok", false).put("mode", mode).put("requested", requested).put("language", language)
            .put("degraded", degraded).put("reason", reason).put("message", message).put("at", System.currentTimeMillis())

    fun normalizeLanguageTag(raw: String): String {
        val tag = raw.trim()
        if (tag.equals("system", ignoreCase = true)) {
            val sys = Locale.getDefault().toLanguageTag().trim()
            return if (sys.isEmpty() || sys.equals("system", ignoreCase = true)) "zh-CN" else normalizeLanguageTag(sys)
        }
        return when {
            tag.isEmpty() -> "zh-CN"
            tag.startsWith("zh-Hans") || tag == "zh" || tag == "zh-CN" -> "zh-CN"
            tag.startsWith("zh-Hant-TW") || tag == "zh-TW" -> "zh-TW"
            tag.startsWith("zh-Hant-HK") || tag == "zh-HK" || tag.startsWith("zh-Hant-MO") -> "zh-HK"
            tag.startsWith("en-US") || tag == "en" -> "en-US"
            tag.startsWith("en-GB") || tag.startsWith("en-") -> "en-GB"
            else -> tag
        }
    }

    fun defaultLanguage(): String = normalizeLanguageTag(Locale.getDefault().toLanguageTag())

    fun resolveLanguage(requested: String, fallback: String = defaultLanguage(), available: (String) -> Int?): LanguagePlan {
        val want = requested.trim()
        val primary = want.ifEmpty { fallback }
        val status = try { available(primary) } catch (_: Exception) { null }
        if (status == null || status >= TextToSpeech.LANG_AVAILABLE) return LanguagePlan(want, primary, true, false, "available")
        if (primary == fallback) return LanguagePlan(want, primary, false, true, "unavailable")
        val fallbackStatus = try { available(fallback) } catch (_: Exception) { null }
        if (fallbackStatus == null || fallbackStatus >= TextToSpeech.LANG_AVAILABLE) return LanguagePlan(want, fallback, true, true, "fallback")
        return LanguagePlan(want, primary, false, true, "unavailable")
    }

    fun recognitionLanguage(requested: String): String {
        val want = requested.trim()
        if (want.isEmpty()) return defaultLanguage().takeIf { it in RECOGNITION_LANGUAGES } ?: "zh-CN"
        if (want in RECOGNITION_LANGUAGES) return want
        val fallback = defaultLanguage().takeIf { it in RECOGNITION_LANGUAGES } ?: "zh-CN"
        log("warn", "recognition language $want not supported, degraded to $fallback")
        return fallback
    }

    fun evaluateStartTimeout(
        requestGen: Int, currentGen: Int, started: Boolean, alreadyRetried: Boolean, engineSpeaking: Boolean
    ): StartTimeoutAction = when {
        requestGen != currentGen || started || engineSpeaking -> StartTimeoutAction.IGNORE
        !alreadyRetried -> StartTimeoutAction.REBUILD
        else -> StartTimeoutAction.FAIL
    }

    fun evaluateInitTimeout(
        requestGen: Int, currentGen: Int, ready: Boolean, alreadyRetried: Boolean
    ): StartTimeoutAction = when {
        requestGen != currentGen || ready -> StartTimeoutAction.IGNORE
        !alreadyRetried -> StartTimeoutAction.REBUILD
        else -> StartTimeoutAction.FAIL
    }

    fun isCurrentEngineInit(callbackEngineSeq: Int, activeEngineSeq: Int, sameInstance: Boolean): Boolean =
        callbackEngineSeq > 0 && callbackEngineSeq == activeEngineSeq && sameInstance

    fun formatUtteranceId(requestGen: Int, engineSeq: Int, partIndex: Int): String =
        "sotv-$requestGen-$engineSeq-$partIndex"

    fun matchesCurrentUtterance(utteranceId: String?, currentGen: Int, activeEngineSeq: Int): Boolean {
        if (utteranceId.isNullOrEmpty()) return false
        val parts = utteranceId.split("-")
        val req = parts.getOrNull(1)?.toIntOrNull() ?: return false
        if (req != currentGen) return false
        return if (parts.size >= 4) {
            val eng = parts[2].toIntOrNull() ?: return false
            eng == activeEngineSeq
        } else {
            true
        }
    }

    fun shouldRebuildOnStartTimeout(
        requestGen: Int, currentGen: Int, started: Boolean, alreadyRetried: Boolean, engineSpeaking: Boolean = false
    ): Boolean = evaluateStartTimeout(requestGen, currentGen, started, alreadyRetried, engineSpeaking) == StartTimeoutAction.REBUILD

    fun safeTruncate(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        var end = maxChars
        if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
        return text.substring(0, end)
    }

    fun chunkCodePointSafe(text: String, limit: Int): List<String> {
        if (text.isEmpty() || limit <= 0) return if (text.isEmpty()) emptyList() else listOf(text)
        val out = ArrayList<String>()
        var pos = 0
        while (pos < text.length) {
            var end = minOf(pos + limit, text.length)
            if (end < text.length && end > pos &&
                Character.isHighSurrogate(text[end - 1]) && Character.isLowSurrogate(text[end])
            ) {
                if (end - 1 > pos) end-- else end++
            }
            out.add(text.substring(pos, end))
            pos = end
        }
        return out
    }

    fun cloudChunks(text: String, mode: String = "azure"): List<String> {
        val limit = if (mode == "deepseek") 400 else 150
        val raw = packedSentences(text, limit)
        if (raw.size <= 1) return raw
        // 将仅含标点的孤立分片并入相邻可发声分片，避免 Edge TTS 因末尾“。”报“朗读内容不含可发声文字”
        val merged = ArrayList<String>(raw.size)
        val leadingPunct = StringBuilder()
        for (chunk in raw) {
            if (!RuntimeEdgeTts.hasSpeakableContent(chunk)) {
                if (merged.isNotEmpty()) {
                    merged[merged.lastIndex] = merged[merged.lastIndex] + chunk
                } else {
                    leadingPunct.append(chunk)
                }
            } else {
                if (leadingPunct.isNotEmpty()) {
                    merged.add(leadingPunct.toString() + chunk)
                    leadingPunct.setLength(0)
                } else {
                    merged.add(chunk)
                }
            }
        }
        if (merged.isEmpty()) return listOf(text)
        if (leadingPunct.isNotEmpty()) merged[merged.lastIndex] = merged[merged.lastIndex] + leadingPunct.toString()
        return merged
    }

    private fun packedSentences(text: String, limit: Int): List<String> {
        val pieces = ArrayList<String>(); val current = StringBuilder()
        fun flush() { val piece = current.toString().trim(); if (piece.isNotEmpty()) pieces.add(piece); current.setLength(0) }
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (Character.isHighSurrogate(ch) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) {
                if (current.isNotEmpty() && current.length + 2 > limit) flush()
                current.append(ch).append(text[i + 1]); i += 2
                if (current.length >= limit) flush()
            } else {
                current.append(ch); i++
                if (ch in SENTENCE_ENDS || current.length >= limit) flush()
            }
        }
        flush()
        val packed = ArrayList<String>(); val buffer = StringBuilder()
        for (piece in pieces) {
            if (buffer.isNotEmpty() && buffer.length + piece.length > limit) { packed.add(buffer.toString()); buffer.setLength(0) }
            buffer.append(piece)
        }
        if (buffer.isNotEmpty()) packed.add(buffer.toString())
        return packed.ifEmpty { listOf(text) }
    }

    private data class HostSecrets(
        val speech: JSONObject,
        val gradingJson: String,
        val childConfig: JSONObject,
        val localOnly: Boolean
    )

    private fun readHostSecrets(bridge: HostBridge? = RuntimeOsController.currentKernel()?.bridge): HostSecrets {
        val fallbackLocal = RuntimeOsController.currentKernel()?.env?.localOnly == true
        if (bridge == null) return HostSecrets(JSONObject(), "{}", JSONObject(), fallbackLocal)
        return try {
            val raw = JSONObject(bridge.performControlAction("speech_secrets_read", "{}"))
            val speech = try { JSONObject(raw.optString("speechRaw", "{}")) } catch (_: Exception) { JSONObject() }
            val gradingJson = raw.optString("gradingRaw", "{}").ifBlank { "{}" }
            val childCfg = try { JSONObject(raw.optString("childConfigRaw", "{}")) } catch (_: Exception) { JSONObject() }
            val localOnly = raw.optBoolean("localOnly", fallbackLocal)
            HostSecrets(speech, gradingJson, childCfg, localOnly)
        } catch (_: Throwable) {
            HostSecrets(JSONObject(), "{}", JSONObject(), fallbackLocal)
        }
    }

    fun isLocalAudioUrl(rawUrl: String): Boolean {
        val uri = try { URI(rawUrl.trim()) } catch (_: Exception) { return false }
        val host = uri.host?.lowercase(Locale.US)?.removeSurrounding("[", "]") ?: return false
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host.endsWith(".local") || host.endsWith(".lan")) {
            return true
        }
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0..3) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || (p.length > 1 && p.startsWith("0")) || p.any { it !in '0'..'9' }) return false
            val v = p.toIntOrNull() ?: return false
            if (v !in 0..255) return false
            octets[i] = v
        }
        return octets[0] == 10 ||
            octets[0] == 127 ||
            (octets[0] == 192 && octets[1] == 168) ||
            (octets[0] == 172 && octets[1] in 16..31) ||
            (octets[0] == 169 && octets[1] == 254)
    }

    fun nextFallbackMode(configuredMode: String, failedMode: String, localOnly: Boolean): String =
        if (!localOnly && configuredMode == "auto" && failedMode in setOf("deepseek", "azure", "aliyun")) {
            "edge"
        } else {
            "system"
        }

    fun shouldFallbackSystemToEdge(configuredMode: String, chosenMode: String, localOnly: Boolean, alreadyTriedEdge: Boolean): Boolean =
        !localOnly && configuredMode == "auto" && chosenMode == "system" && !alreadyTriedEdge

    private fun tryFallbackToEdge(context: Context, text: String, language: String, request: Int, reason: String): Boolean {
        if (!allowEdgeFallback || activeLocalOnly || request != generation || text.isBlank()) return false
        val cfg = activeSpeechConfig ?: return false
        allowEdgeFallback = false
        log("warn", "system tts failed ($reason) in auto mode, falling back to edge")
        val edgeParts = cloudChunks(text, "edge")
        RuntimeSpeechAudioPlayer.cloudPart(
            context, main, edgeParts, 0, language, cfg, activeGradingJson,
            mode = "edge", request = request, configuredMode = "edge",
            localOnly = false, previousCloudError = "", allowSystemFallback = false
        )
        return true
    }

    fun read(context: Context, text: String, language: String = "", rate: Double = -1.0) {
        if (text.isBlank()) return
        val app = context.applicationContext
        main.post {
            val secrets = readHostSecrets()
            val config = JSONObject(secrets.speech.toString())
            currentRate = if (rate.isFinite() && rate in 0.6..1.5) rate else -1.0
            if (currentRate > 0) config.put("speechRate", currentRate)
            val mode = config.optString("mode", "auto")
            val dsKey = RuntimeCloudSpeech.resolveDeepseekKey(config) { secrets.gradingJson }
            val chosen = when {
                secrets.localOnly -> "system"
                mode == "auto" -> when {
                    dsKey.isNotEmpty() -> "deepseek"
                    config.optString("azureKey").isNotEmpty() -> "azure"
                    config.optString("aliyunSecret").isNotEmpty() -> "aliyun"
                    RuntimeTtsProbe.defaultEngine(app).isNotEmpty() -> "system"
                    else -> "edge"
                }
                mode == "system" && RuntimeTtsProbe.defaultEngine(app).isEmpty() && dsKey.isNotEmpty() -> "deepseek"
                else -> mode
            }
            stopNow(stopSystem = chosen != "system")
            val request = generation
            cachedContext = app
            allowEdgeFallback = shouldFallbackSystemToEdge(mode, chosen, secrets.localOnly, alreadyTriedEdge = false)
            activeSpeechConfig = config
            activeGradingJson = secrets.gradingJson
            activeLocalOnly = secrets.localOnly
            val clean = safeTruncate(text, 10000)
            val spoken = when (val override = config.optString("readLanguage").trim()) {
                "system" -> ""
                "" -> language
                else -> override
            }
            if (chosen == "system") systemRead(app, clean, spoken, request, config = config)
            else RuntimeSpeechAudioPlayer.cloudPart(
                app, main, cloudChunks(clean, chosen), 0, spoken, config, secrets.gradingJson,
                chosen, request, configuredMode = mode, localOnly = secrets.localOnly
            )
        }
    }

    fun playAudio(context: Context, url: String) {
        val app = context.applicationContext
        val localOnly = RuntimeOsController.currentKernel()?.env?.localOnly == true
        if (!(url.startsWith("https://") || url.startsWith("http://"))) {
            notify(false, "audio", "unsupported-url", "", "", false, "音频地址不正确，无法播放")
            return
        }
        if (localOnly && !isLocalAudioUrl(url)) {
            notify(false, "audio", "local-only-blocked", "", "", false, "仅本地隐私版仅允许播放本机或局域网内的音频")
            return
        }
        main.post {
            stopNow()
            val request = generation
            cachedContext = app
            RuntimeSpeechAudioPlayer.playUrl(
                context = app,
                url = url,
                request = request,
                onDone = { notify(true, "audio", "done", "", "", false, "", request) },
                onFailed = { reason, message ->
                    if (request == generation) {
                        markSpeaking(false)
                        notify(false, "audio", reason, "", "", false, message, request)
                        try { Toast.makeText(app, "音频无法播放，请检查网络或改用朗读", Toast.LENGTH_SHORT).show() } catch (_: Exception) { }
                    }
                }
            )
        }
    }

    fun stop() {
        main.post { stopNow() }
    }

    /** 答题解锁或退出锁屏时同步释放朗读 AudioTrack 与 TTS，避免 15 秒空闲缓存阻塞电视切换回 HDMI 信号源音频通路。 */
    fun releaseAudioHardwareNow() {
        bumpGeneration()
        RuntimeSpeechAudioPlayer.stopNow(releaseTrack = true)
        markSpeaking(false)
        currentText = ""
        currentLanguage = ""
        lastUtteranceId = ""
        retriedDefault = false
        retriedSpeakError = false
        retriedInitTimeout = false
        utteranceStarted = false
        allowEdgeFallback = false
        activeSpeechConfig = null
        activeGradingJson = "{}"
        val onMain = try { Looper.myLooper() != null && Looper.myLooper() === Looper.getMainLooper() } catch (_: Throwable) { false }
        if (onMain) {
            try { system?.stop() } catch (_: Exception) { }
        } else {
            try { main.post { try { system?.stop() } catch (_: Exception) { } } } catch (_: Throwable) { }
        }
    }

    fun stopRuntime() {
        try {
            main.post {
                stopNow(stopSystem = true)
                try { system?.shutdown() } catch (_: Exception) { }
                system = null
                activeEngineInstanceSeq = 0
                ready = false
            }
        } catch (_: Throwable) { }
        RuntimeSpeechAudioPlayer.stopRuntime()
    }

    fun notify(
        ok: Boolean, mode: String, reason: String, requested: String, language: String,
        degraded: Boolean, message: String, request: Int? = null
    ) {
        if (request != null && request != generation) return
        val payload = failureNotice(mode, reason, requested, language, degraded, message).put("ok", ok)
        last = payload
        lastRequestGen = request ?: generation
        if (ok) return
        log("warn", "failed mode=$mode reason=$reason requested=${requested.ifEmpty { "-" }} used=${language.ifEmpty { "-" }} message=$message")
        if (reason in TOAST_REASONS) main.post {
            if (request != null && request != generation) return@post
            try { cachedContext?.let { Toast.makeText(it, message, Toast.LENGTH_LONG).show() } } catch (_: Exception) { }
        }
        try {
            RuntimeOsController.currentKernel()?.bridge?.performControlAction("speech_emit_notice", payload.toString())
        } catch (_: Throwable) { }
    }

    private fun cancelStartWatchdog() {
        val pending = startWatchdog
        startWatchdog = null
        if (pending != null) try { main.removeCallbacks(pending) } catch (_: Throwable) { }
    }

    private fun cancelInitWatchdog() {
        val pending = initWatchdog
        initWatchdog = null
        if (pending != null) try { main.removeCallbacks(pending) } catch (_: Throwable) { }
    }

    private fun stopNow(stopSystem: Boolean = true) {
        generation++; pending = null
        cancelStartWatchdog()
        cancelInitWatchdog()
        if (stopSystem) try { system?.stop() } catch (_: Exception) { }
        RuntimeSpeechAudioPlayer.stopNow()
        markSpeaking(false); currentText = ""; currentLanguage = ""; lastUtteranceId = ""
        retriedDefault = false; retriedSpeakError = false; retriedInitTimeout = false; utteranceStarted = false
        allowEdgeFallback = false; activeSpeechConfig = null; activeGradingJson = "{}"
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (!matchesCurrentUtterance(utteranceId, generation, activeEngineInstanceSeq)) return
            utteranceStarted = true
            cancelStartWatchdog()
            markSpeaking(true)
        }

        override fun onDone(utteranceId: String?) {
            if (matchesCurrentUtterance(utteranceId, generation, activeEngineInstanceSeq)) {
                utteranceStarted = true
                cancelStartWatchdog()
            }
            if (utteranceId != lastUtteranceId) return
            cancelStartWatchdog()
            markSpeaking(false); currentText = ""; currentLanguage = ""; lastUtteranceId = ""
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) = onError(utteranceId, TextToSpeech.ERROR)

        override fun onError(utteranceId: String?, errorCode: Int) {
            log("warn", "utterance error id=$utteranceId code=$errorCode language=${currentLanguage.ifEmpty { "-" }}")
            if (!matchesCurrentUtterance(utteranceId, generation, activeEngineInstanceSeq)) return
            val request = utteranceId?.split("-")?.getOrNull(1)?.toIntOrNull() ?: return
            cancelStartWatchdog()
            // 先停掉队列里尚未播放的其余分片，避免重试或降级 Edge 时双路叠音并继续回调 onError
            try { system?.stop() } catch (_: Exception) { }
            markSpeaking(false)
            val text = currentText; val context = cachedContext
            val fallback = defaultLanguage()
            if (!retriedDefault && context != null && text.isNotEmpty() && currentLanguage != fallback) {
                retriedDefault = true
                log("warn", "retry reading with default language $fallback (was ${currentLanguage.ifEmpty { "-" }})")
                main.post {
                    if (request != generation) return@post
                    speakSystem(context, text, fallback, request, "system")
                }
                return
            }
            if (context != null && tryFallbackToEdge(context, text, currentLanguage, request, "utterance-error-$errorCode")) {
                return
            }
            notify(false, "system", "utterance-error", currentLanguage, currentLanguage, true,
                "系统语音播放失败（code=$errorCode），可以换一种语言或改用云端语音", request)
        }
    }

    fun fallbackToSystem(context: Context, text: String, language: String, request: Int, mode: String, cloudError: String = "") =
        systemRead(context, text, language, request, mode, cloudError)

    private fun systemRead(
        context: Context,
        text: String,
        language: String,
        request: Int,
        mode: String = "system",
        cloudError: String = "",
        config: JSONObject? = null
    ) {
        if (request != generation) return
        cachedContext = context.applicationContext
        val speak = { if (request == generation) speakSystem(context, text, language, request, mode, cloudError, config) }
        if (ready) {
            speak()
            return
        }
        pending = speak
        scheduleInitWatchdog(context, text, language, request, mode, cloudError, config)
        if (system == null) {
            val instanceToken = ++engineInstanceSeq
            activeEngineInstanceSeq = instanceToken
            var createdRef: TextToSpeech? = null
            try {
                val created = TextToSpeech(context) { status ->
                    main.post {
                        val target = createdRef
                        // 旧 TTS 实例迟到回调绝不得关闭新重建的实例或误杀当前看门狗
                        if (!isCurrentEngineInit(instanceToken, activeEngineInstanceSeq, target != null && target === system)) {
                            if (target != null && target !== system) {
                                try { target.shutdown() } catch (_: Exception) { }
                            }
                            return@post
                        }
                        cancelInitWatchdog()
                        ready = status == TextToSpeech.SUCCESS
                        val action = pending; pending = null
                        if (ready) system?.setOnUtteranceProgressListener(progress)
                        else {
                            try { system?.shutdown() } catch (_: Exception) { }
                            system = null
                            activeEngineInstanceSeq = 0
                            log("warn", "tts init failed status=$status")
                        }
                        action?.invoke()
                    }
                }
                createdRef = created
                system = created
            } catch (e: Exception) {
                cancelInitWatchdog()
                system = null; activeEngineInstanceSeq = 0; ready = false; pending = null
                log("warn", "tts create threw ${e.javaClass.simpleName}: ${e.message.orEmpty().take(80)}")
                speakSystem(context, text, language, request, mode, cloudError, config)
            }
        }
    }

    private fun scheduleInitWatchdog(
        context: Context,
        text: String,
        language: String,
        request: Int,
        mode: String,
        cloudError: String,
        config: JSONObject?
    ) {
        cancelInitWatchdog()
        val task = Runnable {
            when (evaluateInitTimeout(request, generation, ready, retriedInitTimeout)) {
                StartTimeoutAction.IGNORE -> Unit
                StartTimeoutAction.REBUILD -> {
                    log("warn", "tts onInit timed out after ${INIT_TIMEOUT_MS}ms, reinitializing TTS")
                    retriedInitTimeout = true
                    try { system?.shutdown() } catch (_: Exception) { }
                    system = null; activeEngineInstanceSeq = 0; ready = false; pending = null
                    systemRead(context, text, language, request, mode, cloudError, config)
                }
                StartTimeoutAction.FAIL -> {
                    try { system?.shutdown() } catch (_: Exception) { }
                    system = null; activeEngineInstanceSeq = 0; ready = false; pending = null
                    markSpeaking(false)
                    if (cloudError.isEmpty() && tryFallbackToEdge(context, text, language, request, "init-timeout")) {
                        return@Runnable
                    }
                    val msg = if (cloudError.isNotEmpty()) {
                        "$cloudError（且系统语音引擎启动超时）"
                    } else {
                        "系统语音引擎启动超时，请检查电视文字转语音设置或改用云端语音"
                    }
                    notify(false, mode, "init-timeout", language, "", cloudError.isNotEmpty(), msg, request)
                }
            }
        }
        initWatchdog = task
        main.postDelayed(task, INIT_TIMEOUT_MS)
    }

    private fun rateOf(config: JSONObject): Double {
        val raw = if (currentRate in 0.6..1.5) currentRate else config.optDouble("speechRate", 1.0)
        return raw.takeIf { it.isFinite() }?.coerceIn(0.6, 1.5) ?: 1.0
    }

    private fun speakSystem(
        context: Context,
        text: String,
        language: String,
        request: Int,
        mode: String,
        cloudError: String = "",
        providedConfig: JSONObject? = null
    ) {
        val engine = system
        if (engine == null) {
            if (cloudError.isEmpty() && tryFallbackToEdge(context, text, language, request, "engine-unavailable")) return
            val msg = if (cloudError.isNotEmpty()) {
                "$cloudError（且本机无内置系统语音）"
            } else {
                "这台电视没有内置的系统语音，读不出来；家长可以在面板「模型 API」填写 DeepSeek Key 后自动使用云端语音"
            }
            notify(false, mode, if (cloudError.isNotEmpty()) "cloud-unavailable" else "engine-unavailable", language, "", cloudError.isNotEmpty(), msg, request)
            return
        }
        val plan = try {
            resolveLanguage(language) { tag -> try { engine.setLanguage(Locale.forLanguageTag(tag)) } catch (_: Exception) { null } }
        } catch (e: Exception) {
            log("warn", "setLanguage failed ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
            if (cloudError.isEmpty() && tryFallbackToEdge(context, text, language, request, "language-check-failed")) return
            notify(false, mode, "language-check-failed", language, "", false, cloudError.ifEmpty { "系统语音不可用（${e.javaClass.simpleName}）" }, request)
            return
        }
        if (plan.reason == "fallback") log("info", "language ${plan.requested} unavailable, fell back to ${plan.language}")
        if (!plan.accepted) {
            if (cloudError.isEmpty() && tryFallbackToEdge(context, text, language, request, "language-unavailable")) return
            val msg = if (cloudError.isNotEmpty()) {
                "$cloudError（且系统语音不支持 ${plan.requested}）"
            } else {
                "这台设备的系统语音不支持 ${plan.requested}，装个语音包或配置 DeepSeek 语音再试"
            }
            notify(false, mode, if (cloudError.isNotEmpty()) "cloud-unavailable" else "language-unavailable", plan.requested, plan.language, true, msg, request)
            return
        }
        val route = RuntimeSpeechAudioPlayer.routeFor(context)
        try { engine.setAudioAttributes(route.attributes) } catch (_: Exception) { }
        val speakParams = if (route.gain < 0.999f) {
            Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, route.gain) }
        } else null
        val cfg = providedConfig ?: readHostSecrets().speech
        try { engine.setSpeechRate(rateOf(cfg).toFloat()) } catch (_: Exception) { }
        currentText = text; currentLanguage = plan.language
        if (plan.degraded) retriedDefault = true
        val max = minOf(180, TextToSpeech.getMaxSpeechInputLength())
        val parts = packedSentences(text, max).ifEmpty { listOf(text) }
        val engSeq = activeEngineInstanceSeq
        lastUtteranceId = formatUtteranceId(request, engSeq, parts.size - 1)
        utteranceStarted = false
        cancelStartWatchdog()
        val watchdog = Runnable {
            val engineSpeaking = try { system?.isSpeaking == true } catch (_: Exception) { false }
            when (evaluateStartTimeout(request, generation, utteranceStarted, retriedSpeakError, engineSpeaking)) {
                StartTimeoutAction.IGNORE -> Unit
                StartTimeoutAction.REBUILD -> rebuildAndRetrySystem(
                    context, text, language, request, mode, cloudError,
                    plan.requested, plan.language, plan.degraded, "tts onStart timed out after ${START_TIMEOUT_MS}ms"
                )
                StartTimeoutAction.FAIL -> {
                    markSpeaking(false)
                    if (cloudError.isEmpty() && tryFallbackToEdge(context, text, language, request, "start-timeout")) return@Runnable
                    val msg = if (cloudError.isNotEmpty()) "$cloudError（且系统语音引擎无响应）" else "系统语音引擎无响应，请重试或改用云端语音"
                    notify(false, mode, "speak-error", plan.requested, plan.language, plan.degraded, msg, request)
                }
            }
        }
        startWatchdog = watchdog
        main.postDelayed(watchdog, START_TIMEOUT_MS)
        markSpeaking(true)
        notify(true, mode, if (plan.degraded) "language-fallback" else "ok", plan.requested.ifEmpty { plan.language }, plan.language, plan.degraded, "", request)
        parts.forEachIndexed { index, part ->
            val rc = try {
                engine.speak(part, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, speakParams, formatUtteranceId(request, engSeq, index))
            } catch (e: Exception) {
                log("warn", "engine.speak threw ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}")
                TextToSpeech.ERROR
            }
            if (rc == TextToSpeech.ERROR) {
                cancelStartWatchdog()
                rebuildAndRetrySystem(
                    context, text, language, request, mode, cloudError,
                    plan.requested, plan.language, plan.degraded, "engine.speak returned ERROR on part $index"
                )
                return
            }
        }
    }

    private fun rebuildAndRetrySystem(
        context: Context, text: String, language: String, request: Int, mode: String, cloudError: String,
        planRequested: String, planLanguage: String, planDegraded: Boolean, reason: String
    ) {
        log("warn", "$reason, reinitializing TTS")
        cancelStartWatchdog()
        markSpeaking(false)
        try { system?.shutdown() } catch (_: Exception) { }
        system = null; activeEngineInstanceSeq = 0; ready = false; utteranceStarted = false
        if (!retriedSpeakError) {
            retriedSpeakError = true
            systemRead(context, text, language, request, mode, cloudError)
        } else {
            if (cloudError.isEmpty() && tryFallbackToEdge(context, text, language, request, "speak-error")) return
            val msg = if (cloudError.isNotEmpty()) "$cloudError（且系统语音引擎无响应）" else "系统语音引擎无响应，请重试或改用云端语音"
            notify(false, mode, "speak-error", planRequested, planLanguage, planDegraded, msg, request)
        }
    }

    fun handleBridge(action: String, payloadJson: String): String? {
        if (action == "remote_key_js") {
            val code = payloadJson.trim().toIntOrNull() ?: return ""
            return mapRemoteKeyJs(code)
        }
        if (!action.startsWith("speech_")) return null
        val ctx = RuntimeOsController.currentKernel()?.appContext
            ?: return JSONObject().put("handled", false).toString()
        val payload = try { JSONObject(payloadJson.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        return when (action) {
            "speech_read" -> {
                val text = payload.optString("text")
                val language = payload.optString("language")
                val rate = payload.optDouble("rate", -1.0)
                read(ctx, text, language, rate)
                JSONObject().put("handled", true).toString()
            }
            "speech_play_audio" -> {
                playAudio(ctx, payload.optString("url"))
                JSONObject().put("handled", true).toString()
            }
            "speech_stop" -> {
                stop()
                JSONObject().put("handled", true).toString()
            }
            "speech_status" -> status().put("handled", true).toString()
            "speech_speaking_state" -> JSONObject()
                .put("handled", true)
                .put("speaking", speaking())
                .put("speakingRecently", speakingRecently(payload.optLong("graceMs", 2500L)))
                .put("fallbackStreamRecentlyActive", RuntimeSpeechAudioPlayer.fallbackStreamRecentlyActive(payload.optLong("fallbackGraceMs", 5000L)))
                .toString()
            "speech_clear_caches" -> {
                RuntimeCloudSpeech.clearCaches()
                JSONObject().put("handled", true).toString()
            }
            "speech_transcribe" -> {
                val key = payload.optString("key")
                val wavB64 = payload.optString("wavBase64")
                val wav = try { android.util.Base64.decode(wavB64, android.util.Base64.DEFAULT) } catch (_: Exception) { ByteArray(0) }
                try {
                    val text = RuntimeCloudSpeech.transcribe(key, wav)
                    JSONObject().put("handled", true).put("ok", true).put("text", text).toString()
                } catch (e: Exception) {
                    JSONObject().put("handled", true).put("ok", false).put("error", e.message ?: e.javaClass.simpleName).toString()
                }
            }
            "speech_probe" -> {
                val lang = payload.optString("language").ifBlank { "zh-CN" }
                val timeoutMs = payload.optLong("timeoutMs", RuntimeTtsProbe.TIMEOUT_MS)
                RuntimeTtsProbe.probe(ctx, lang, timeoutMs).put("handled", true).toString()
            }
            "speech_engines" -> JSONObject()
                .put("handled", true)
                .put("engines", RuntimeTtsProbe.installedEngines(ctx))
                .put("defaultEngine", RuntimeTtsProbe.defaultEngine(ctx))
                .toString()
            "speech_install_voice" -> JSONObject()
                .put("handled", true)
                .put("ok", RuntimeTtsProbe.openInstallVoiceData(ctx))
                .toString()
            else -> null
        }
    }

    fun interceptApi(request: RuntimeApiRequest, bridge: HostBridge?): RuntimeApiResponse? {
        if (!request.isParent) return null
        val path = request.path
        if (!path.startsWith("/api/speech")) return null
        val ctx = RuntimeOsController.currentKernel()?.appContext ?: return null
        // 即使在旧版 v0.7.9 底座上，GET /api/speech/engines 也可安全补充引擎版本号
        if (request.method == "GET" && path == "/api/speech/engines") {
            return RuntimeApiResponse(
                200,
                JSONObject()
                    .put("engines", RuntimeTtsProbe.installedEngines(ctx))
                    .put("defaultEngine", RuntimeTtsProbe.defaultEngine(ctx))
                    .toString()
            )
        }
        // 其余 /api/speech* 接口仅在底座具备 speech_media_delegate 时由热更全权接管，兼容老底座
        if (!hasSpeechDelegateCapability()) return null
        return when {
            request.method == "GET" && path == "/api/speech" -> {
                val secrets = readHostSecrets(bridge)
                RuntimeApiResponse(200, RuntimeCloudSpeech.formatPublicSettings(secrets.speech, secrets.childConfig, secrets.gradingJson).toString())
            }
            request.method == "PUT" && path == "/api/speech" -> {
                try {
                    val input = JSONObject(request.body.ifBlank { "{}" })
                    val secrets = readHostSecrets(bridge)
                    val currentGrading = try { JSONObject(secrets.gradingJson) } catch (_: Exception) { JSONObject() }
                    val prepared = RuntimeCloudSpeech.prepareSave(secrets.speech, currentGrading, input)
                    val savePayload = JSONObject()
                        .put("speechRaw", prepared.nextSpeech.toString())
                        .put("childPatch", prepared.childPatch)
                    if (prepared.syncedGrading != null) savePayload.put("gradingRaw", prepared.syncedGrading.toString())
                    bridge?.performControlAction("speech_store_save", savePayload.toString())
                    RuntimeCloudSpeech.clearCaches()
                    val after = readHostSecrets(bridge)
                    RuntimeApiResponse(200, RuntimeCloudSpeech.formatPublicSettings(after.speech, after.childConfig, after.gradingJson).toString())
                } catch (e: IllegalArgumentException) {
                    RuntimeApiResponse(400, JSONObject().put("error", "bad_request").put("message", e.message ?: "请求格式错误").toString())
                } catch (_: org.json.JSONException) {
                    RuntimeApiResponse(400, JSONObject().put("error", "bad_request").put("message", "请求内容格式错误").toString())
                }
            }
            request.method == "GET" && path == "/api/speech/probe" -> {
                val lang = request.query["language"].orEmpty().ifBlank { "zh-CN" }
                RuntimeApiResponse(200, RuntimeTtsProbe.probe(ctx, lang).toString())
            }
            request.method == "POST" && path == "/api/speech/install-voice" -> {
                RuntimeApiResponse(200, JSONObject().put("ok", RuntimeTtsProbe.openInstallVoiceData(ctx)).toString())
            }
            request.method == "POST" && path == "/api/speech/test" -> {
                val text = try { JSONObject(request.body.ifBlank { "{}" }).optString("text").trim() } catch (_: Exception) { "" }
                val prevGen = generation
                val prevAt = last?.optLong("at") ?: 0L
                read(ctx, text.ifBlank { "今天天气不错" }.take(200))
                val started = System.currentTimeMillis()
                while (System.currentTimeMillis() - started < 2500L && lastRequestGen <= prevGen && (last?.optLong("at") ?: 0L) == prevAt) {
                    Thread.sleep(50)
                }
                RuntimeApiResponse(200, status().toString())
            }
            else -> null
        }
    }
}
