package com.studyontv.runtime

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 媒体暂停与可逆静音控制（迁入 `:runtime` 后支持热更新）：
 * 先请求临时音频焦点并发送暂停键，仅对无视暂停键的后台播放器执行可逆 `STREAM_MUSIC` 静音，
 * 完整保留 HDMI 固定音量保护（#116）、防音量面板闪烁（#162）、朗读免误静音（#168）与 Sony audio_hal 刷新（#197）。
 */
object RuntimeMediaPause {
    private const val PAUSE_WAIT_MS = 1500L
    private const val RESTORE_RETRY_DELAY_MS = 250L
    /** 使用临时音频焦点，确保底层 HDMI / LiveTV 信号源留在系统焦点栈中，答完题释放后自动收到 AUDIOFOCUS_GAIN 恢复声音。 */
    const val FOCUS_GAIN_TYPE = AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
    /** 朗读结束后留足 5 秒缓冲，覆盖讯飞等本地 TTS 引擎回调 onDone 早于音频缓冲区播完的尾音。 */
    private const val SPEECH_ENFORCE_GRACE_MS = 5_000L

    enum class OwnerReleaseAction { IGNORE_UNHELD, KEEP_ACTIVE, RELEASE_ALL }

    /** 统一多归属静音释放判定：未持有归属忽略，仍有其他归属保持静音，最后一个归属退出时才恢复音频。 */
    fun evaluateOwnerRelease(owners: MutableSet<String>, ownerId: String): OwnerReleaseAction {
        val removed = if (ownerId.isNotEmpty()) owners.remove(ownerId) else false
        if (ownerId.isNotEmpty() && !removed) return OwnerReleaseAction.IGNORE_UNHELD
        return if (owners.isNotEmpty()) OwnerReleaseAction.KEEP_ACTIVE else OwnerReleaseAction.RELEASE_ALL
    }

    fun nextHoldingAfterFocusChange(currentHolding: Boolean, focusChange: Int): Boolean = when (focusChange) {
        AudioManager.AUDIOFOCUS_GAIN -> true
        AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> false
        else -> currentHolding
    }

    fun <T : Any> requestFocusSlot(
        existing: T?,
        create: () -> T,
        request: (T) -> Boolean,
        abandon: (T) -> Unit = {}
    ): Pair<T?, Boolean> {
        val candidate = existing ?: create()
        val granted = request(candidate)
        if (granted) {
            if (existing != null && existing !== candidate) abandon(existing)
            return candidate to true
        }
        return existing to false
    }

    fun canAllowStreamMute(muteDenied: Boolean, originalVolume: Int, originalMuted: Boolean): Boolean =
        !muteDenied && originalVolume > 0 && !originalMuted

    fun computePreRestoreVolume(originallyMuted: Boolean, touched: Boolean, savedVolume: Int, current: Int): Int? =
        if (!originallyMuted && !touched && savedVolume > 0 && current <= 0) savedVolume else null

    fun computePostUnmuteVolume(
        originallyMuted: Boolean,
        preWrote: Boolean,
        touched: Boolean,
        savedVolume: Int,
        userVolume: Int,
        nowVolume: Int
    ): Int? {
        if (originallyMuted) return null
        if (touched && userVolume > 0 && nowVolume != userVolume && (nowVolume <= 0 || nowVolume == savedVolume)) {
            return userVolume
        }
        if (!preWrote && nowVolume > 0) return nowVolume
        return null
    }

    private val listener = AudioManager.OnAudioFocusChangeListener { change ->
        holding = nextHoldingAfterFocusChange(holding, change)
    }
    // 用 Any? 持有 API 26+ AudioFocusRequest，避免 Android 5/6 类校验触发 NoClassDefFoundError
    private var focusRequest: Any? = null
    private val owners = CopyOnWriteArraySet<String>()
    @Volatile private var holding = false
    @Volatile private var focusRequested = false
    private var muted = false
    private var api21StreamMuted = false
    private var attempts = 0
    private var lastKey = 0L
    private var originalVolume = 0
    private var originalMuted = false
    private var lastRestoreWarnAt = 0L
    private var canMute = false
    @Volatile private var muteDeniedBySystem = false
    private var muteWrites = 0

