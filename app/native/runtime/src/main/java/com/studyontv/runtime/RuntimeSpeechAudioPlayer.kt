package com.studyontv.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 语音与题目音频播放管线（迁入 `:runtime` 后支持热更新）：
 * - 云端 MP3 优先通过 `MediaExtractor` + `MediaCodec` 解码成 PCM 走 `AudioTrack`，彻底绕开 TCL `UniGstPlayer` 提前 EOS（#258）；
 * - 同一采样率/声道/音频路由下复用 `AudioTrack` 实例并在空闲 15 秒后释放，消除创维/酷开固件高频重建音频轨导致后续题目静默（#247）；
 * - 备用音频流改用感知平方根增益曲线（下限 0.45），避免电视客厅 15–25 档音量切备用流后被压成听不见（#247）。
 */
object RuntimeSpeechAudioPlayer {
    private const val TRACK_IDLE_RELEASE_MS = 15_000L
    const val FALLBACK_GAIN_FLOOR = 0.45f

    data class TrackSpec(val sampleRate: Int, val channelMask: Int, val usage: Int)
    data class PlaybackRoute(val attributes: AudioAttributes, val usage: Int, val gain: Float)

    private val workerLock = Any()
    @Volatile private var worker = newDaemonSingleExecutor("sotv-speech-play")
    @Volatile private var prefetchWorker = newDaemonSingleExecutor("sotv-speech-prefetch")
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var player: MediaPlayer? = null
    private val trackLock = Any()
    private var cachedTrack: AudioTrack? = null
    private var cachedSpec: TrackSpec? = null
    private var trackInUse = false
    private var pendingReleaseTrack = false
    private var idleReleaseTask: Runnable? = null
    private var audioFile: File? = null
    @Volatile private var lastFallbackRouteAt = 0L

    private fun newDaemonSingleExecutor(name: String) = Executors.newSingleThreadExecutor { r ->
        Thread(r, name).apply { isDaemon = true }
    }

    private fun ensureWorker() = synchronized(workerLock) {
        if (worker.isShutdown) worker = newDaemonSingleExecutor("sotv-speech-play")
        worker
    }

    private fun ensurePrefetchWorker() = synchronized(workerLock) {
        if (prefetchWorker.isShutdown) prefetchWorker = newDaemonSingleExecutor("sotv-speech-prefetch")
        prefetchWorker
    }

    private fun log(level: String, msg: String) {
        try { RuntimeOsController.currentKernel()?.log(level, "Speech", msg) } catch (_: Throwable) { }
    }

    fun canReuseTrack(current: TrackSpec?, wanted: TrackSpec, initialized: Boolean): Boolean =
        initialized && current != null && current == wanted

    fun resolveAudioUsage(
        musicMuted: Boolean,
        sdkInt: Int,
        accessibilityAudible: Boolean,
        alarmAudible: Boolean,
        notificationAudible: Boolean,
        avoidAccessibilityStream: Boolean = false
    ): Int {
        if (!musicMuted) return AudioAttributes.USAGE_MEDIA
        if (!avoidAccessibilityStream && sdkInt >= 26 && accessibilityAudible) {
            return AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        }
        if (alarmAudible) return AudioAttributes.USAGE_ALARM
        if (notificationAudible) return AudioAttributes.USAGE_NOTIFICATION
        if (sdkInt >= 26 && accessibilityAudible) return AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY
        return AudioAttributes.USAGE_MEDIA
    }

    /**
     * 电视 `STREAM_MUSIC` 音量档位是对数曲线，而 `AudioTrack.setVolume` 是线性幅值；
     * 按平方根换算并保底 0.45，既避免切到满音量闹钟流震耳，也不再把 15–25 档客厅音量压到几乎无声（#247）。
     */
    fun computeFallbackGain(usage: Int, musicRatio: Float?, fallbackRatio: Float?): Float {
        if (usage == AudioAttributes.USAGE_MEDIA) return 1f
        if (musicRatio == null || fallbackRatio == null || musicRatio <= 0f || fallbackRatio <= 0f) return 1f
        val linearRatio = (musicRatio / fallbackRatio).coerceIn(0f, 1f)
        return kotlin.math.sqrt(linearRatio.toDouble()).toFloat().coerceIn(FALLBACK_GAIN_FLOOR, 1f)
    }

