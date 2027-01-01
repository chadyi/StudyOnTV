package com.studyontv.tv

import com.studyontv.runtime.RuntimeCloudSpeech
import java.io.File
import java.net.HttpURLConnection

/** 云端语音供应商与磁盘缓存薄壳，核心实现由 `:runtime` 的 [RuntimeCloudSpeech] 承载。 */
internal object CloudSpeechProviders {
    fun clearCaches() = RuntimeCloudSpeech.clearCaches()
    fun requireCloudHttpAllowed(what: String, localOnly: Boolean = LocalOnlyGuard.enabled) =
        RuntimeCloudSpeech.requireCloudHttpAllowed(what, localOnly)
    fun openCloudConnection(url: String, what: String, localOnly: Boolean = LocalOnlyGuard.enabled): HttpURLConnection =
        RuntimeCloudSpeech.openCloudConnection(url, what, localOnly)
    fun formatDeepSeekError(what: String, code: Int, rawDetail: String?): String =
        RuntimeCloudSpeech.formatDeepSeekError(what, code, rawDetail)
    fun transcribe(key: String, wav: ByteArray): String =
        RuntimeCloudSpeech.transcribe(key, wav, LocalOnlyGuard.enabled)
    fun isValidCachedAudio(mode: String, bytes: ByteArray): Boolean =
        RuntimeCloudSpeech.isValidCachedAudio(mode, bytes)
    fun readDiskCacheFromDir(dir: File, mode: String, cacheKey: String): ByteArray? =
        RuntimeCloudSpeech.readDiskCacheFromDir(dir, mode, cacheKey)
    fun writeDiskCacheToDir(dir: File, cacheKey: String, bytes: ByteArray) =
        RuntimeCloudSpeech.writeDiskCacheToDir(dir, cacheKey, bytes)
    fun synthWithCacheCore(cacheDir: File, mode: String, cacheKey: String, synthesize: () -> ByteArray): ByteArray =
        RuntimeCloudSpeech.synthWithCacheCore(cacheDir, mode, cacheKey, synthesize)
}
