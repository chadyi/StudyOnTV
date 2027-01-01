package com.studyontv.runtime

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 本地 TTS 引擎探测与诊断（迁入 `:runtime` 后支持热更新）：
 * 补齐引擎版本号与最近一次朗读失败状态，方便家长在电视端排查讯飞 3.0 / 系统 TTS 引擎异常。
 */
object RuntimeTtsProbe {
    const val TIMEOUT_MS = 3000L
    const val STATUS_INIT_FAILED = -99

    private fun log(level: String, msg: String) {
        try { RuntimeOsController.currentKernel()?.log(level, "Speech", msg) } catch (_: Throwable) { }
    }

    fun defaultEngine(context: Context): String = try {
        Settings.Secure.getString(context.contentResolver, "tts_default_synth") ?: ""
    } catch (_: Throwable) { "" }

    fun engineVersion(context: Context, packageName: String): String {
        if (packageName.isEmpty()) return ""
        return try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)?.versionName.orEmpty().trim()
        } catch (_: Throwable) { "" }
    }

    fun installedEngines(context: Context): JSONArray {
        val pm = context.packageManager
        val default = defaultEngine(context)
        val out = JSONArray()
        val seen = HashSet<String>()
        try {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            for (info in pm.queryIntentServices(intent, 0)) {
                val name = info.serviceInfo?.packageName ?: continue
                if (!seen.add(name)) continue
                val label = try { info.loadLabel(pm).toString().trim() } catch (_: Exception) { "" }
                val version = engineVersion(context, name)
                out.put(
                    JSONObject()
                        .put("name", name)
                        .put("label", label.ifEmpty { name })
                        .put("version", version)
                        .put("default", name == default)
                )
            }
        } catch (e: Exception) {
            log("warn", "query tts engines failed ${e.javaClass.simpleName}: ${e.message.orEmpty().take(80)}")
        }
        return out
    }

    data class ProbeOutcome(val langStatus: Int, val ok: Boolean, val hint: String)

    fun evaluateInitStatus(
        initStatus: Int,
        engine: String,
        tag: String,
        checkLanguage: () -> Int
    ): ProbeOutcome {
        if (initStatus != TextToSpeech.SUCCESS) {
            return ProbeOutcome(
                STATUS_INIT_FAILED,
                false,
                "系统语音引擎没启动起来（status=$initStatus）。到电视的 设置 → 无障碍 → 文字转语音 里检查一下引擎，或改用 DeepSeek 语音"
            )
        }
        val langStatus = try { checkLanguage() } catch (_: Exception) { STATUS_INIT_FAILED }
        return when {
            langStatus >= TextToSpeech.LANG_AVAILABLE -> ProbeOutcome(
                langStatus,
                true,
                if (engine.isEmpty()) "本地语音可用" else "本地语音可用（$engine）"
            )
            langStatus == TextToSpeech.LANG_MISSING_DATA -> ProbeOutcome(
                langStatus,
                false,
                "引擎已安装（$engine），但缺少 $tag 语言包。可以点「去安装语言包」，或改用 DeepSeek 语音"
            )
            langStatus == TextToSpeech.LANG_NOT_SUPPORTED -> ProbeOutcome(
                langStatus,
                false,
                "引擎（$engine）不支持 $tag。可以换一个语音引擎，或改用 DeepSeek 语音"
            )
            else -> ProbeOutcome(
                langStatus,
                false,
                "本地语音不可用（langStatus=$langStatus），可以改用 DeepSeek 语音"
            )
        }
    }

    class ProbeCoordinator<E : Any>(
        private val engineName: String,
        private val languageTag: String,
        private val checkLanguage: (E) -> Int,
        private val shutdown: (E) -> Unit
    ) {
        private val lock = Any()
        private val latch = CountDownLatch(1)
        private var engine: E? = null
        private var earlyInitStatus: Int? = null
        private var settled: JSONObject? = null
        private var shutdownDone = false

        fun isSettled(): Boolean = synchronized(lock) { settled != null }

        private fun buildResult(status: Int, ok: Boolean, hint: String): JSONObject =
            JSONObject()
                .put("engine", engineName)
                .put("language", languageTag)
                .put("ok", ok)
                .put("langStatus", status)
                .put("hint", hint)

        private fun complete(status: Int, ok: Boolean, hint: String): Boolean {
            val won = synchronized(lock) {
                if (settled != null) false
                else {
                    settled = buildResult(status, ok, hint)
                    true
                }
            }
            if (won) latch.countDown()
            return won
        }

        private fun takeEngineForShutdown(): E? = synchronized(lock) {
            if (shutdownDone) return null
            val target = engine ?: return null
            engine = null
            shutdownDone = true
            target
        }

        private fun shutdownIfPresent() {
            val target = takeEngineForShutdown() ?: return
            try { shutdown(target) } catch (_: Exception) { }
        }

        private fun evaluateAndFinish(target: E, status: Int) {
            try {
                val outcome = evaluateInitStatus(status, engineName, languageTag) { checkLanguage(target) }
                complete(outcome.langStatus, outcome.ok, outcome.hint)
            } finally {
                shutdownIfPresent()
            }
        }

        fun attachEngine(created: E) {
            var pendingStatus: Int? = null
            var shouldShutdown = false
            synchronized(lock) {
                engine = created
                if (settled != null) {
                    shouldShutdown = true
                } else if (earlyInitStatus != null) {
                    pendingStatus = earlyInitStatus
                    earlyInitStatus = null
                }
            }
            when {
                shouldShutdown -> shutdownIfPresent()
                pendingStatus != null -> evaluateAndFinish(created, pendingStatus!!)
            }
        }

        fun onInit(status: Int) {
            var attached: E? = null
            var alreadySettled = false
            synchronized(lock) {
                if (settled != null) {
                    alreadySettled = true
                } else if (engine == null) {
                    earlyInitStatus = status
                    return
                } else {
                    attached = engine
                }
            }
            if (alreadySettled) {
                shutdownIfPresent()
                return
            }
            evaluateAndFinish(attached!!, status)
        }

        fun onCreateFailed() {
            complete(STATUS_INIT_FAILED, false, "这台设备没有可用的系统语音引擎，可以改用 DeepSeek 语音")
            shutdownIfPresent()
        }

        fun awaitResult(timeoutMs: Long, postCleanup: (() -> Unit) -> Unit): Pair<JSONObject, Boolean> {
            val finished = try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            }
            val timedOut = if (!finished) {
                val wonTimeout = complete(STATUS_INIT_FAILED, false, "检测超时：语音引擎没有响应，可以改用 DeepSeek 语音")
                if (wonTimeout) postCleanup { shutdownIfPresent() }
                wonTimeout
            } else false
            val snapshot = synchronized(lock) { settled!! }
            return JSONObject(snapshot.toString()) to timedOut
        }
    }

    fun probe(context: Context, language: String = "zh-CN", timeoutMs: Long = TIMEOUT_MS): JSONObject {
        val app = context.applicationContext
        val engine = defaultEngine(app)
        val version = engineVersion(app, engine)
        val tag = RuntimeSpeechEngine.normalizeLanguageTag(language)
        val main = Handler(Looper.getMainLooper())
        val coordinator = ProbeCoordinator<TextToSpeech>(
            engineName = engine,
            languageTag = tag,
            checkLanguage = { tts -> tts.setLanguage(Locale.forLanguageTag(tag)) },
            shutdown = { tts -> tts.shutdown() }
        )
        main.post {
            if (coordinator.isSettled()) return@post
            try {
                val created = TextToSpeech(app) { status -> coordinator.onInit(status) }
                coordinator.attachEngine(created)
            } catch (e: Exception) {
                log("warn", "tts probe create failed ${e.javaClass.simpleName}: ${e.message.orEmpty().take(80)}")
                coordinator.onCreateFailed()
            }
        }
        val (result, timedOut) = coordinator.awaitResult(timeoutMs) { cleanup -> main.post(cleanup) }
        result.put("engineVersion", version)
        result.put("lastStatus", RuntimeSpeechEngine.status())
        log("info", "tts probe engine=${result.optString("engine")} ver=$version lang=$tag ok=${result.optBoolean("ok")} status=${result.optInt("langStatus")} timeout=$timedOut")
        return result
    }

    fun openInstallVoiceData(context: Context): Boolean = try {
        context.startActivity(
            Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    } catch (e: Exception) {
        log("warn", "cannot open install tts data: ${e.javaClass.simpleName}")
        false
    }
}