    fun fallbackStreamRecentlyActive(graceMs: Long = 5_000L): Boolean {
        if (!RuntimeMediaPause.levelMuted) return false
        val at = lastFallbackRouteAt
        if (at <= 0L) return false
        if (RuntimeSpeechEngine.speaking()) return true
        val now = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { return false }
        return now - at < graceMs
    }

    @Suppress("DEPRECATION")
    private fun isStreamAudible(audio: AudioManager, stream: Int, sdkInt: Int): Boolean = try {
        val vol = audio.getStreamVolume(stream)
        val muted = if (sdkInt >= 23) audio.isStreamMute(stream) else vol <= 0
        vol > 0 && !muted
    } catch (_: Exception) {
        false
    }

    @SuppressLint("InlinedApi")
    private fun streamForUsage(usage: Int): Int? = when (usage) {
        AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY ->
            if (Build.VERSION.SDK_INT >= 26) AudioManager.STREAM_ACCESSIBILITY else null
        AudioAttributes.USAGE_ALARM -> AudioManager.STREAM_ALARM
        AudioAttributes.USAGE_NOTIFICATION -> AudioManager.STREAM_NOTIFICATION
        else -> null
    }

    private fun streamVolumeRatio(audio: AudioManager, stream: Int): Float? = try {
        val max = audio.getStreamMaxVolume(stream)
        val cur = audio.getStreamVolume(stream)
        if (max > 0 && cur > 0) (cur.toFloat() / max.toFloat()).coerceIn(0f, 1f) else null
    } catch (_: Exception) {
        null
    }

    private fun isHisenseDevice(): Boolean {
        val m = Build.MANUFACTURER.orEmpty()
        val b = Build.BRAND.orEmpty()
        val model = Build.MODEL.orEmpty()
        return "$m $b $model".lowercase(Locale.US).let { it.contains("hisense") || it.contains("vidaa") }
    }

