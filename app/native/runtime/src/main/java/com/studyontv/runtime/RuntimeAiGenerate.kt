package com.studyontv.runtime

import com.studyontv.host.AiPromptRequest
import com.studyontv.host.HostBridge
import com.studyontv.host.RuntimeApiRequest
import com.studyontv.host.RuntimeApiResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * 热更内核侧 AI 出题接口托管：
 * 在具备 `speech_secrets_read` 能力的 `v0.7.10+` 底座上接管 `POST /api/questions/generate`，
 * 完整保留听力题 `listen` / `listenTimes` / `listenRequired` / `listenRate` / `language` 并按 `q + listen` 复合去重，
 * 无需重装主包即可修复听力题出题丢字段与误判重复的问题。
 */
object RuntimeAiGenerate {
    private val ALLOWED_TYPES = listOf("single", "multiple", "boolean", "text", "subjective")

    private fun log(level: String, msg: String) {
        try { RuntimeOsController.currentKernel()?.log(level, "AI", msg) } catch (_: Throwable) { }
    }

    fun intercept(request: RuntimeApiRequest, bridge: HostBridge?): RuntimeApiResponse? {
        if (!request.isParent || bridge == null) return null
        if (request.method != "POST" || request.path != "/api/questions/generate") return null
        if (!RuntimeSpeechEngine.hasSpeechDelegateCapability()) return null
        val input = try {
            JSONObject(request.body.ifBlank { "{}" })
        } catch (_: Exception) {
            return RuntimeApiResponse(200, JSONObject().put("error", "bad_json").toString())
        }
        return try {
            val result = generate(bridge, input)
            RuntimeApiResponse(200, result.toString())
        } catch (e: Exception) {
            RuntimeApiResponse(
                200,
                JSONObject()
                    .put("error", "generate_failed")
                    .put("message", e.message ?: "生成失败，请稍后重试")
                    .toString()
            )
        }
    }

    private fun isPrivateAddress(address: InetAddress): Boolean =
        address.isSiteLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress

    private fun privateHost(host: String): Boolean = try {
        val addrs = InetAddress.getAllByName(host)
        addrs.isNotEmpty() && addrs.all(::isPrivateAddress)
    } catch (_: Exception) {
        false
    }

    fun checkEndpoint(raw: String, localOnly: Boolean): URL {
        val trimmed = raw.trim()
        val url = try {
            URL(trimmed)
        } catch (_: Exception) {
            throw IllegalArgumentException("请填写完整的接口地址，例如 https://api.deepseek.com/v1")
        }
        require(url.userInfo == null && url.ref == null && url.host.isNotEmpty()) { "接口地址格式不正确" }
        val isLocal = RuntimeSpeechEngine.isLocalAudioUrl(trimmed)
        if (localOnly && !isLocal) {
            throw IllegalArgumentException("仅本地隐私版（EU Local-Only）仅允许连接局域网或本机的 AI 服务（如局域网 Ollama）")
        }
        require(url.protocol == "https" || (url.protocol == "http" && (isLocal || privateHost(url.host)))) {
            "公网接口需要使用 HTTPS；http 只允许局域网地址（如本地 Ollama）"
        }
        return url
    }

    private fun chatUrl(raw: String, localOnly: Boolean): String {
        checkEndpoint(raw, localOnly)
        val base = raw.trim().trimEnd('/').removeSuffix("/chat/completions").removeSuffix("/models").trimEnd('/')
        return "$base/chat/completions"
    }

    private fun loadGradingConfig(bridge: HostBridge): Pair<JSONObject, Boolean> {
        val fallbackLocal = RuntimeOsController.currentKernel()?.env?.localOnly == true
        val raw = JSONObject(bridge.performControlAction("speech_secrets_read", "{}"))
        val localOnly = raw.optBoolean("localOnly", fallbackLocal)
        val saved = try { JSONObject(raw.optString("gradingRaw", "{}")) } catch (_: Exception) { JSONObject() }
        val provider = saved.optString("provider", "deepseek").trim()
        if (!saved.has("endpoint") || saved.optString("endpoint").isBlank()) {
            if (provider == "deepseek") saved.put("endpoint", "https://api.deepseek.com/v1")
        }
        if (!saved.has("model") || saved.optString("model").isBlank()) {
            if (provider == "deepseek") saved.put("model", "deepseek-flash")
        }
        if (!saved.has("temperature")) saved.put("temperature", 0.0)
        return saved to localOnly
    }