    val active: Boolean get() = owners.isNotEmpty()
    val ownerCount: Int get() = owners.size
    val levelMuted: Boolean get() = muted
    val writeCount: Int get() = muteWrites
    @Volatile var lastPauseAt: Long = 0L
        private set
    @Volatile var lastPauseHadAudio: Boolean = false
        private set
    @Volatile var lastReleaseAt: Long = 0L
        private set

    private fun log(level: String, msg: String) {
        try { RuntimeOsController.currentKernel()?.log(level, "Audio", msg) } catch (_: Throwable) { }
    }

    private fun audio(context: Context): AudioManager? =
        try { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager } catch (_: Throwable) { null }

    private fun prefs(context: Context): SharedPreferences? = try {
        context.getSharedPreferences("sotv", Context.MODE_PRIVATE)
    } catch (_: Throwable) {
        null
    }

    private fun sendPause(audio: AudioManager) {
        val now = SystemClock.uptimeMillis()
        // 仅发送可恢复的 MEDIA_PAUSE，不发破坏性的 MEDIA_STOP，避免电视 HDMI 信号源或直播应用停掉音频管线后无法自动恢复
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        lastKey = SystemClock.elapsedRealtime()
    }

    @Suppress("DEPRECATION")
    private fun requestFocus(audio: AudioManager): Boolean = try {
        focusRequested = true
        if (Build.VERSION.SDK_INT >= 26) {
            val (nextReq, granted) = requestFocusSlot(
                existing = focusRequest as? AudioFocusRequest,
                create = {
                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                    AudioFocusRequest.Builder(FOCUS_GAIN_TYPE)
                        .setAudioAttributes(attrs)
                        .setAcceptsDelayedFocusGain(false)
                        .setOnAudioFocusChangeListener(listener)
                        .build()
                },
                request = { req -> audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED },
                abandon = { old -> try { audio.abandonAudioFocusRequest(old) } catch (_: Exception) { } }
            )
            focusRequest = nextReq
            granted
        } else {
            audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, FOCUS_GAIN_TYPE) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    } catch (_: Throwable) {
        false
    }