    @SuppressLint("InlinedApi")
    fun routeFor(context: Context?): PlaybackRoute {
        var usage = AudioAttributes.USAGE_MEDIA
        var gain = 1f
        if (RuntimeMediaPause.levelMuted && context != null) {
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            val sdk = Build.VERSION.SDK_INT
            if (audio != null) {
                usage = resolveAudioUsage(
                    musicMuted = true,
                    sdkInt = sdk,
                    accessibilityAudible = sdk >= 26 && isStreamAudible(audio, AudioManager.STREAM_ACCESSIBILITY, sdk),
                    alarmAudible = isStreamAudible(audio, AudioManager.STREAM_ALARM, sdk),
                    notificationAudible = isStreamAudible(audio, AudioManager.STREAM_NOTIFICATION, sdk),
                    avoidAccessibilityStream = isHisenseDevice()
                )
                if (usage != AudioAttributes.USAGE_MEDIA) {
                    lastFallbackRouteAt = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { 0L }
                    val fallbackRatio = streamForUsage(usage)?.let { streamVolumeRatio(audio, it) }
                    val musicRatio = RuntimeMediaPause.targetMusicVolumeRatio(context)
                    gain = computeFallbackGain(usage, musicRatio, fallbackRatio)
                    log("info", "music stream muted by MediaPause, routing speech to usage=$usage gain=${String.format(Locale.US, "%.2f", gain)}")
                }
            }
        }
        val attrs = AudioAttributes.Builder().setUsage(usage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        return PlaybackRoute(attrs, usage, gain)
    }

    fun stopNow(releaseTrack: Boolean = false) {
        synchronized(trackLock) {
            cancelIdleReleaseLocked()
            val t = cachedTrack
            if (t != null) {
                try { t.pause(); t.flush() } catch (_: Exception) { }
                if (releaseTrack) {
                    if (trackInUse) {
                        // 正在阻塞 write() 时不可并发 release()，标记延迟释放由 playPcm finally 回收
                        pendingReleaseTrack = true
                    } else {
                        try { t.release() } catch (_: Exception) { }
                        cachedTrack = null
                        cachedSpec = null
                        pendingReleaseTrack = false
                    }
                } else {
                    scheduleIdleReleaseLocked()
                }
            }
        }
        try { player?.release() } catch (_: Exception) { }
        player = null
        try { audioFile?.delete() } catch (_: Exception) { }
        audioFile = null
    }

    fun stopRuntime() {
        stopNow(releaseTrack = true)
        synchronized(workerLock) {
            try { worker.shutdownNow() } catch (_: Throwable) { }
            try { prefetchWorker.shutdownNow() } catch (_: Throwable) { }
        }
    }

    private fun cancelIdleReleaseLocked() {
        val pending = idleReleaseTask
        idleReleaseTask = null
        if (pending != null) {
            try { mainHandler.removeCallbacks(pending) } catch (_: Throwable) { }
        }
    }

    private fun scheduleIdleReleaseLocked() {
        cancelIdleReleaseLocked()
        val task = Runnable {
            try {
                ensureWorker().execute {
                    synchronized(trackLock) {
                        if (RuntimeSpeechEngine.speaking() || trackInUse) return@execute
                        val t = cachedTrack ?: return@execute
                        cachedTrack = null
                        cachedSpec = null
                        idleReleaseTask = null
                        try { t.pause(); t.flush() } catch (_: Exception) { }
                        try { t.release() } catch (_: Exception) { }
                    }
                }
            } catch (_: Throwable) { }
        }
        idleReleaseTask = task
        try { mainHandler.postDelayed(task, TRACK_IDLE_RELEASE_MS) } catch (_: Throwable) { }
    }

    private fun releaseTrackLocked(target: AudioTrack?) {
        if (target == null) return
        if (cachedTrack === target) {
            cachedTrack = null
            cachedSpec = null
            cancelIdleReleaseLocked()
        }
        try { target.pause(); target.flush() } catch (_: Exception) { }
        try { target.release() } catch (_: Exception) { }
    }

    fun playUrl(
        context: Context,
        url: String,
        request: Int,
        onDone: () -> Unit,
        onFailed: (reason: String, message: String) -> Unit
    ) {
        try {
            val route = routeFor(context)
            player = MediaPlayer().apply {
                setAudioAttributes(route.attributes); setDataSource(url)
                if (route.gain < 0.999f) setVolume(route.gain, route.gain)
                setOnPreparedListener {
                    if (request == RuntimeSpeechEngine.currentGeneration()) {
                        RuntimeSpeechEngine.markSpeaking(true); start()
                    } else release()
                }
                setOnCompletionListener {
                    release()
                    if (request == RuntimeSpeechEngine.currentGeneration()) {
                        RuntimeSpeechEngine.markSpeaking(false); player = null; onDone()
                    }
                }
                setOnErrorListener { _, what, extra ->
                    release()
                    if (request == RuntimeSpeechEngine.currentGeneration()) {
                        RuntimeSpeechEngine.markSpeaking(false); player = null
                    }
                    onFailed("player-error", "音频无法播放（what=$what extra=$extra），请检查网络或改用朗读")
                    true
                }
                prepareAsync()
            }
        } catch (e: Exception) {
            try { player?.release() } catch (_: Exception) { }
            player = null
            onFailed(
                e.javaClass.simpleName,
                "音频无法播放（${e.javaClass.simpleName} ${e.message?.take(80).orEmpty()}），请检查网络或改用朗读"
            )
        }
    }

    fun cloudPart(
        context: Context,
        main: Handler,
        parts: List<String>,
        index: Int,
        language: String,
        config: JSONObject,
        gradingJson: String,
        mode: String,
        request: Int,
        configuredMode: String = mode,
        localOnly: Boolean = false,
        previousCloudError: String = "",
        allowSystemFallback: Boolean = true
    ) {
        if (index >= parts.size || RuntimeSpeechEngine.currentGeneration() != request) return
        ensureWorker().execute {
            if (RuntimeSpeechEngine.currentGeneration() != request) return@execute
            try {
                val bytes = RuntimeCloudSpeech.synthWithCache(context, mode, config, gradingJson, language, parts[index])
                if (index + 1 < parts.size && mode in listOf("edge", "deepseek")) {
                    try {
                        ensurePrefetchWorker().execute {
                            if (RuntimeSpeechEngine.currentGeneration() == request) {
                                try {
                                    RuntimeCloudSpeech.synthWithCache(context, mode, config, gradingJson, language, parts[index + 1])
                                } catch (_: Exception) { }
                            }
                        }
                    } catch (_: Throwable) { }
                }
                // DeepSeek 直接解析 WAV；Edge / Azure / 阿里云 MP3 优先用 MediaCodec 在进程内解码成 PCM 走 AudioTrack（#258）
                var tempMp3File: File? = null
                val pcm: RuntimeAudioCodec.Pcm? = if (mode == "deepseek") {
                    val parsed = RuntimeAudioCodec.parseWav(bytes)?.let { RuntimeAudioCodec.normalizePcm(it) }
                    if (parsed == null && !RuntimeAudioCodec.isWave(bytes)) {
                        throw IllegalStateException("云端朗读返回的不是音频：${RuntimeCloudSpeech.bodySnippet(bytes)}")
                    }
                    parsed
                } else {
                    val tmp = File.createTempFile("reading-", ".mp3", context.cacheDir)
                    tmp.writeBytes(bytes)
                    val decoded = RuntimeAudioCodec.decodeMp3ToPcm(tmp)?.let { RuntimeAudioCodec.normalizePcm(it) }
                    if (decoded != null) {
                        tmp.delete()
                    } else {
                        tempMp3File = tmp
                    }
                    decoded
                }

                if (pcm != null) {
                    main.post {
                        if (RuntimeSpeechEngine.currentGeneration() != request) return@post
                        playPcm(
                            context, pcm, request, main,
                            onStarted = if (index == 0) {
                                { RuntimeSpeechEngine.notify(true, mode, "ok", language, language, false, "", request) }
                            } else null,
                            onDone = { cloudPart(context, main, parts, index + 1, language, config, gradingJson, mode, request, configuredMode, localOnly, previousCloudError, allowSystemFallback) },
                            onError = {
                                if (allowSystemFallback) {
                                    RuntimeSpeechEngine.fallbackToSystem(context, parts.drop(index).joinToString(""), language, request, mode)
                                } else {
                                    RuntimeSpeechEngine.notify(false, mode, "cloud-unavailable", language, "", true, "云端语音播放失败，请检查网络或电视语音设置", request)
                                }
                            }
                        )
                    }
                    return@execute
                }

                val file = tempMp3File ?: File.createTempFile("reading-", if (mode == "deepseek") ".wav" else ".mp3", context.cacheDir).also {
                    it.writeBytes(bytes)
                }
                main.post {
                    if (RuntimeSpeechEngine.currentGeneration() != request) { file.delete(); return@post }
                    try {
                        audioFile = file
                        val route = routeFor(context)
                        player = MediaPlayer().apply {
                            setAudioAttributes(route.attributes)
                            // 显式传 fd + offset + length，避免厂商 MediaPlayer 收到异常长度哨兵值（#258）
                            FileInputStream(file).use { fis -> setDataSource(fis.fd, 0L, file.length()) }
                            if (route.gain < 0.999f) setVolume(route.gain, route.gain)
                            setOnCompletionListener { mp ->
                                mp.release()
                                file.delete()
                                if (RuntimeSpeechEngine.currentGeneration() == request) {
                                    RuntimeSpeechEngine.markSpeaking(false)
                                    if (player === mp) player = null
                                    if (audioFile == file) audioFile = null
                                    cloudPart(context, main, parts, index + 1, language, config, gradingJson, mode, request, configuredMode, localOnly, previousCloudError, allowSystemFallback)
                                }
                            }
                            setOnErrorListener { mp, what, extra ->
                                mp.release()
                                file.delete()
                                if (RuntimeSpeechEngine.currentGeneration() == request) {
                                    RuntimeSpeechEngine.markSpeaking(false)
                                    if (player === mp) player = null
                                    if (audioFile == file) audioFile = null
                                    log("warn", "cloud audio error mode=$mode what=$what extra=$extra, fallback=$allowSystemFallback")
                                    if (allowSystemFallback) {
                                        RuntimeSpeechEngine.fallbackToSystem(context, parts.drop(index).joinToString(""), language, request, mode)
                                    } else {
                                        RuntimeSpeechEngine.notify(false, mode, "cloud-unavailable", language, "", true, "云端语音播放失败（what=$what extra=$extra）", request)
                                    }
                                }
                                true
                            }
                            prepare(); RuntimeSpeechEngine.markSpeaking(true); start()
                            if (index == 0) RuntimeSpeechEngine.notify(true, mode, "ok", language, language, false, "", request)
                        }
                    } catch (e: Exception) {
                        log("warn", "cloud playback failed mode=$mode ${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}, fallback=$allowSystemFallback")
                        try { player?.release() } catch (_: Exception) { }
                        player = null; file.delete(); audioFile = null
                        if (RuntimeSpeechEngine.currentGeneration() == request) {
                            if (allowSystemFallback) {
                                RuntimeSpeechEngine.fallbackToSystem(context, parts.drop(index).joinToString(""), language, request, mode)
                            } else {
                                RuntimeSpeechEngine.notify(false, mode, "cloud-unavailable", language, "", true, "云端语音播放失败：${e.message.orEmpty().take(80)}", request)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                if (RuntimeSpeechEngine.currentGeneration() != request) return@execute
                val errMsg = (e.message ?: e.javaClass.simpleName).take(120)
                val cloudNotice = if (errMsg.startsWith("DeepSeek") || errMsg.startsWith("云端")) errMsg else "云端朗读失败：$errMsg"
                val nextMode = RuntimeSpeechEngine.nextFallbackMode(configuredMode, mode, localOnly)
                if (nextMode == "edge") {
                    log("warn", "cloud synth failed mode=$mode ${e.javaClass.simpleName}: $errMsg, fallback to edge")
                    val remainingText = parts.drop(index).joinToString("")
                    val edgeParts = RuntimeSpeechEngine.cloudChunks(remainingText, "edge")
                    main.post {
                        if (RuntimeSpeechEngine.currentGeneration() != request) return@post
                        cloudPart(
                            context, main, edgeParts, 0, language, config, gradingJson,
                            mode = "edge", request = request, configuredMode = "edge",
                            localOnly = localOnly, previousCloudError = cloudNotice,
                            allowSystemFallback = allowSystemFallback
                        )
                    }
                    return@execute
                }
                val finalNotice = if (previousCloudError.isNotEmpty() && previousCloudError != cloudNotice) {
                    "$previousCloudError；备用 Edge 朗读也失败：$errMsg"
                } else {
                    cloudNotice
                }
                if (!allowSystemFallback) {
                    log("warn", "cloud synth failed mode=$mode ${e.javaClass.simpleName}: $errMsg (system already failed)")
                    RuntimeSpeechEngine.notify(false, mode, "cloud-unavailable", language, "", true, finalNotice, request)
                    return@execute
                }
                // 先回退系统朗读，仅在系统朗读也不可用时才上报失败，避免系统朗读正常发声时误退回听力次数或弹失败提示
                log("warn", "cloud synth failed mode=$mode ${e.javaClass.simpleName}: $errMsg, fallback to system")
                main.post {
                    if (RuntimeSpeechEngine.currentGeneration() != request) return@post
                    RuntimeSpeechEngine.fallbackToSystem(context, parts.drop(index).joinToString(""), language, request, mode, finalNotice)
                }
            }
        }
    }

    fun validatePcmBufferSize(minBytes: Int): Int {
        require(minBytes > 0) { "AudioTrack minBufferSize invalid ($minBytes)" }
        return maxOf(minBytes, 16 * 1024)
    }

    fun validateAudioTrackState(state: Int) {
        if (state != AudioTrack.STATE_INITIALIZED) {
            throw IllegalStateException("AudioTrack not initialized (state=$state)")
        }
    }

    fun validatePcmWrite(written: Int, isCurrent: Boolean): Int {
        if (written > 0) return written
        if (!isCurrent) return 0
        throw IllegalStateException("AudioTrack.write failed (code=$written)")
    }

    /**
     * 复用 AudioTrack 时的单调播放进度追踪器：
     * 防止 stopNow 异步 flush 把 playbackHeadPosition 归零时发生无符号下溢，导致刚开播就被 finally 里的 pause 瞬间掐音。
     */
    class PcmHeadTracker(
        initialHead: Long,
        val totalFrames: Long,
        sampleRate: Int,
        val startedAtMs: Long
    ) {
        private val safeRate = sampleRate.coerceAtLeast(8_000).toLong()
        val durationMs: Long = (totalFrames * 1000L / safeRate).coerceAtLeast(0L)
        private val minWallMs: Long = ((durationMs * 85L) / 100L).coerceAtMost(durationMs)
        private val maxWallMs: Long = durationMs + 3_000L
        private var lastHead: Long = initialHead and 0xFFFFFFFFL
        private var lastPollMs: Long = startedAtMs
        var playedFrames: Long = 0L
            private set

        /** 返回 true 表示仍在播放应继续等待，false 表示已播完或到达超时兜底。 */
        fun shouldContinue(rawHead: Long, nowMs: Long): Boolean {
            val head = rawHead and 0xFFFFFFFFL
            val delta = (head - lastHead) and 0xFFFFFFFFL
            // 阻塞式 AudioTrack.write() 超过 2 秒时，按实际流逝墙钟扩展合理帧增量上限，防止把已播帧误判为下溢而丢弃
            val dtMs = (nowMs - lastPollMs).coerceAtLeast(1_000L)
            val maxPlausibleStep = safeRate * ((dtMs / 1_000L) + 2L)
            if (delta in 1L..maxPlausibleStep) {
                playedFrames += delta
            } else if (delta > maxPlausibleStep) {
                // flush 异步把 head 归零后若已从 0 推进少量帧，只计入已推进的合理帧数，绝不计下溢巨值
                if (head in 1L..maxPlausibleStep) playedFrames += head
            }
            lastHead = head
            lastPollMs = nowMs
            val elapsed = (nowMs - startedAtMs).coerceAtLeast(0L)
            if (elapsed >= maxWallMs) return false
            if (playedFrames >= totalFrames && elapsed >= minWallMs) return false
            return true
        }
    }

    /** 复用同规格 AudioTrack 顺序播放 16 位 PCM，减少酷开/创维等固件输出端口频繁重建（#247）。 */
    private fun playPcm(
        context: Context,
        pcm: RuntimeAudioCodec.Pcm,
        request: Int,
        main: Handler,
        onStarted: (() -> Unit)? = null,
        onDone: () -> Unit,
        onError: (String) -> Unit
    ) {
        ensureWorker().execute {
            var activeTrack: AudioTrack? = null
            var broken = false
            try {
                if (request != RuntimeSpeechEngine.currentGeneration()) return@execute
                val mask = if (pcm.channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
                val route = routeFor(context)
                val wantedSpec = TrackSpec(pcm.sampleRate, mask, route.usage)
                val obtained = synchronized(trackLock) {
                    if (request != RuntimeSpeechEngine.currentGeneration()) return@execute
                    cancelIdleReleaseLocked()
                    pendingReleaseTrack = false
                    val existing = cachedTrack
                    val existingValid = existing != null && try { existing.state == AudioTrack.STATE_INITIALIZED } catch (_: Exception) { false }
                    val track = if (canReuseTrack(cachedSpec, wantedSpec, existingValid)) {
                        try {
                            if (existing!!.playState != AudioTrack.PLAYSTATE_PLAYING) existing.flush()
                        } catch (_: Exception) { }
                        existing!!
                    } else {
                        releaseTrackLocked(existing)
                        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(pcm.sampleRate).setChannelMask(mask).build()
                        val minBytes = AudioTrack.getMinBufferSize(pcm.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
                        val bufferBytes = validatePcmBufferSize(minBytes)
                        val created = AudioTrack(
                            route.attributes, format, bufferBytes, AudioTrack.MODE_STREAM,
                            AudioManager.AUDIO_SESSION_ID_GENERATE
                        )
                        try {
                            validateAudioTrackState(created.state)
                        } catch (e: Exception) {
                            try { created.release() } catch (_: Exception) { }
                            throw e
                        }
                        cachedTrack = created
                        cachedSpec = wantedSpec
                        created
                    }
                    trackInUse = true
                    track
                }
                activeTrack = obtained
                try { obtained.setVolume(route.gain.coerceIn(0f, 1f)) } catch (_: Exception) { }
                val startHead = obtained.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                val startedAt = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { System.currentTimeMillis() }
                RuntimeSpeechEngine.markSpeaking(true)
                obtained.play()
                if (request == RuntimeSpeechEngine.currentGeneration()) onStarted?.invoke()
                var offset = 0
                while (offset < pcm.data.size && request == RuntimeSpeechEngine.currentGeneration()) {
                    val written = obtained.write(pcm.data, offset, minOf(16 * 1024, pcm.data.size - offset))
                    val advance = validatePcmWrite(written, request == RuntimeSpeechEngine.currentGeneration())
                    if (advance == 0) break
                    offset += advance
                }
                // 补 30ms 尾静音并等待写入帧播完，避免酷开/TCL 音频缓冲吞尾音
                val padFrames = (pcm.sampleRate * 30L / 1000L).coerceAtLeast(1L)
                val padBytes = ByteArray((padFrames * pcm.frameBytes).toInt().coerceAtMost(8192))
                if (request == RuntimeSpeechEngine.currentGeneration() && padBytes.isNotEmpty()) {
                    obtained.write(padBytes, 0, padBytes.size)
                }
                val totalFrames = pcm.frames + (padBytes.size / pcm.frameBytes.coerceAtLeast(1))
                val tracker = PcmHeadTracker(startHead, totalFrames, pcm.sampleRate, startedAt)
                while (request == RuntimeSpeechEngine.currentGeneration()) {
                    val now = try { SystemClock.elapsedRealtime() } catch (_: Throwable) { System.currentTimeMillis() }
                    val head = obtained.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                    if (!tracker.shouldContinue(head, now)) break
                    Thread.sleep(20)
                }
                if (request == RuntimeSpeechEngine.currentGeneration()) {
                    main.post { if (request == RuntimeSpeechEngine.currentGeneration()) onDone() }
                }
            } catch (e: Exception) {
                broken = true
                val message = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(80)}"
                log("warn", "pcm playback failed $message")
                main.post { if (RuntimeSpeechEngine.currentGeneration() == request) onError(message) }
            } finally {
                if (request == RuntimeSpeechEngine.currentGeneration()) RuntimeSpeechEngine.markSpeaking(false)
                synchronized(trackLock) {
                    trackInUse = false
                    val shouldRelease = broken || pendingReleaseTrack
                    pendingReleaseTrack = false
                    if (shouldRelease) {
                        releaseTrackLocked(activeTrack)
                    } else if (activeTrack != null && cachedTrack === activeTrack) {
                        try { activeTrack.pause() } catch (_: Exception) { }
                        scheduleIdleReleaseLocked()
                    }
                }
            }
        }
    }
}
