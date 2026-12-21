package com.studyontv.tv

import android.app.Activity
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView

/**
 * 公益视频学习页。
 *
 * 播放失败不能把人锁死：MP4 有声音没画面、编码不被电视支持、地址其实是个网页时，
 * `VideoView.isPlaying` 仍可能是 true，学习时长也永远不涨。所以这里额外看两件事：
 *  1. 播放器有没有真的把第一帧渲染出来（MEDIA_INFO_VIDEO_RENDERING_START）；
 *  2. 任务是不是还在（跨天 / 家长重设后旧任务会过期）。
 * 当家长配置了多条视频时，一条播完但时长未满会自动按顺序轮换或随机切换下一条；
 * 单条失效时优先跳过坏链播下一条，全部都播不了才报错停下。
 */
class EducationalVideoActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var video: VideoView
    private lateinit var status: TextView
    private lateinit var complete: Button
    private var resumed = false
    /** 第一帧是否已经渲染出来（黑屏检测） */
    private var renderStarted = false
    private var preparedAt = 0L
    private var openedAt = 0L
    /** 出错后保留原因：tick 每秒会重写状态栏，不能让错误提示被覆盖掉 */
    private var failure = ""
    private var playlist: List<String> = emptyList()
    private var playOrder: String = VideoLessons.ORDER_SEQUENCE
    private var currentIndex = 0
    private var currentUrl = ""
    private val playedIndices = LinkedHashSet<Int>()
    private var consecutiveFailures = 0
    private val id get() = intent.getStringExtra("lessonId").orEmpty()
    private val tick = object : Runnable {
        override fun run() {
            if (tickOnce()) handler.postDelayed(this, 1000)
        }
    }

    private fun tickOnce(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!checkPlayback(now)) return false
        try {
            val progress = DeviceRuntime.learning.videoProgress(id, video.isPlaying)
            if (progress.optBoolean("expired")) {
                status.text = getString(R.string.video_expired)
                Diag.info("Video", "lesson expired, leaving player id=$id")
                finish()
                return false
            }
            val seconds = progress.optLong("remainingSeconds")
            status.text = if (seconds > 0) getString(R.string.video_remaining, seconds) else getString(R.string.video_done_ready)
            complete.isEnabled = seconds == 0L
        } catch (e: Exception) { fail(e.message ?: getString(R.string.video_task_error)); return false }
        return true
    }

    /** true = 还在正常播；false = 已经报错并停住（不要继续循环） */
    private fun checkPlayback(now: Long): Boolean {
        if (failure.isNotEmpty()) return false
        val playing = ::video.isInitialized && video.isPlaying
        val message = when {
            preparedAt > 0 && !renderStarted && playing && now - preparedAt > RENDER_TIMEOUT_MS ->
                getString(R.string.video_err_audio_only)
            preparedAt > 0 && !renderStarted && now - preparedAt > LOAD_TIMEOUT_MS ->
                getString(R.string.video_err_not_started)
            preparedAt == 0L && now - openedAt > LOAD_TIMEOUT_MS ->
                getString(R.string.video_err_timeout)
            else -> ""
        }
        if (message.isEmpty()) return true
        return handleClipFailure(message)
    }

    private fun handleClipFailure(message: String): Boolean {
        if (playlist.size > 1 && consecutiveFailures + 1 < playlist.size && !complete.isEnabled) {
            consecutiveFailures++
            Diag.warn("Video", "clip failed ($message), skipping to next ($consecutiveFailures/${playlist.size}) url=$currentUrl")
            advanceToNextClip()
            return true
        }
        fail(message)
        return false
    }

    private fun fail(message: String) {
        failure = message
        status.text = message
        complete.isEnabled = false
        try { if (::video.isInitialized) video.pause() } catch (_: Exception) { }
        Diag.warn("Video", "playback failed: $message url=$currentUrl")
    }

    private fun loadClip(index: Int, notifyAdvance: Boolean) {
        val safeIdx = index.coerceIn(0, (playlist.size - 1).coerceAtLeast(0))
        val target = playlist.getOrElse(safeIdx) { "" }
        currentIndex = safeIdx
        currentUrl = target
        if (playedIndices.size >= playlist.size) playedIndices.clear()
        playedIndices.add(safeIdx)
        preparedAt = 0L
        openedAt = SystemClock.elapsedRealtime()
        renderStarted = false
        if (notifyAdvance && target.isNotEmpty()) {
            try { DeviceRuntime.learning.advanceVideo(id, target, playOrder) } catch (_: Exception) { }
        }
        if (LocalOnlyGuard.enabled && !LocalOnlyGuard.isLocalUrl(target)) {
            fail(getString(R.string.video_err_local_only))
            return
        }
        try { video.stopPlayback() } catch (_: Exception) { }
        video.setVideoPath(target)
    }

    private fun advanceToNextClip() {
        if (playlist.size <= 1) {
            video.start()
            return
        }
        val next = VideoLessons.pickNextIndex(playlist.size, currentIndex, playOrder, playedIndices)
        if (next !in playedIndices || playedIndices.size >= playlist.size) {
            if (playedIndices.size >= playlist.size) playedIndices.clear()
        }
        loadClip(next, notifyAdvance = true)
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DeviceRuntime.ensure(this)
        openedAt = SystemClock.elapsedRealtime()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 20, 20, 20); setBackgroundColor(TvUi.background(this@EducationalVideoActivity)) }
        status = TvUi.text(this, getString(R.string.video_loading), 20f)
        root.addView(status)
        video = VideoView(this).apply {
            // 公益视频是普通媒体内容，用 USAGE_MEDIA 才能走电视的主音频输出（issue #116）。
            if (Build.VERSION.SDK_INT >= 26) {
                setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            }
            setMediaController(MediaController(this@EducationalVideoActivity))
            setOnPreparedListener { preparedAt = SystemClock.elapsedRealtime(); renderStarted = false; if (resumed) start() }
            setOnInfoListener { _, what, _ ->
                if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    if (!renderStarted) {
                        renderStarted = true
                        consecutiveFailures = 0
                        Diag.info("Video", "render start duration=${video.duration}ms clip=${currentIndex + 1}/${playlist.size} url=$currentUrl")
                    }
                    true
                } else {
                    false
                }
            }
            setOnCompletionListener {
                when {
                    // 画面正常、时长不够：有多条视频时轮换或随机切下一条，单条则继续重播
                    resumed && renderStarted && failure.isEmpty() && !complete.isEnabled -> advanceToNextClip()
                    failure.isEmpty() && !renderStarted -> handleClipFailure(getString(R.string.video_err_no_picture))
                }
            }
            setOnErrorListener { _, what, extra ->
                handleClipFailure(getString(R.string.video_err_playback, what, extra))
                true
            }
        }
        root.addView(video, LinearLayout.LayoutParams(-1, 0, 1f))
        val buttons = LinearLayout(this).apply { gravity = Gravity.CENTER }
        complete = TvUi.button(this, getString(R.string.video_btn_claim), true) {
            try { DeviceRuntime.learning.completeVideo(id); GateService.refreshNow(); finish() }
            catch (e: Exception) { status.text = e.message }
        }.apply { isEnabled = false }
        buttons.addView(complete)
        buttons.addView(TvUi.button(this, getString(R.string.common_back)) { finish() })
        root.addView(buttons)
        setContentView(root)

        val primaryUrl = intent.getStringExtra("url").orEmpty().trim()
        val extraUrls = intent.getStringArrayListExtra("urls")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        playlist = when {
            extraUrls.isNotEmpty() -> extraUrls
            primaryUrl.isNotEmpty() -> listOf(primaryUrl)
            else -> emptyList()
        }
        playOrder = intent.getStringExtra("playOrder").takeIf { it in VideoLessons.VALID_ORDERS } ?: VideoLessons.ORDER_SEQUENCE
        val startIdx = playlist.indexOf(primaryUrl).takeIf { it >= 0 } ?: 0
        if (playlist.isEmpty()) {
            fail(getString(R.string.video_task_error))
        } else {
            loadClip(startIdx, notifyAdvance = false)
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        val now = SystemClock.elapsedRealtime()
        if (::video.isInitialized && failure.isEmpty() && !complete.isEnabled) {
            if (!renderStarted) {
                if (preparedAt > 0L) preparedAt = now else openedAt = now
            }
            if (preparedAt > 0L && !video.isPlaying) {
                video.start()
            }
        }
        handler.removeCallbacks(tick)
        handler.post(tick)
    }

    override fun onPause() {
        resumed = false
        handler.removeCallbacks(tick)
        if (::video.isInitialized) video.pause()
        try { DeviceRuntime.learning.videoProgress(id, false) } catch (_: Exception) { }
        super.onPause()
    }

    override fun onDestroy() { handler.removeCallbacks(tick); if (::video.isInitialized) video.stopPlayback(); super.onDestroy() }

    private companion object {
        const val RENDER_TIMEOUT_MS = 20_000L
        const val LOAD_TIMEOUT_MS = 20_000L
    }
}
