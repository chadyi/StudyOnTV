package com.studyontv.runtime

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * 语音音频编解码与响度归一化（迁入 `:runtime` 后支持热更新）：
 * - 16 位线性 PCM WAV 解析（支持流式 WAV 哨兵长度与 WAVE_FORMAT_EXTENSIBLE）；
 * - Android 原生 `MediaExtractor` + `MediaCodec` 将云端 MP3 解码为 16 位 PCM，绕开 TCL `UniGstPlayer` 提前 EOS（#258）；
 * - 轻量 RMS 响度归一化与峰值防削波，抹平各云端语音与不同句长的音量波动。
 */
object RuntimeAudioCodec {
    class Pcm(val sampleRate: Int, val channels: Int, val bitsPerSample: Int, val data: ByteArray) {
        val frameBytes: Int get() = channels * bitsPerSample / 8
        val frames: Long get() = if (frameBytes > 0) data.size.toLong() / frameBytes else 0
    }

    const val MAX_DECODED_PCM_BYTES = 16 * 1024 * 1024
    private const val DECODE_TIMEOUT_MS = 8_000L

    private val KSDATAFORMAT_SUBTYPE_PCM = byteArrayOf(
        0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00,
        0x80.toByte(), 0x00, 0x00, 0xAA.toByte(), 0x00, 0x38, 0x9B.toByte(), 0x71
    )

    fun isWave(bytes: ByteArray): Boolean =
        bytes.size >= 12 && tag(bytes, 0) == "RIFF" && tag(bytes, 8) == "WAVE"

    fun parseWav(bytes: ByteArray): Pcm? {
        if (!isWave(bytes)) return null
        var position = 12
        var rate = 0
        var channels = 0
        var bits = 0
        var isPcmFormat = false
        while (position + 8 <= bytes.size) {
            val id = tag(bytes, position)
            val sizeUnsigned = le32(bytes, position + 4).toLong() and 0xFFFFFFFFL
            val body = position + 8
            if (id == "data") {
                if (!isPcmFormat) return null
                if (channels !in 1..2 || bits != 16 || rate <= 0) return null
                val available = (bytes.size - body).coerceAtLeast(0)
                if (available <= 0) return null
                val rawLen = if (sizeUnsigned == 0L || sizeUnsigned == 0xFFFFFFFFL || body.toLong() + sizeUnsigned > bytes.size.toLong()) {
                    available
                } else {
                    sizeUnsigned.toInt()
                }
                val frameBytes = channels * bits / 8
                val alignedLen = if (frameBytes > 0) (rawLen / frameBytes) * frameBytes else rawLen
                if (alignedLen <= 0) return null
                return Pcm(rate, channels, bits, bytes.copyOfRange(body, body + alignedLen))
            }
            if (sizeUnsigned <= 0L || body.toLong() + sizeUnsigned > bytes.size.toLong()) break
            val size = sizeUnsigned.toInt()
            if (id == "fmt " && size >= 16) {
                val format = le16(bytes, body)
                channels = le16(bytes, body + 2)
                rate = le32(bytes, body + 4)
                bits = le16(bytes, body + 14)
                isPcmFormat = when (format) {
                    1 -> true
                    0xFFFE -> size >= 40 && matchesGuid(bytes, body + 24, KSDATAFORMAT_SUBTYPE_PCM)
                    else -> false
                }
            }
            position = body + size + (size and 1)
        }
        return null
    }

    /** 校验 MediaCodec 解码出的 PCM 参数是否有效，确保异常帧或超长输出不会传入 AudioTrack。 */
    fun isValidDecodedPcm(sampleRate: Int, channels: Int, byteCount: Int): Boolean =
        sampleRate in 8_000..96_000 &&
            channels in 1..2 &&
            byteCount > 0 &&
            byteCount <= MAX_DECODED_PCM_BYTES &&
            byteCount % (channels * 2) == 0