    private fun fetchExistingKeys(bridge: HostBridge): HashSet<String> {
        val keys = HashSet<String>()
        var offset = 0
        val limit = 500
        while (offset < 50_000) {
            val raw = bridge.localApi("GET", "/api/questions?all=1&sort=oldest&limit=$limit&offset=$offset", "", asParent = true, bypassIntercept = true)
            val env = try { JSONObject(raw) } catch (_: Exception) { break }
            if (env.optInt("status", 0) !in 200..299) break
            val page = try { JSONObject(env.optString("body")) } catch (_: Exception) { break }
            val items = page.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val q = items.optJSONObject(i) ?: continue
                val key = RuntimeAiProtocol.questionDedupKey(q.optString("q"), q.optString("listen"))
                if (key.isNotEmpty()) keys.add(key)
            }
            val total = page.optInt("total", 0)
            offset += items.length()
            if (items.length() < limit || offset >= total) break
        }
        return keys
    }

    private fun fetchWrongSamples(bridge: HostBridge, subject: String): List<JSONObject> {
        val qs = if (subject.isNotEmpty()) "?subject=${java.net.URLEncoder.encode(subject, "UTF-8")}" else ""
        val raw = bridge.localApi("GET", "/api/wrong-questions$qs", "", asParent = true, bypassIntercept = true)
        val env = try { JSONObject(raw) } catch (_: Exception) { return emptyList() }
        if (env.optInt("status", 0) !in 200..299) return emptyList()
        val body = try { JSONObject(env.optString("body")) } catch (_: Exception) { return emptyList() }
        val items = body.optJSONArray("items") ?: return emptyList()
        val out = ArrayList<JSONObject>()
        for (i in 0 until minOf(items.length(), 8)) {
            items.optJSONObject(i)?.let { out.add(it) }
        }
        return out
    }

    private fun postChat(url: String, key: String, body: JSONObject, localOnly: Boolean, timeoutMs: Int): JSONObject {
        val started = System.currentTimeMillis()
        val parsed = checkEndpoint(url, localOnly)
        val host = parsed.host.orEmpty()
        val isLocal = RuntimeSpeechEngine.isLocalAudioUrl(url)
        val conn = ((if (isLocal) parsed.openConnection(Proxy.NO_PROXY) else parsed.openConnection()) as HttpURLConnection)
        var responded = false
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 20_000
            conn.readTimeout = timeoutMs
            conn.instanceFollowRedirects = false
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "StudyOnTV")
            if (key.isNotEmpty()) conn.setRequestProperty("Authorization", "Bearer $key")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            responded = true
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val bytes = stream?.use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var n: Int
                while (input.read(buf).also { n = it } >= 0) {
                    if (out.size() + n > 2_000_000) throw IllegalStateException("响应过大")
                    out.write(buf, 0, n)
                }
                out.toByteArray()
            } ?: ByteArray(0)
            val text = String(bytes, Charsets.UTF_8)
            if (code !in 200..299) {
                val detail = RuntimeAiProtocol.extractErrorDetail(text)
                log("warn", "POST $host http=$code elapsed=${System.currentTimeMillis() - started}ms detail=${detail.take(120)}")
                throw IllegalStateException(RuntimeAiProtocol.localizeError(code, detail))
            }
            return try {
                JSONObject(text)
            } catch (_: Exception) {
                throw IllegalStateException("返回内容不是 JSON，请确认地址是 OpenAI 兼容接口")
            }
        } catch (e: UnknownHostException) {
            throw IllegalStateException("无法解析域名，请检查网络或地址")
        } catch (e: SocketTimeoutException) {
            val connectStage = !responded && e.message.orEmpty().contains("connect", ignoreCase = true)
            throw IllegalStateException(
                if (connectStage) "连接 $host 超时（20 秒），电视可能访问不到这个地址。请确认电视能上网，或用手机热点对比一次"
                else "已连上 $host，但 ${timeoutMs / 1000} 秒内没有返回内容，模型可能过慢或服务限流"
            )
        } catch (e: ConnectException) {
            throw IllegalStateException("无法连接 $host（${e.message?.take(60)}）")
        } catch (e: SSLException) {
            throw IllegalStateException("HTTPS 握手失败，设备系统可能太旧：${e.message?.take(60)}")
        } catch (e: IOException) {
            throw e
        } finally {
            conn.disconnect()
        }
    }

    private fun extractReplyContent(envelope: JSONObject): String {
        val choice = envelope.optJSONArray("choices")?.optJSONObject(0)
        val message = choice?.optJSONObject("message")
            ?: throw IllegalStateException("返回格式不是 chat/completions")
        val finishReason = if (choice.isNull("finish_reason")) "" else choice.optString("finish_reason").trim()
        val content = if (message.isNull("content")) "" else message.optString("content").trim()
        val reasoning = listOf("reasoning_content", "reasoning").firstNotNullOfOrNull { key ->
            if (message.isNull(key)) null else message.optString(key).trim().takeIf { it.isNotEmpty() }
        }.orEmpty()
        if (content.isEmpty()) {
            if (finishReason.equals("length", ignoreCase = true) || reasoning.isNotEmpty()) {
                throw IllegalStateException("模型思考内容过长，未输出题目正文，请减少单次出题数量或换用非思考模型")
            }
            throw IllegalStateException("模型返回了空内容，请重试或更换模型")
        }
        if (finishReason.equals("length", ignoreCase = true) && RuntimeAiProtocol.extractJsonObject(content) == null) {
            throw IllegalStateException("模型输出被长度上限截断，JSON 不完整，请减少单次出题数量或换用非思考模型")
        }
        return content
    }

    private fun chat(config: JSONObject, messages: JSONArray, maxTokens: Int, localOnly: Boolean, timeoutMs: Int): String {
        val model = config.optString("model")
        val temp = config.optDouble("temperature", 0.0).let { if (it.isFinite() && it in 0.0..2.0) it else 0.0 }
        var body = JSONObject()
            .put("model", model)
            .put("messages", messages)
            .put("temperature", temp)
            .put("max_tokens", maxTokens)
            .put("response_format", JSONObject().put("type", "json_object"))
        val url = chatUrl(config.optString("endpoint"), localOnly)
        val key = config.optString("apiKey")
        var attempt = 0
        var envelope: JSONObject? = null
        while (envelope == null) {
            try {
                envelope = postChat(url, key, body, localOnly, timeoutMs)
            } catch (e: IllegalStateException) {
                if (attempt >= 6) throw e
                val fallback = RuntimeAiProtocol.applyRequestFallback(body.toString(), e.message) ?: throw e
                body = JSONObject(fallback.first)
                attempt++
                log("info", "chat retry#$attempt ${fallback.second} model=$model")
            }
        }
        return extractReplyContent(envelope)
    }

    private fun generate(bridge: HostBridge, input: JSONObject): JSONObject {
        val (config, localOnly) = loadGradingConfig(bridge)
        val endpoint = config.optString("endpoint").trim()
        require(endpoint.isNotEmpty() && config.optString("model").isNotBlank()) { "请先在设置里配置模型 API" }
        val parsedEndpoint = checkEndpoint(endpoint, localOnly)
        require(config.optString("apiKey").isNotEmpty() || RuntimeSpeechEngine.isLocalAudioUrl(endpoint) || privateHost(parsedEndpoint.host)) {
            "请先在设置里填写模型 API Key"
        }

        val fromWrongBook = input.optBoolean("fromWrongBook", false)
        val subject = input.optString("subject").trim().take(32)
        val level = input.optString("level").trim().take(32)
        val bank = input.optString("bank").trim().take(64)

        val explicitWeak = input.optJSONArray("weakQuestions")
        val weakSamples = ArrayList<JSONObject>()
        if (explicitWeak != null && explicitWeak.length() > 0) {
            for (i in 0 until minOf(explicitWeak.length(), 8)) {
                explicitWeak.optJSONObject(i)?.let { weakSamples.add(it) }
            }
        } else if (fromWrongBook) {
            weakSamples.addAll(fetchWrongSamples(bridge, subject))
        }

        var topic = input.optString("topic").trim().take(200)
        if (topic.isEmpty() && weakSamples.isNotEmpty()) {
            val inferredSubjects = weakSamples.mapNotNull { it.optString("subject").trim().takeIf { s -> s.isNotEmpty() } }.distinct().joinToString("、")
            val sampleStems = weakSamples.take(3).mapNotNull { it.optString("q").trim().takeIf { q -> q.isNotEmpty() }?.take(36) }.joinToString("；")
            topic = (if (inferredSubjects.isNotEmpty()) "$inferredSubjects 薄弱考点变式巩固（参考：$sampleStems）" else "薄弱错题同考点变式巩固：$sampleStems").take(200)
        }
        if (fromWrongBook && weakSamples.isEmpty() && topic.isEmpty()) {
            throw IllegalArgumentException("当前还没有错题记录，请先让孩子答题或手动填写出题范围")
        }
        require(topic.isNotEmpty()) { "请填写出题范围" }

        val count = input.optInt("count", 5).coerceIn(1, 20)
        val asked = input.optJSONArray("types")?.let { array ->
            (0 until array.length()).mapNotNull { array.optString(it) }.filter { it in ALLOWED_TYPES }
        }.orEmpty().ifEmpty { ALLOWED_TYPES }
        val difficulty = input.optString("difficulty", "mixed")
        val extra = input.optString("extra").trim().take(300)
        val withTip = if (weakSamples.isNotEmpty()) true else input.optBoolean("withTip", true)
        val weakPairs = weakSamples.map { w ->
            w.optString("q").replace(Regex("\\s+"), " ").trim().take(180) to
                w.optString("tip").replace(Regex("\\s+"), " ").trim().take(100)
        }
        val (system, userContent) = RuntimeAiProtocol.generatePrompts(
            AiPromptRequest(
                count = count,
                topic = topic,
                subject = subject,
                level = level,
                types = asked,
                difficulty = difficulty,
                extra = extra,
                withTip = withTip,
                weakQuestions = weakPairs
            )
        )
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", system))
            .put(JSONObject().put("role", "user").put("content", userContent))
        val started = System.currentTimeMillis()
        val maxTokens = maxOf(12000, count * 1200).coerceAtMost(16384)
        val replyText = chat(config, messages, maxTokens, localOnly, 180_000)
        val jsonRaw = RuntimeAiProtocol.extractJsonObject(replyText)
            ?: throw IllegalArgumentException("模型没有按要求返回 JSON：" + replyText.trim().take(80))
        val reply = JSONObject(jsonRaw)
        val rawItems = reply.optJSONArray("items") ?: throw IllegalArgumentException("模型没有返回题目列表，请重试")

        val skipDuplicates = input.optBoolean("skipDuplicates", true)
        val existing = if (skipDuplicates) fetchExistingKeys(bridge) else HashSet()
        val (items, duplicate) = RuntimeAiProtocol.normalizeGeneratedItems(
            raw = rawItems,
            existingKeys = existing,
            skipDuplicates = skipDuplicates,
            subject = subject,
            level = level,
            bank = bank
        )
        if (items.length() == 0) {
            log("warn", "questions/generate empty count=$count raw=${rawItems.length()} duplicate=$duplicate elapsed=${System.currentTimeMillis() - started}ms")
            throw IllegalArgumentException(
                if (duplicate > 0) "生成的题目都和题库里已有的重复，请换个范围或关闭跳过重复"
                else "模型返回的题目格式不完整，请重试"
            )
        }
        log("info", "questions/generate ok(runtime) count=$count items=${items.length()} duplicate=$duplicate weak=${weakSamples.size} model=${config.optString("model")} elapsed=${System.currentTimeMillis() - started}ms")
        return JSONObject()
            .put("items", items)
            .put("duplicates", duplicate)
            .put("fromWrongBook", weakSamples.isNotEmpty())
            .put("weakSamples", weakSamples.size)
    }
}