    @Suppress("DEPRECATION")
    private fun abandonFocus(audio: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                (focusRequest as? AudioFocusRequest)?.let { audio.abandonAudioFocusRequest(it) }
                focusRequest = null
            } else {
                audio.abandonAudioFocus(listener)
            }
        } catch (_: Exception) { }
    }

    @Volatile internal var gateActiveProvider: () -> Boolean = { false }

    @Suppress("DEPRECATION")
    private fun setMuted(audio: AudioManager, value: Boolean) {
        if (Build.VERSION.SDK_INT < 23) {
            // Android 5.x setStreamMute 按客户端进程引用计数：重复 mute 会叠高计数导致单次 unmute 无法恢复；
            // 若孩子按音量+把音量顶起来，直接置 0 而不重复叠 setStreamMute 引用计数。
            if (value && api21StreamMuted) {
                val vol = try { audio.getStreamVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { 0 }
                if (vol > 0) {
                    muteWrites++
                    log("info", "mute write api21 zero-volume (#$muteWrites)")
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                }
                return
            }
            if (!value && !api21StreamMuted && try { audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0 } catch (_: Exception) { false }) {
                return
            }
            muteWrites++
            log("info", "mute write $value (#$muteWrites)")
            audio.setStreamMute(AudioManager.STREAM_MUSIC, value)
            api21StreamMuted = value
            return
        }
        val already = try {
            audio.isStreamMute(AudioManager.STREAM_MUSIC)
        } catch (_: Exception) { false }
        if (already == value) return
        muteWrites++
        log("info", "mute write $value (#$muteWrites)")
        audio.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (value) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
            0
        )
        if (value && !try { audio.isStreamMute(AudioManager.STREAM_MUSIC) } catch (_: Exception) { true }) {
            try {
                audio.setStreamMute(AudioManager.STREAM_MUSIC, true)
            } catch (e: SecurityException) {
                throw e
            } catch (_: Exception) { }
        }
    }

    private fun clearMuteRecord(context: Context) {
        try {
            prefs(context)?.edit()?.remove("media_muted")?.remove("media_original_volume")?.remove("media_original_muted")
                ?.remove("media_user_touched")?.remove("media_user_volume")?.remove("media_restore_attempts")?.commit()
        } catch (_: Throwable) { }
    }

    private fun markMuteDenied(context: Context, where: String, error: SecurityException) {
        val first = !muteDeniedBySystem
        muteDeniedBySystem = true
        canMute = false
        muted = false
        clearMuteRecord(context)
        if (first) {
            log("warn", "volume control denied by firmware in $where (${error.message.orEmpty().take(120)}), disabling mute fallback")
        }
    }

    @Synchronized
    fun targetMusicVolumeRatio(context: Context): Float? {
        if (!muted) return null
        val audio = audio(context) ?: return null
        val max = try { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) } catch (_: Exception) { 0 }
        if (max <= 0) return null
        val p = prefs(context)
        val desired = if (p?.getBoolean("media_user_touched", false) == true) {
            p.getInt("media_user_volume", originalVolume)
        } else {
            originalVolume.takeIf { it > 0 } ?: (p?.getInt("media_original_volume", 0) ?: 0)
        }
        if (desired <= 0) return null
        return (desired.toFloat() / max.toFloat()).coerceIn(0f, 1f)
    }

    @Synchronized
    @Suppress("DEPRECATION")
    fun pause(context: Context, ownerId: String) {
        if (owners.contains(ownerId)) return
        val audio = audio(context) ?: return
        if (owners.isNotEmpty()) {
            owners.add(ownerId)
            log("info", "add owner (${owners.size}), already active")
            return
        }
        recover(context)
        try {
            originalVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            originalMuted = if (Build.VERSION.SDK_INT >= 23) audio.isStreamMute(AudioManager.STREAM_MUSIC) else originalVolume == 0
            canMute = canAllowStreamMute(muteDeniedBySystem, originalVolume, originalMuted)
            attempts = 0
            lastKey = SystemClock.elapsedRealtime()
            lastPauseAt = lastKey
            owners.add(ownerId)
            val ownSpeech = RuntimeSpeechEngine.speakingRecently(SPEECH_ENFORCE_GRACE_MS)
            lastPauseHadAudio = audio.isMusicActive && !ownSpeech
            log("info", "pause start volume=$originalVolume muted=$originalMuted canMute=$canMute api=${Build.VERSION.SDK_INT} music=${audio.isMusicActive} ownSpeech=$ownSpeech owners=${owners.size}")
            if (audio.isMusicActive && !ownSpeech) {
                sendPause(audio)
                attempts = 1
            }
            holding = requestFocus(audio)
        } catch (_: Exception) { }
    }

    @Synchronized
    fun enforce(context: Context) {
        if (!active) return
        if (RuntimeSpeechEngine.speakingRecently(SPEECH_ENFORCE_GRACE_MS)) return
        val audio = audio(context) ?: return
        try {
            if (!audio.isMusicActive) return
            if (muted) {
                val audible = if (Build.VERSION.SDK_INT >= 23) !audio.isStreamMute(AudioManager.STREAM_MUSIC)
                else audio.getStreamVolume(AudioManager.STREAM_MUSIC) > 0
                if (audible) {
                    val p = prefs(context)
                    val nowVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    if (p != null && (!p.getBoolean("media_user_touched", false) || p.getInt("media_user_volume", -1) != nowVolume)) {
                        try { p.edit().putBoolean("media_user_touched", true).putInt("media_user_volume", nowVolume).apply() } catch (_: Throwable) { }
                    }
                    setMuted(audio, true)
                }
                return
            }
            if (SystemClock.elapsedRealtime() - lastKey < PAUSE_WAIT_MS) return
            if (!holding) holding = requestFocus(audio)
            if (!canMute) {
                if (attempts < 2) {
                    sendPause(audio)
                    attempts++
                }
                return
            }
            if (attempts < 2) {
                sendPause(audio)
                attempts++
                return
            }
            val p = prefs(context) ?: return
            if (!p.edit().putBoolean("media_muted", true)
                    .putInt("media_original_volume", originalVolume)
                    .putBoolean("media_original_muted", originalMuted)
                    .putBoolean("media_user_touched", false)
                    .putInt("media_user_volume", 0)
                    .putInt("media_restore_attempts", 0).commit()
            ) return
            muted = true
            setMuted(audio, true)
            log("warn", "enforce: player ignored pause, muted music stream (original volume=$originalVolume, originally muted=$originalMuted)")
        } catch (e: SecurityException) {
            markMuteDenied(context, "enforce", e)
        } catch (_: Throwable) { }
    }

    @Suppress("DEPRECATION")
    private fun restore(context: Context): Boolean {
        val state = prefs(context) ?: return false
        val wasMediaMuted = try { state.getBoolean("media_muted", false) } catch (_: Throwable) { return false }
        if (!wasMediaMuted) {
            muted = false
            return true
        }
        val audio = audio(context) ?: return false
        return try {
            val wasMuted = state.getBoolean("media_original_muted", false)
            val savedVolume = state.getInt("media_original_volume", 0)
            val originallyMuted = wasMuted && savedVolume <= 0
            val touched = state.getBoolean("media_user_touched", false)
            val userVolume = state.getInt("media_user_volume", 0)
            val current = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
            val preWriteVolume = computePreRestoreVolume(originallyMuted, touched, savedVolume, current)
            val writeVolume = preWriteVolume != null
            if (Build.VERSION.SDK_INT < 23 && !originallyMuted) {
                // Android 5.x 必须先解引用计数静音再设音量，避免音量被静音层吞掉
                setMuted(audio, false)
            }
            if (preWriteVolume != null) {
                audio.setStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    preWriteVolume.coerceIn(0, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)),
                    0
                )
            }
            if (!originallyMuted) {
                if (Build.VERSION.SDK_INT >= 23) {
                    setMuted(audio, false)
                    try { audio.setStreamMute(AudioManager.STREAM_MUSIC, false) } catch (_: Exception) { }
                }
                val nowVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val postWriteVolume = computePostUnmuteVolume(originallyMuted, writeVolume, touched, savedVolume, userVolume, nowVolume)
                if (postWriteVolume != null) {
                    try {
                        audio.setStreamVolume(
                            AudioManager.STREAM_MUSIC,
                            postWriteVolume.coerceIn(0, audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)),
                            0
                        )
                    } catch (e: SecurityException) {
                        throw e
                    } catch (_: Exception) { }
                }
                val restoredVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                val stillMuted = if (Build.VERSION.SDK_INT >= 23) try { audio.isStreamMute(AudioManager.STREAM_MUSIC) } catch (_: Exception) { false } else false
                if ((writeVolume && restoredVolume <= 0) || stillMuted) {
                    val tries = state.getInt("media_restore_attempts", 0) + 1
                    if (tries < 10) {
                        state.edit().putInt("media_restore_attempts", tries).apply()
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastRestoreWarnAt > 30000) {
                            lastRestoreWarnAt = now
                            log("warn", "restore deferred: volume=$restoredVolume stillMuted=$stillMuted (saved=$savedVolume try=$tries)")
                        }
                        return false
                    }
                    log("warn", "restore gave up after $tries tries (saved=$savedVolume volume=$restoredVolume stillMuted=$stillMuted)")
                }
            }
            clearMuteRecord(context)
            muted = false
            log("info", "restored volume=$savedVolume wasMuted=$wasMuted originallyMuted=$originallyMuted touched=$touched userVolume=$userVolume holding=$holding")
            true
        } catch (e: SecurityException) {
            markMuteDenied(context, "restore", e)
            true
        } catch (e: Throwable) {
            log("error", "restore failed: ${e.javaClass.simpleName} ${e.message.orEmpty().take(80)}")
            false
        }
    }

    @Synchronized
    fun recover(context: Context) {
        if (!active && !gateActiveProvider()) try { restore(context) } catch (_: Throwable) { }
    }

    @Synchronized
    private fun retryRestoreAfterRelease(context: Context) {
        if (!active && try { restore(context) } catch (_: Throwable) { false }) muted = false
    }

    @Synchronized
    fun releaseAll(context: Context) {
        owners.clear()
        release(context, "")
    }

    @Synchronized
    fun release(context: Context, ownerId: String) {
        val action = evaluateOwnerRelease(owners, ownerId)
        if (action == OwnerReleaseAction.IGNORE_UNHELD) {
            // 热更切换新内核后内存 owners 已空但磁盘仍标记 media_muted=true 时，兜底恢复音量
            if (owners.isEmpty()) recover(context)
            return
        }
        if (action != OwnerReleaseAction.RELEASE_ALL) return
        lastReleaseAt = SystemClock.elapsedRealtime()
        if (ownerId.isNotEmpty()) log("info", "release owner=$ownerId, active=false muted=$muted")
        // 解锁离开答题页时先立刻释放朗读占用的 AudioTrack 与 TTS，避免电视音频 HAL 在交还焦点瞬间仍被备用流占用
        RuntimeSpeechEngine.releaseAudioHardwareNow()
        val restored = try { restore(context) } catch (_: Throwable) { false }
        if (restored) {
            muted = false
        } else {
            val appCtx = context.applicationContext ?: context
            try {
                Looper.getMainLooper()?.let { looper ->
                    Handler(looper).postDelayed({ retryRestoreAfterRelease(appCtx) }, RESTORE_RETRY_DELAY_MS)
                }
            } catch (_: Throwable) { }
        }
        if (focusRequested || holding || focusRequest != null) audio(context)?.let(::abandonFocus)
        focusRequest = null
        focusRequested = false
        holding = false
        attempts = 0
    }

    @Synchronized
    fun stopRuntime() {
        val ctx = RuntimeOsController.currentKernel()?.appContext
        if (ctx != null && (focusRequested || holding || focusRequest != null)) {
            audio(ctx)?.let(::abandonFocus)
        }
        focusRequest = null
        focusRequested = false
        holding = false
        owners.clear()
        attempts = 0
    }

    fun stateJson(context: Context? = RuntimeOsController.currentKernel()?.appContext): JSONObject {
        val ratio = if (context != null) targetMusicVolumeRatio(context) else null
        return JSONObject()
            .put("handled", true)
            .put("active", active)
            .put("ownerCount", ownerCount)
            .put("levelMuted", levelMuted)
            .put("writeCount", writeCount)
            .put("lastPauseAt", lastPauseAt)
            .put("lastPauseHadAudio", lastPauseHadAudio)
            .put("lastReleaseAt", lastReleaseAt)
            .apply { if (ratio != null) put("targetMusicVolumeRatio", ratio.toDouble()) }
    }

    fun handleBridge(action: String, payloadJson: String): String? {
        if (!action.startsWith("media_pause_")) return null
        val ctx = RuntimeOsController.currentKernel()?.appContext
            ?: return JSONObject().put("handled", false).toString()
        val payload = try { JSONObject(payloadJson.ifBlank { "{}" }) } catch (_: Exception) { JSONObject() }
        when (action) {
            "media_pause_state" -> return stateJson(ctx).toString()
            "media_pause_pause" -> pause(ctx, payload.optString("ownerId").ifBlank { "default" })
            "media_pause_enforce" -> enforce(ctx)
            "media_pause_recover" -> recover(ctx)
            "media_pause_release" -> release(ctx, payload.optString("ownerId").ifBlank { "default" })
            "media_pause_release_all" -> releaseAll(ctx)
            else -> return null
        }
        return stateJson(ctx).toString()
    }
}