    /**
     * 用 Android 原生 `MediaExtractor` + `MediaCodec` 将 MP3 文件解码为 16 位线性 PCM，
     * 供 `AudioTrack` 直接播放，彻底绕开 TCL `UniGstPlayer` 等厂商 `MediaPlayer` 提前 EOS（#258）。
     * 解码器不可用或异常时返回 null，由调用方平滑回落到 `MediaPlayer`。
     */
    fun decodeMp3ToPcm(mp3File: File): Pcm? {
        if (!mp3File.isFile || mp3File.length() <= 0L) return null
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(mp3File.absolutePath)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (trackIndex < 0 || trackFormat == null) return null
            val mime = trackFormat.getString(MediaFormat.KEY_MIME) ?: return null
            extractor.selectTrack(trackIndex)
            var sampleRate = if (trackFormat.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            } else 24_000
            var channels = if (trackFormat.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            } else 1
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(trackFormat, null, null, 0)
            decoder.start()

            val pcmOut = ByteArrayOutputStream(minOf((mp3File.length() * 12L).toInt().coerceAtLeast(16 * 1024), 512 * 1024))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val deadline = System.currentTimeMillis() + DECODE_TIMEOUT_MS

            while (!outputDone && System.currentTimeMillis() < deadline) {
                if (!inputDone) {
                    val inIdx = decoder.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = decoder.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val read = extractor.readSampleData(inBuf, 0)
                            if (read < 0) {
                                decoder.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                decoder.queueInputBuffer(inIdx, 0, read, pts, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIdx = decoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx >= 0 -> {
                        if (info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            val outBuf = decoder.getOutputBuffer(outIdx)
                            if (outBuf != null) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                if (pcmOut.size() + info.size > MAX_DECODED_PCM_BYTES) return null
                                val chunk = ByteArray(info.size)
                                outBuf.get(chunk)
                                pcmOut.write(chunk)
                            }
                        }
                        decoder.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = decoder.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            sampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            channels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        }
                    }
                }
            }
            if (!outputDone) return null
            val raw = pcmOut.toByteArray()
            val frameBytes = channels.coerceIn(1, 2) * 2
            val alignedLen = (raw.size / frameBytes) * frameBytes
            if (!isValidDecodedPcm(sampleRate, channels, alignedLen)) return null
            val data = if (alignedLen == raw.size) raw else raw.copyOf(alignedLen)
            Pcm(sampleRate, channels, 16, data)
        } catch (_: Throwable) {
            null
        } finally {
            try { codec?.stop() } catch (_: Throwable) { }
            try { codec?.release() } catch (_: Throwable) { }
            try { extractor.release() } catch (_: Throwable) { }
        }
    }

    fun normalizePcm(
        pcm: Pcm,
        targetRms: Double = 0.16,
        maxGain: Double = 3.5,
        peakCeiling: Double = 0.92
    ): Pcm {
        if (pcm.bitsPerSample != 16 || pcm.data.size < 2) return pcm
        val data = pcm.data
        val totalSamples = data.size / 2
        var sumSqActive = 0.0
        var activeCount = 0
        var sumSqAll = 0.0
        var peak = 0
        var i = 0
        while (i + 1 < data.size) {
            val sample = (data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xFF)
            val absVal = kotlin.math.abs(sample)
            if (absVal > peak) peak = absVal
            val d = sample.toDouble()
            val sq = d * d
            sumSqAll += sq
            if (absVal >= 256) {
                sumSqActive += sq
                activeCount++
            }
            i += 2
        }
        if (peak == 0) return pcm
        val rms = if (activeCount >= maxOf(1, totalSamples / 100)) {
            kotlin.math.sqrt(sumSqActive / activeCount)
        } else {
            kotlin.math.sqrt(sumSqAll / totalSamples)
        }
        if (rms < 64.0) return pcm
        val rawGain = (targetRms * 32767.0) / rms
        val maxSafeGain = (peakCeiling * 32767.0) / peak.toDouble()
        val gain = rawGain.coerceIn(0.25, maxGain).coerceAtMost(maxSafeGain)
        if (kotlin.math.abs(gain - 1.0) < 0.05) return pcm

        val out = ByteArray(data.size)
        i = 0
        while (i + 1 < data.size) {
            val sample = (data[i + 1].toInt() shl 8) or (data[i].toInt() and 0xFF)
            val scaled = kotlin.math.round(sample * gain).toInt().coerceIn(-32768, 32767)
            out[i] = (scaled and 0xFF).toByte()
            out[i + 1] = ((scaled shr 8) and 0xFF).toByte()
            i += 2
        }
        return Pcm(pcm.sampleRate, pcm.channels, pcm.bitsPerSample, out)
    }

    private fun matchesGuid(bytes: ByteArray, offset: Int, expected: ByteArray): Boolean {
        if (offset < 0 || offset + expected.size > bytes.size) return false
        for (i in expected.indices) {
            if (bytes[offset + i] != expected[i]) return false
        }
        return true
    }

    private fun tag(bytes: ByteArray, offset: Int): String =
        if (offset + 4 > bytes.size) "" else String(bytes, offset, 4, Charsets.US_ASCII)

    private fun le16(bytes: ByteArray, offset: Int): Int =
        if (offset + 2 > bytes.size) 0 else (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun le32(bytes: ByteArray, offset: Int): Int {
        if (offset + 4 > bytes.size) return 0
        return (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or ((bytes[offset + 3].toInt() and 0xFF) shl 24)
    }
}
