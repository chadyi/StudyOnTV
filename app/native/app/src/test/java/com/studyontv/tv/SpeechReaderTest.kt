package com.studyontv.tv

import android.media.AudioAttributes
import android.media.AudioTrack
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechReaderTest {
    @Test
    fun cloudSuccessUpdatesStatusAndStaleFailureDoesNotPolluteIt() {
        val req1 = SpeechReader.bumpGeneration()
        val req2 = SpeechReader.bumpGeneration()
        val started = System.currentTimeMillis()

        // Newer request starts cloud playback successfully.
        SpeechReader.notify(true, "deepseek", "ok", "zh-CN", "zh-CN", false, "", req2)
        val afterSuccess = SpeechReader.status()
        assertTrue(afterSuccess.getBoolean("ok"))
        assertEquals("deepseek", afterSuccess.getString("mode"))
        assertEquals("ok", afterSuccess.getString("reason"))
        assertTrue(afterSuccess.getLong("at") >= started)

        // Cancelled earlier request fails asynchronously: must not overwrite newer status.
        SpeechReader.notify(false, "edge", "cloud-unavailable", "zh-CN", "", true, "云端朗读失败：timeout", req1)
        val afterStaleFail = SpeechReader.status()
        assertTrue(afterStaleFail.getBoolean("ok"))
        assertEquals("deepseek", afterStaleFail.getString("mode"))
        assertEquals("ok", afterStaleFail.getString("reason"))
    }

    @Test
    fun validatePcmBufferSizeRejectsErrorCodesAndFloorsValidSize() {
        assertEquals(16 * 1024, SpeechReader.validatePcmBufferSize(4096))
        assertEquals(32 * 1024, SpeechReader.validatePcmBufferSize(32 * 1024))
    }

    @Test(expected = IllegalArgumentException::class)
    fun validatePcmBufferSizeRejectsNegativeErrorCode() {
        SpeechReader.validatePcmBufferSize(AudioTrack.ERROR_BAD_VALUE)
    }

    @Test
    fun validateAudioTrackStateAcceptsInitialized() {
        SpeechReader.validateAudioTrackState(AudioTrack.STATE_INITIALIZED)
    }

    @Test(expected = IllegalStateException::class)
    fun validateAudioTrackStateRejectsUninitialized() {
        SpeechReader.validateAudioTrackState(AudioTrack.STATE_UNINITIALIZED)
    }

    @Test
    fun validatePcmWriteDistinguishesInterruptFromHardwareError() {
        assertEquals(2048, SpeechReader.validatePcmWrite(2048, isCurrent = true))
        // Cancelled / interrupted write returns 0 cleanly without throwing.
        assertEquals(0, SpeechReader.validatePcmWrite(AudioTrack.ERROR_DEAD_OBJECT, isCurrent = false))
        assertEquals(0, SpeechReader.validatePcmWrite(0, isCurrent = false))
    }

    @Test(expected = IllegalStateException::class)
    fun validatePcmWriteThrowsOnActiveNegativeError() {
        SpeechReader.validatePcmWrite(AudioTrack.ERROR_DEAD_OBJECT, isCurrent = true)
    }

    @Test
    fun resolveRecognizeKeyBlocksInLocalOnlyAndReusesGradingKeyOtherwise() {
        val speechAuto = """{"recognizeMode":"auto"}"""
        val speechOwn = """{"recognizeMode":"deepseek","deepseekKey":"sk-speech-own"}"""
        val speechSystem = """{"recognizeMode":"system","deepseekKey":"sk-speech-own"}"""
        val gradingDeepseek = """{"provider":"deepseek","endpoint":"https://api.deepseek.com/v1","apiKey":"sk-grading-reused"}"""

        // EU Local-Only must always return empty string.
        assertEquals("", SpeechReader.resolveRecognizeKey(true, speechOwn) { gradingDeepseek })
        assertEquals("", SpeechReader.resolveRecognizeKey(true, speechAuto) { gradingDeepseek })

        // System mode returns empty string.
        assertEquals("", SpeechReader.resolveRecognizeKey(false, speechSystem) { gradingDeepseek })

        // Own key takes precedence.
        assertEquals("sk-speech-own", SpeechReader.resolveRecognizeKey(false, speechOwn) { gradingDeepseek })

        // Reuses grading key from supplied provider when own key is empty.
        assertEquals("sk-grading-reused", SpeechReader.resolveRecognizeKey(false, speechAuto) { gradingDeepseek })

        // Does not reuse non-DeepSeek provider key.
        val gradingOther = """{"provider":"openai","endpoint":"https://api.openai.com/v1","apiKey":"sk-openai"}"""
        assertEquals("", SpeechReader.resolveRecognizeKey(false, speechAuto) { gradingOther })
    }

    @Test
    fun cloudChunksAndSafeTruncateNeverSplitSurrogatePairs() {
        // Place emoji (2 UTF-16 code units) straddling index 149..150 (150-char boundary)
        val text = "a".repeat(149) + "📐" + "b".repeat(20)
        val chunks = SpeechReader.cloudChunks(text, "edge")
        assertEquals(2, chunks.size)
        assertEquals(text, chunks.joinToString(""))
        assertFalse(Character.isHighSurrogate(chunks[0].last()))
        assertFalse(Character.isLowSurrogate(chunks[1].first()))

        val truncated = SpeechReader.safeTruncate("a".repeat(9) + "📐", 10)
        assertEquals("a".repeat(9), truncated)
    }

    @Test
    fun invalidCloudResponseIsNeverCachedAndCorruptedDiskCacheSelfHeals() {
        val dir = java.nio.file.Files.createTempDirectory("sotv-tts-cache-test").toFile()
        try {
            val cacheKey = "test-deepseek-key-${System.nanoTime()}"
            val badJson = """{"error":{"message":"rate limit exceeded on gateway 200 wrapper"}}""".toByteArray(Charsets.UTF_8)
            val validWav = VoiceCapture.wav(ByteArray(320) { 1 })

            // 1. Bad HTTP-200 JSON must fail validation and NOT be cached.
            var failed = false
            try {
                SpeechReader.synthWithCacheCore(dir, "deepseek", cacheKey) { badJson }
            } catch (_: IllegalStateException) {
                failed = true
            }
            assertTrue(failed)
            assertEquals(0, dir.listFiles()?.size ?: 0)

            // 2. Subsequent valid WAV succeeds and writes atomically (no leftover .tmp files).
            val ok = SpeechReader.synthWithCacheCore(dir, "deepseek", cacheKey) { validWav }
            assertEquals(validWav.size, ok.size)
            val files = dir.listFiles().orEmpty()
            assertEquals(1, files.size)
            assertTrue(files[0].name.endsWith(".bin"))

            // 3. Corrupt disk file (0 bytes) -> readDiskCacheFromDir deletes it and returns null.
            files[0].writeBytes(ByteArray(0))
            assertEquals(null, SpeechReader.readDiskCacheFromDir(dir, "deepseek", cacheKey))
            assertFalse(files[0].exists())

            // 4. MP3 validation rejects JSON/HTML and accepts valid MPEG frame sync.
            assertFalse(SpeechReader.isValidCachedAudio("edge", badJson + ByteArray(200) { ' '.code.toByte() }))
            val fakeMp3 = ByteArray(256).apply { this[0] = 0xFF.toByte(); this[1] = 0xF3.toByte() }
            assertTrue(SpeechReader.isValidCachedAudio("edge", fakeMp3))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test(expected = IllegalStateException::class)
    fun requireCloudHttpAllowedBlocksInLocalOnlyMode() {
        SpeechReader.requireCloudHttpAllowed("语音合成", localOnly = true)
    }

    @Test
    fun openCloudConnectionDisablesRedirectsAndEnforcesLocalOnly() {
        val conn = SpeechReader.openCloudConnection("https://example.invalid/tts", "语音合成", localOnly = false)
        try {
            assertFalse(conn.instanceFollowRedirects)
        } finally {
            conn.disconnect()
        }

        var blocked = false
        try {
            SpeechReader.openCloudConnection("https://example.invalid/tts", "语音合成", localOnly = true)
        } catch (_: IllegalStateException) {
            blocked = true
        }
        assertTrue(blocked)
    }

    @Test
    fun applySpeechKeyMutationsClearsBeforeApplyingNewKeys() {
        val next = org.json.JSONObject()
            .put("azureKey", "old-azure")
            .put("aliyunSecret", "old-aliyun")
            .put("deepseekKey", "old-ds")

        // clearKeys=true + new deepseekKey: clears old keys first, keeps newly submitted deepseekKey.
        SpeechReader.applySpeechKeyMutations(
            next,
            org.json.JSONObject().put("clearKeys", true).put("deepseekKey", "  sk-new-ds  ")
        )
        assertFalse(next.has("azureKey"))
        assertFalse(next.has("aliyunSecret"))
        assertEquals("sk-new-ds", next.optString("deepseekKey"))

        // clearKeys=true alone: removes all keys.
        SpeechReader.applySpeechKeyMutations(next, org.json.JSONObject().put("clearKeys", true))
        assertFalse(next.has("deepseekKey"))
    }

    @Test
    fun resolveAudioUsageRoutesAroundMutedMusicStreamOnlyWhenMediaPauseMutedIt() {
        // Music stream NOT muted: always keep USAGE_MEDIA (preserves Huawei/TCL HDMI speaker routing).
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            SpeechAudioPlayer.resolveAudioUsage(
                musicMuted = false,
                sdkInt = 31,
                accessibilityAudible = true,
                alarmAudible = true,
                notificationAudible = true
            )
        )

        // Music muted on API 26+ with audible accessibility stream -> USAGE_ASSISTANCE_ACCESSIBILITY (#196).
        assertEquals(
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
            SpeechAudioPlayer.resolveAudioUsage(
                musicMuted = true,
                sdkInt = 26,
                accessibilityAudible = true,
                alarmAudible = true,
                notificationAudible = true
            )
        )

        // Music muted on API 25 (no STREAM_ACCESSIBILITY) -> falls back to USAGE_ALARM.
        assertEquals(
            AudioAttributes.USAGE_ALARM,
            SpeechAudioPlayer.resolveAudioUsage(
                musicMuted = true,
                sdkInt = 25,
                accessibilityAudible = true,
                alarmAudible = true,
                notificationAudible = true
            )
        )

        // Accessibility muted/zero -> USAGE_ALARM; alarm also muted -> USAGE_NOTIFICATION; none audible -> USAGE_MEDIA.
        assertEquals(
            AudioAttributes.USAGE_ALARM,
            SpeechAudioPlayer.resolveAudioUsage(true, 31, false, true, true)
        )
        assertEquals(
            AudioAttributes.USAGE_NOTIFICATION,
            SpeechAudioPlayer.resolveAudioUsage(true, 31, false, false, true)
        )
        assertEquals(
            AudioAttributes.USAGE_MEDIA,
            SpeechAudioPlayer.resolveAudioUsage(true, 31, false, false, false)
        )

        // 海信 VIDAA 避开 STREAM_ACCESSIBILITY，优先切闹钟/通知流，两者均不可听时再兜底回无障碍流（#209）
        assertEquals(
            AudioAttributes.USAGE_ALARM,
            SpeechAudioPlayer.resolveAudioUsage(
                musicMuted = true,
                sdkInt = 29,
                accessibilityAudible = true,
                alarmAudible = true,
                notificationAudible = true,
                avoidAccessibilityStream = true
            )
        )
        assertEquals(
            AudioAttributes.USAGE_NOTIFICATION,
            SpeechAudioPlayer.resolveAudioUsage(
                musicMuted = true,
                sdkInt = 29,
                accessibilityAudible = true,
                alarmAudible = false,
                notificationAudible = true,
                avoidAccessibilityStream = true
            )
        )
        assertEquals(
            AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY,
            SpeechAudioPlayer.resolveAudioUsage(
                musicMuted = true,
                sdkInt = 29,
                accessibilityAudible = true,
                alarmAudible = false,
                notificationAudible = false,
                avoidAccessibilityStream = true
            )
        )
    }

    @Test
    fun computeFallbackGainUsesPerceptualCurveAndAudibleFloor() {
        // 正常走媒体流不额外衰减
        assertEquals(1f, SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_MEDIA, 0.3f, 1f), 0.001f)
        // #247：电视客厅常见音量（如 33%）按平方根感知曲线衰减，既不震耳又清晰可闻
        assertEquals(kotlin.math.sqrt(0.33).toFloat(), SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_ALARM, 0.33f, 1f), 0.002f)
        // 备用流本身比原媒体流更轻时封顶 1.0，不放大失真
        assertEquals(1f, SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_ALARM, 0.8f, 0.4f), 0.001f)
        // 低档位客厅音量（如 15/100）保底 0.45，避免被压成听不见
        assertEquals(0.45f, SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_ALARM, 0.15f, 1f), 0.001f)
        assertEquals(0.45f, SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_ALARM, 0.02f, 1f), 0.001f)
        // 缺少有效读数时回退 1.0
        assertEquals(1f, SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_ALARM, null, 1f), 0.001f)
        assertEquals(1f, SpeechAudioPlayer.computeFallbackGain(AudioAttributes.USAGE_ALARM, 0.5f, 0f), 0.001f)
    }

    @Test
    fun runtimeAudioTrackReuseInitTimeoutMp3GuardrailsAndRemoteKeyInvariants() {
        // #247：同规格 AudioTrack 复用，采样率/声道/路由变化或未初始化时必须重建
        val s1 = com.studyontv.runtime.RuntimeSpeechAudioPlayer.TrackSpec(24000, android.media.AudioFormat.CHANNEL_OUT_MONO, AudioAttributes.USAGE_MEDIA)
        val s2 = com.studyontv.runtime.RuntimeSpeechAudioPlayer.TrackSpec(16000, android.media.AudioFormat.CHANNEL_OUT_MONO, AudioAttributes.USAGE_MEDIA)
        val s3 = com.studyontv.runtime.RuntimeSpeechAudioPlayer.TrackSpec(24000, android.media.AudioFormat.CHANNEL_OUT_MONO, AudioAttributes.USAGE_ALARM)
        assertTrue(com.studyontv.runtime.RuntimeSpeechAudioPlayer.canReuseTrack(s1, s1, initialized = true))
        assertFalse(com.studyontv.runtime.RuntimeSpeechAudioPlayer.canReuseTrack(s1, s1, initialized = false))
        assertFalse(com.studyontv.runtime.RuntimeSpeechAudioPlayer.canReuseTrack(s1, s2, initialized = true))
        assertFalse(com.studyontv.runtime.RuntimeSpeechAudioPlayer.canReuseTrack(s1, s3, initialized = true))
        assertFalse(com.studyontv.runtime.RuntimeSpeechAudioPlayer.canReuseTrack(null, s1, initialized = true))

        // #258：MP3 解码 PCM 输出校验（合法帧对齐放行，异常采样率/非对齐/超上限拦截）
        assertTrue(com.studyontv.runtime.RuntimeAudioCodec.isValidDecodedPcm(24000, 1, 4800))
        assertTrue(com.studyontv.runtime.RuntimeAudioCodec.isValidDecodedPcm(16000, 2, 6400))
        assertFalse(com.studyontv.runtime.RuntimeAudioCodec.isValidDecodedPcm(0, 1, 4800))
        assertFalse(com.studyontv.runtime.RuntimeAudioCodec.isValidDecodedPcm(24000, 3, 4800))
        assertFalse(com.studyontv.runtime.RuntimeAudioCodec.isValidDecodedPcm(24000, 1, 4801))
        assertFalse(com.studyontv.runtime.RuntimeAudioCodec.isValidDecodedPcm(24000, 1, com.studyontv.runtime.RuntimeAudioCodec.MAX_DECODED_PCM_BYTES + 2))

        // 讯飞 3.0 等冷启 onInit 超时看门狗：首次重建，二次报失败，已就绪或旧代际忽略
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.REBUILD,
            com.studyontv.runtime.RuntimeSpeechEngine.evaluateInitTimeout(requestGen = 3, currentGen = 3, ready = false, alreadyRetried = false)
        )
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.FAIL,
            com.studyontv.runtime.RuntimeSpeechEngine.evaluateInitTimeout(requestGen = 3, currentGen = 3, ready = false, alreadyRetried = true)
        )
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.IGNORE,
            com.studyontv.runtime.RuntimeSpeechEngine.evaluateInitTimeout(requestGen = 3, currentGen = 3, ready = true, alreadyRetried = false)
        )
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.IGNORE,
            com.studyontv.runtime.RuntimeSpeechEngine.evaluateInitTimeout(requestGen = 2, currentGen = 3, ready = false, alreadyRetried = false)
        )

        // Edge TLS 重置与超时应视为可重试瞬时网络错误
        assertTrue(com.studyontv.runtime.RuntimeEdgeTts.isTransientNetworkError(javax.net.ssl.SSLException("Connection reset by peer")))
        assertTrue(com.studyontv.runtime.RuntimeEdgeTts.isTransientNetworkError(java.net.SocketTimeoutException("Read timed out")))
        assertFalse(com.studyontv.runtime.RuntimeEdgeTts.isTransientNetworkError(IllegalArgumentException("bad")))

        // EU 仅本地音频 URL 守卫与遥控器重播键映射
        assertTrue(com.studyontv.runtime.RuntimeSpeechEngine.isLocalAudioUrl("http://192.168.1.10:8099/api/media/a.mp3"))
        assertTrue(com.studyontv.runtime.RuntimeSpeechEngine.isLocalAudioUrl("http://127.0.0.1:8099/api/media/a.mp3"))
        assertFalse(com.studyontv.runtime.RuntimeSpeechEngine.isLocalAudioUrl("https://cdn.example.com/a.mp3"))
        assertEquals("replay()", com.studyontv.runtime.RuntimeSpeechEngine.mapRemoteKeyJs(android.view.KeyEvent.KEYCODE_MENU))
        assertEquals("replay()", com.studyontv.runtime.RuntimeSpeechEngine.mapRemoteKeyJs(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals("stopSpeech()", com.studyontv.runtime.RuntimeSpeechEngine.mapRemoteKeyJs(android.view.KeyEvent.KEYCODE_MEDIA_STOP))
        assertEquals("", com.studyontv.runtime.RuntimeSpeechEngine.mapRemoteKeyJs(android.view.KeyEvent.KEYCODE_POWER))
    }

    @Test
    fun resolveChildReadingPrefsInheritsLegacyAndAllowsIndependentOverride() {
        val legacyOn = JSONObject().put("autoRead", true).put("readScope", "questionOptions")
        // 老版本升级后孩子尚未单独存过朗读字段：无缝继承历史配置
        assertEquals(true to "questionOptions", SpeechSettings.resolveChildReadingPrefs(JSONObject(), legacyOn))

        // 孩子2（高年级）显式关闭自动朗读并只读题干：覆盖旧版共享值，不影响孩子1
        val child2 = JSONObject().put("autoRead", false).put("readScope", "question")
        assertEquals(false to "question", SpeechSettings.resolveChildReadingPrefs(child2, legacyOn))

        // 孩子1（低年级）只覆写了 autoRead，readScope 仍兼容兜底；非法 readScope 自动回退 question
        val badLegacy = JSONObject().put("autoRead", false).put("readScope", "invalid_scope")
        assertEquals(false to "question", SpeechSettings.resolveChildReadingPrefs(JSONObject(), badLegacy))
    }

    @Test
    fun extractChildReadingPatchValidatesScopeAndPreservesOmittedFields() {
        // 只改 TTS 密钥/模式不传 autoRead/readScope 时，不能误清当前孩子的朗读偏好
        val keyOnly = SpeechSettings.extractChildReadingPatch(JSONObject().put("mode", "edge"))
        assertEquals(0, keyOnly.length())

        val valid = SpeechSettings.extractChildReadingPatch(
            JSONObject().put("autoRead", true).put("readScope", "questionOptionsAnswer")
        )
        assertTrue(valid.getBoolean("autoRead"))
        assertEquals("questionOptionsAnswer", valid.getString("readScope"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun extractChildReadingPatchRejectsUnknownReadScope() {
        SpeechSettings.extractChildReadingPatch(JSONObject().put("readScope", "all"))
    }

    @Test
    fun shouldRebuildOnStartTimeoutOnlyTriggersOnceForActiveUnstartedGeneration() {
        assertEquals(4500L, SpeechReader.START_TIMEOUT_MS)
        assertTrue(SpeechReader.shouldRebuildOnStartTimeout(requestGen = 5, currentGen = 5, started = false, alreadyRetried = false, engineSpeaking = false))
        // 引擎本身已在播报（部分电视 TTS 不回调 onStart 但 isSpeaking=true）时绝不误杀重建或清零 speaking
        assertFalse(SpeechReader.shouldRebuildOnStartTimeout(requestGen = 5, currentGen = 5, started = false, alreadyRetried = false, engineSpeaking = true))
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.IGNORE,
            SpeechReader.evaluateStartTimeout(requestGen = 5, currentGen = 5, started = false, alreadyRetried = false, engineSpeaking = true)
        )
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.IGNORE,
            SpeechReader.evaluateStartTimeout(requestGen = 5, currentGen = 5, started = false, alreadyRetried = true, engineSpeaking = true)
        )
        // 已开始播放（收到 onStart/onDone）后不再触发重建
        assertFalse(SpeechReader.shouldRebuildOnStartTimeout(requestGen = 5, currentGen = 5, started = true, alreadyRetried = false))
        // 已经重建重试过一次且仍未在播报时进入 FAIL，不再死循环重建
        assertFalse(SpeechReader.shouldRebuildOnStartTimeout(requestGen = 5, currentGen = 5, started = false, alreadyRetried = true))
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.FAIL,
            SpeechReader.evaluateStartTimeout(requestGen = 5, currentGen = 5, started = false, alreadyRetried = true, engineSpeaking = false)
        )
        // 过期的旧请求代际不能误重建当前朗读引擎
        assertFalse(SpeechReader.shouldRebuildOnStartTimeout(requestGen = 4, currentGen = 5, started = false, alreadyRetried = false))
        assertEquals(
            com.studyontv.runtime.RuntimeSpeechEngine.StartTimeoutAction.IGNORE,
            SpeechReader.evaluateStartTimeout(requestGen = 4, currentGen = 5, started = false, alreadyRetried = true, engineSpeaking = false)
        )
    }
}
