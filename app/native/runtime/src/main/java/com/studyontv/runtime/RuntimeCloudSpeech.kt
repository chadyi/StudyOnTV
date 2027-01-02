package com.studyontv.runtime

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 云端语音合成（DeepSeek / Edge / Azure / 阿里云）、DeepSeek 语音识别、音频缓存与语音配置校验（迁入 `:runtime` 后支持热更新）。
 * 所有公网访问严格经 `localOnly` 守卫拦截，EU 仅本地隐私版绝不外联。
 */
object RuntimeCloudSpeech {
    val LANGUAGES = listOf("", "zh-CN", "zh-HK", "zh-TW", "en-US", "en-GB")
    val DEEPSEEK_VOICES = listOf("stella", "tide")
    val RECOGNIZE_MODES = listOf("system", "deepseek", "auto")
    val READ_SCOPES = listOf("question", "questionOptions", "questionOptionsAnswer")
    val MODES = listOf("auto", "system", "edge", "deepseek", "azure", "aliyun")
    private val OVERRIDES get() = LANGUAGES + listOf("system")

    private val synthCache = object : LinkedHashMap<String, ByteArray>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean = size > 6
    }
    private val tokenLock = Any()
    @Volatile private var token = ""
    @Volatile private var tokenExpires = 0L
    @Volatile private var tokenKey = ""
    private val diskLock = Any()

    private fun isLocalOnly(): Boolean = RuntimeOsController.currentKernel()?.env?.localOnly == true

    fun clearCaches() {
        synchronized(tokenLock) { token = ""; tokenExpires = 0L; tokenKey = "" }
        synchronized(synthCache) { synthCache.clear() }
    }

    fun requireCloudHttpAllowed(what: String, localOnly: Boolean = isLocalOnly()) {
        if (localOnly) throw IllegalStateException("仅本地隐私版（EU Local-Only）已禁用云端$what")
    }

    fun openCloudConnection(url: String, what: String, localOnly: Boolean = isLocalOnly()): HttpURLConnection {
        requireCloudHttpAllowed(what, localOnly)
        return (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
        }
    }

    fun resolveChildReadingPrefs(childConfig: JSONObject, legacySpeech: JSONObject): Pair<Boolean, String> {
        val autoRead = if (childConfig.has("autoRead")) childConfig.optBoolean("autoRead", false)
        else legacySpeech.optBoolean("autoRead", false)
        val rawScope = if (childConfig.has("readScope")) childConfig.optString("readScope")
        else legacySpeech.optString("readScope")
        val readScope = rawScope.takeIf { it in READ_SCOPES } ?: "question"
        return autoRead to readScope
    }

    fun extractChildReadingPatch(input: JSONObject): JSONObject {
        val patch = JSONObject()
        if (input.has("autoRead")) patch.put("autoRead", input.optBoolean("autoRead"))
        if (input.has("readScope")) {
            val scope = input.optString("readScope", "question")
            require(scope in READ_SCOPES) { "未知朗读内容" }
            patch.put("readScope", scope)
        }
        return patch
    }

    fun applySpeechKeyMutations(next: JSONObject, input: JSONObject) {
        if (input.optBoolean("clearKeys")) {
            next.remove("azureKey")
            next.remove("aliyunSecret")
            next.remove("deepseekKey")
        }
        for (key in listOf("azureKey", "aliyunSecret", "deepseekKey")) {
            if (input.has(key) && input.optString(key).isNotBlank()) {
                val raw = input.getString(key)
                require(raw.length <= 500)
                next.put(key, raw.trim())
            }
        }
    }

    fun resolveDeepseekKey(config: JSONObject, gradingJsonProvider: () -> String): String {
        val own = config.optString("deepseekKey").trim()
        if (own.isNotEmpty()) return own
        if (!config.optBoolean("reuseGradingKey", true)) return ""
        return try {
            val grading = JSONObject(gradingJsonProvider())
            val provider = grading.optString("provider", "deepseek").trim()
            val endpoint = grading.optString("endpoint", "https://api.deepseek.com/v1").trim()
            if (provider == "deepseek" || endpoint.contains("api.deepseek.com", ignoreCase = true)) {
                grading.optString("apiKey").trim()
            } else ""
        } catch (_: Exception) { "" }
    }

    fun resolveRecognizeKey(localOnly: Boolean, speechJson: String, gradingJsonProvider: () -> String): String {
        if (localOnly) return ""
        val config = try { JSONObject(speechJson) } catch (_: Exception) { JSONObject() }
        return if (config.optString("recognizeMode", "system") == "system") "" else resolveDeepseekKey(config, gradingJsonProvider)
    }

    fun formatPublicSettings(speechRaw: JSONObject, childConfig: JSONObject, gradingJson: String): JSONObject {
        val raw = JSONObject(speechRaw.toString())
        val (autoRead, readScope) = resolveChildReadingPrefs(childConfig, raw)
        val ownDeepseek = raw.optString("deepseekKey").trim()
        val effectiveDeepseek = resolveDeepseekKey(raw) { gradingJson }
        return raw.apply {
            if (!has("mode")) put("mode", "auto")
            if (!has("readLanguage")) put("readLanguage", "")
            if (!has("edgeVoice")) put("edgeVoice", "")
            if (!has("speechRate")) put("speechRate", 1.0)
            if (!has("deepseekVoice")) put("deepseekVoice", "stella")
            if (!has("recognizeMode")) put("recognizeMode", "system")
            put("autoRead", autoRead)
            put("readScope", readScope)
            for (key in listOf("azureKey", "aliyunSecret", "deepseekKey")) {
                put(key + "Set", optString(key).isNotEmpty())
                remove(key)
            }
            put("deepseekInherited", ownDeepseek.isEmpty() && effectiveDeepseek.isNotEmpty())
            put("deepseekReady", effectiveDeepseek.isNotEmpty())
        }
    }

    /** 校验并构造待落盘的新语音配置、孩子朗读补丁及同步后的模型配置。 */
    data class ValidatedSpeechSave(
        val nextSpeech: JSONObject,
        val childPatch: JSONObject,
        val syncedGrading: JSONObject?
    )

    fun prepareSave(currentSpeech: JSONObject, currentGrading: JSONObject, input: JSONObject): ValidatedSpeechSave {
        val next = JSONObject(currentSpeech.toString())
        val mode = if (input.has("mode")) input.optString("mode", "system") else currentSpeech.optString("mode", "auto").ifBlank { "auto" }
        require(mode in MODES) { "未知朗读通路" }
        val childPatch = extractChildReadingPatch(input)
        next.put("mode", mode)
        if (input.has("recognizeMode")) {
            val recognize = input.optString("recognizeMode", "system")
            require(recognize in RECOGNIZE_MODES) { "未知语音识别通路" }
            next.put("recognizeMode", recognize)
        }
        if (input.has("deepseekVoice")) {
            val voice = input.optString("deepseekVoice").trim().ifEmpty { "stella" }
            require(voice in DEEPSEEK_VOICES) { "不支持的 DeepSeek 音色" }
            next.put("deepseekVoice", voice)
        }
        if (input.has("readLanguage")) {
            val readLanguage = input.optString("readLanguage").trim()
            require(readLanguage in OVERRIDES) { "不支持的朗读语言" }
            next.put("readLanguage", readLanguage)
        }
        if (input.has("edgeVoice")) {
            val edgeVoice = input.optString("edgeVoice").trim()
            require(edgeVoice.isEmpty() || edgeVoice in RuntimeEdgeTts.VOICES) { "不支持的 Edge 音色" }
            next.put("edgeVoice", edgeVoice)
        }
        if (input.has("speechRate")) {
            val rate = input.optDouble("speechRate", 1.0)
            require(rate.isFinite() && rate in 0.6..1.5) { "朗读语速需在 0.6 到 1.5 之间" }
            next.put("speechRate", rate)
        }
        for (key in listOf("azureRegion", "azureVoice", "aliyunAppKey", "aliyunAccessKeyId", "aliyunVoice")) {
            if (input.has(key)) {
                require(input.getString(key).length <= 200)
                next.put(key, input.getString(key).trim())
            }
        }
        require(next.optString("azureRegion").matches(Regex("[a-z0-9-]*"))) { "Azure 区域格式错误" }
        applySpeechKeyMutations(next, input)
        var syncedGrading: JSONObject? = null
        val newDeepseekKey = input.optString("deepseekKey").trim()
        if (newDeepseekKey.isNotEmpty()) {
            val g = JSONObject(currentGrading.toString())
            val provider = g.optString("provider", "deepseek")
            if (provider == "deepseek" && g.optString("apiKey").trim().isEmpty()) {
                g.put("provider", "deepseek").put("apiKey", newDeepseekKey)
                syncedGrading = g
            }
        }
        return ValidatedSpeechSave(next, childPatch, syncedGrading)
    }

    fun formatDeepSeekError(what: String, code: Int, rawDetail: String?): String {
        val parsed = try {
            val j = JSONObject(rawDetail.orEmpty())
            j.optJSONObject("error")?.optString("message").orEmpty()
                .ifBlank { j.optString("message").orEmpty() }
                .ifBlank { j.optString("error").orEmpty() }
        } catch (_: Exception) { rawDetail.orEmpty().trim() }
        val lower = parsed.lowercase(Locale.US)
        val friendly = when {
            code == 402 || lower.contains("insufficient balance") || lower.contains("insufficient_quota") || lower.contains("quota") ->
                "DeepSeek 账户余额不足，请先到 DeepSeek 开放平台充值"
            code == 401 || code == 403 || lower.contains("invalid_api_key") || lower.contains("authentication") ->
                "DeepSeek API Key 无效或无权限（需使用 DeepSeek 官方 Key）"
            code == 404 ->
                "当前接口不支持 DeepSeek $what（需使用官方 API Key，不支持第三方中转站）"
            code == 413 ->
                "内容过长，超出 DeepSeek $what 单次限制"
            code == 429 || lower.contains("rate limit") || lower.contains("too many requests") ->
                "DeepSeek 请求过于频繁，请稍后再试"
            code in listOf(500, 502, 503, 504) || lower.contains("overloaded") || lower.contains("unavailable") ->
                "DeepSeek 服务暂时繁忙，请稍后再试"
            else -> null
        }
        if (friendly != null) return friendly
        val extra = parsed.take(120).let { if (it.isNotEmpty()) "：$it" else "" }
        return "DeepSeek $what 失败（HTTP $code）$extra"
    }

    fun transcribe(key: String, wav: ByteArray, localOnly: Boolean = isLocalOnly()): String {
        requireCloudHttpAllowed("语音识别", localOnly)
        require(key.isNotEmpty()) { "还没填 DeepSeek API Key" }
        require(wav.size > 44) { "没有录到声音" }
        require(wav.size <= 8 * 1024 * 1024) { "录音太长，请分段说" }
        val boundary = "----sotv" + UUID.randomUUID().toString().replace("-", "")
        val head = ("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"answer.wav\"\r\n" +
            "Content-Type: audio/wav\r\n\r\n").toByteArray(Charsets.UTF_8)
        val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
        val connection = openCloudConnection("https://api.deepseek.com/v1/tools/asr", "语音识别", localOnly)
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 60000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            connection.setFixedLengthStreamingMode(head.size + wav.size + tail.size)
            connection.outputStream.use { it.write(head); it.write(wav); it.write(tail) }
            val code = connection.responseCode
            val body = try {
                (if (code in 200..299) connection.inputStream else connection.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) }.orEmpty()
            } catch (_: Exception) { "" }
            if (code !in 200..299) throw IllegalStateException(formatDeepSeekError("语音识别", code, body))
            return JSONObject(body).optString("text").trim().also { require(it.isNotEmpty()) { "没有听清，请再说一遍" } }
        } finally { connection.disconnect() }
    }

    fun isValidCachedAudio(mode: String, bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        return when (mode) {
            "deepseek" -> bytes.size > 44 && RuntimeAudioCodec.isWave(bytes)
            else -> {
                if (bytes.size <= 128) return false
                val head = firstNonWhitespaceByte(bytes) ?: return false
                if (head == '{'.code || head == '<'.code || head == '['.code) return false
                hasMp3Signature(bytes)
            }
        }
    }

    private fun firstNonWhitespaceByte(bytes: ByteArray): Int? {
        val limit = minOf(bytes.size, 64)
        for (i in 0 until limit) {
            val b = bytes[i].toInt() and 0xFF
            if (b != ' '.code && b != '\t'.code && b != '\r'.code && b != '\n'.code) return b
        }
        return null
    }

    private fun hasMp3Signature(bytes: ByteArray): Boolean {
        if (bytes.size >= 3 && bytes[0] == 'I'.code.toByte() && bytes[1] == 'D'.code.toByte() && bytes[2] == '3'.code.toByte()) {
            return true
        }
        val scanLimit = minOf(bytes.size - 1, 64)
        for (i in 0 until scanLimit) {
            if ((bytes[i].toInt() and 0xFF) == 0xFF && (bytes[i + 1].toInt() and 0xE0) == 0xE0) return true
        }
        return false
    }

    private fun diskFileInDir(dir: File, cacheKey: String): File? {
        if (cacheKey.isEmpty()) return null
        if (!dir.exists()) dir.mkdirs()
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(cacheKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(dir, "$hash.bin")
    }

    fun readDiskCacheFromDir(dir: File, mode: String, cacheKey: String): ByteArray? = synchronized(diskLock) {
        val f = diskFileInDir(dir, cacheKey) ?: return null
        if (!f.exists()) return null
        val data = try { f.readBytes() } catch (_: Exception) { null }
        if (data == null || !isValidCachedAudio(mode, data)) {
            try { f.delete() } catch (_: Exception) { }
            return null
        }
        f.setLastModified(System.currentTimeMillis())
        return data
    }

    fun writeDiskCacheToDir(dir: File, cacheKey: String, bytes: ByteArray) {
        synchronized(diskLock) {
            if (cacheKey.isEmpty() || bytes.size > 512 * 1024) return
            val f = diskFileInDir(dir, cacheKey) ?: return
            val tmp = File(f.parentFile, "${f.name}.tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) {
                    if (f.exists()) f.delete()
                    if (!tmp.renameTo(f)) {
                        tmp.delete()
                        return
                    }
                }
                val parent = f.parentFile ?: return
                val files = parent.listFiles { file -> file.isFile && file.name.endsWith(".bin") } ?: return
                var total = files.sumOf { it.length() }
                if (total > 20L * 1024 * 1024) {
                    for (old in files.sortedBy { it.lastModified() }) {
                        if (total <= 16L * 1024 * 1024) break
                        val len = old.length()
                        if (old.delete()) total -= len
                    }
                }
            } catch (_: Exception) {
                try { tmp.delete() } catch (_: Exception) { }
            }
        }
    }

    fun synthWithCacheCore(
        cacheDir: File,
        mode: String,
        cacheKey: String,
        synthesize: () -> ByteArray
    ): ByteArray {
        if (cacheKey.isNotEmpty()) {
            synchronized(synthCache) { synthCache[cacheKey] }?.let { cached ->
                if (isValidCachedAudio(mode, cached)) return cached
                synchronized(synthCache) { synthCache.remove(cacheKey) }
            }
            readDiskCacheFromDir(cacheDir, mode, cacheKey)?.let {
                synchronized(synthCache) { synthCache[cacheKey] = it }
                return it
            }
        }
        val bytes = synthesize()
        if (!isValidCachedAudio(mode, bytes)) {
            throw IllegalStateException("云端朗读返回的不是音频：${bodySnippet(bytes)}")
        }
        if (cacheKey.isNotEmpty() && bytes.size <= 512 * 1024) {
            synchronized(synthCache) { synthCache[cacheKey] = bytes }
            writeDiskCacheToDir(cacheDir, cacheKey, bytes)
        }
        return bytes
    }

    fun synthWithCache(
        context: Context,
        mode: String,
        config: JSONObject,
        gradingJson: String,
        language: String,
        part: String
    ): ByteArray {
        val rate = config.optDouble("speechRate", 1.0).takeIf { it.isFinite() }?.coerceIn(0.6, 1.5) ?: 1.0
        val dsKey = resolveDeepseekKey(config) { gradingJson }
        val cacheKey = when (mode) {
            "deepseek" -> "${dsKey.hashCode()}|${config.optString("deepseekVoice")}|$part"
            "edge" -> "edge|${config.optString("edgeVoice")}|$language|$rate|$part"
            else -> ""
        }
        return synthWithCacheCore(File(context.cacheDir, "tts_cache"), mode, cacheKey) {
            when (mode) {
                "deepseek" -> deepseekBytes(config, dsKey, part)
                "edge" -> RuntimeEdgeTts.synthesize(part, config.optString("edgeVoice"), language, rate)
                "azure" -> azure(config, part, language)
                else -> aliyun(config, part)
            }
        }
    }

    fun bodySnippet(bytes: ByteArray): String = try {
        String(bytes, 0, minOf(bytes.size, 200), Charsets.UTF_8).replace(Regex("\\s+"), " ").trim().take(160)
    } catch (_: Exception) { "" }

    private fun deepseekBytes(config: JSONObject, key: String, text: String): ByteArray {
        require(key.isNotEmpty()) { "还没填 DeepSeek API Key" }
        val voice = config.optString("deepseekVoice").trim().takeIf { it in DEEPSEEK_VOICES } ?: "stella"
        val body = JSONObject().put("text", text).put("voice_id", voice).put("format", "wav").toString()
        val bytes = body.toByteArray(Charsets.UTF_8)
        val connection = openCloudConnection("https://api.deepseek.com/v1/tools/tts", "语音合成")
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 8000
            connection.readTimeout = 30000
            connection.doOutput = true
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setFixedLengthStreamingMode(bytes.size)
            connection.outputStream.use { it.write(bytes) }
            val code = connection.responseCode
            if (code !in 200..299) {
                val detail = try { connection.errorStream?.use { String(it.readBytes(), Charsets.UTF_8) } } catch (_: Exception) { null }
                throw IllegalStateException(formatDeepSeekError("语音合成", code, detail))
            }
            return connection.inputStream.use { input ->
                val out = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) {
                    val size = input.read(buffer); if (size < 0) break
                    out.write(buffer, 0, size)
                    require(out.size() <= 4_000_000) { "DeepSeek 语音合成返回的数据过大" }
                }
                out.toByteArray().also { require(it.size > 44) { "DeepSeek 语音合成返回的数据是空的" } }
            }
        } finally { connection.disconnect() }
    }

    private fun request(url: String, headers: Map<String, String> = emptyMap(), body: ByteArray? = null): ByteArray {
        val connection = openCloudConnection(url, "语音合成")
        try {
            connection.connectTimeout = 5000; connection.readTimeout = 10000
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            if (body != null) { connection.requestMethod = "POST"; connection.doOutput = true; connection.outputStream.use { it.write(body) } }
            require(connection.responseCode in 200..299)
            return connection.inputStream.use { input ->
                val bytes = ByteArrayOutputStream(); val buffer = ByteArray(8192)
                while (true) { val size = input.read(buffer); if (size < 0) break; bytes.write(buffer, 0, size); require(bytes.size() <= 2_000_000) }
                bytes.toByteArray().also { require(it.isNotEmpty()) }
            }
        } finally { connection.disconnect() }
    }

    private fun azure(config: JSONObject, text: String, language: String): ByteArray {
        val region = config.getString("azureRegion")
        require(region.matches(Regex("[a-z0-9-]+")))
        val tag = language.ifBlank { RuntimeSpeechEngine.defaultLanguage() }.let { if (it.startsWith("zh") || it.startsWith("en")) it else "zh-CN" }
        val voice = config.optString("azureVoice").ifBlank {
            when {
                tag.startsWith("en") -> "en-US-JennyNeural"
                tag == "zh-HK" -> "zh-HK-HiuMaanNeural"
                tag == "zh-TW" -> "zh-TW-HsiaoChenNeural"
                else -> "zh-CN-XiaoxiaoNeural"
            }
        }
        val ssml = "<speak version='1.0' xml:lang='${RuntimeEdgeTts.escapeXml(tag)}'><voice name='${RuntimeEdgeTts.escapeXml(voice)}'>${RuntimeEdgeTts.escapeXml(text)}</voice></speak>"
        return request(
            "https://$region.tts.speech.microsoft.com/cognitiveservices/v1",
            mapOf(
                "Ocp-Apim-Subscription-Key" to config.getString("azureKey"),
                "Content-Type" to "application/ssml+xml",
                "X-Microsoft-OutputFormat" to "audio-16khz-32kbitrate-mono-mp3"
            ),
            ssml.toByteArray()
        )
    }

    private fun encode(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("*", "%2A").replace("%7E", "~")

    private fun aliyun(config: JSONObject, text: String): ByteArray {
        val identity = config.getString("aliyunAccessKeyId") + config.getString("aliyunSecret")
        val currentToken = synchronized(tokenLock) {
            if (token.isEmpty() || identity != tokenKey || System.currentTimeMillis() / 1000 >= tokenExpires - 120) {
                val timestamp = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date())
                val parameters = sortedMapOf(
                    "AccessKeyId" to config.getString("aliyunAccessKeyId"), "Action" to "CreateToken", "Format" to "JSON",
                    "Version" to "2019-02-28", "SignatureMethod" to "HMAC-SHA1", "SignatureVersion" to "1.0",
                    "SignatureNonce" to UUID.randomUUID().toString(), "Timestamp" to timestamp
                )
                val query = parameters.entries.joinToString("&") { encode(it.key) + "=" + encode(it.value) }
                val mac = Mac.getInstance("HmacSHA1")
                mac.init(SecretKeySpec((config.getString("aliyunSecret") + "&").toByteArray(), "HmacSHA1"))
                val signature = RuntimeEdgeTts.encodeBase64(mac.doFinal(("GET&%2F&" + encode(query)).toByteArray()))
                val result = JSONObject(String(request("https://nls-meta.cn-shanghai.aliyuncs.com/?$query&Signature=${encode(signature)}"), Charsets.UTF_8)).getJSONObject("Token")
                token = result.getString("Id"); tokenExpires = result.getLong("ExpireTime"); tokenKey = identity
            }
            token
        }
        val voice = config.optString("aliyunVoice").ifBlank { "xiaoyun" }
        return request("https://nls-gateway-cn-shanghai.aliyuncs.com/stream/v1/tts?appkey=${encode(config.getString("aliyunAppKey"))}&token=${encode(currentToken)}&text=${encode(text)}&format=mp3&sample_rate=16000&voice=${encode(voice)}")
    }
}
