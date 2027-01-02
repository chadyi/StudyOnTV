package com.studyontv.runtime

import com.studyontv.host.AiPromptRequest
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** AI 服务商预设、出题提示词、请求降级、错误本地化与 JSON 提取，随 runtime-v* 热更生效。 */
object RuntimeAiProtocol {
    private val thinkBlockRe = Regex("(?is)<(think|thinking)\\b[^>]*>.*?</\\1>")
    private val fenceBlockRe = Regex("(?s)```(?:json|JSON)?\\s*(.*?)\\s*```")
    private val maxTokensRangeBracketRe = Regex("""\[\s*\d+\s*,\s*(\d+)\s*]""")
    private val maxTokensCeilingRe = Regex("""(?:<=|at most|maximum(?:\s+allowed)?(?:\s+is)?|less than or equal to|up to|limit(?:\s+of)?|not exceed|exceeds?)\s*(\d+)""")
    private val maxTokensBetweenRe = Regex("""between\s+\d+\s+and\s+(\d+)""")
    private val dedupPunctRe = Regex("[\\s,，。？?！!、；;：:（）()\"'“”‘’《》<>]")
    private val ALLOWED_TYPES = listOf("single", "multiple", "boolean", "text", "subjective")
    private val LISTEN_ALIASES = listOf(
        "listen", "listentext", "listen_text", "listening", "listeningtext", "listening_text",
        "audiotext", "audio_text", "script", "audioscript", "audio_script", "transcript", "readingtext",
        "听力", "听力原文", "听力文本", "听力内容", "听力材料",
        "朗读原文", "朗读内容", "朗读文本", "录音原文", "录音内容", "录音文本", "录音材料",
        "播放内容", "语音内容", "音频原文", "音频文本", "音频内容"
    )
    private const val LISTEN_LABEL_PATTERN =
        "(?:听力原文|听力文本|听力内容|听力材料|朗读原文|朗读内容|朗读文本|录音原文|录音内容|录音文本|录音材料|播放内容|语音内容|音频原文|音频文本|音频内容|audio\\s*script|listening\\s*text|listen\\s*text|audio\\s*text|listening|transcript|script|听力|朗读)"
    private const val STEM_RESUME_LOOKAHEAD =
        "(?=\\n\\s*(?:(?:问题|题目|题干|请问|Question|Q)\\s*[:：]|(?:请|听录音|根据(?:录音|听力|对话|短文)|Listen\\b))|$)"
    private val inlineListenRe = Regex("(?i)[（(]\\s*$LISTEN_LABEL_PATTERN\\s*[:：]\\s*([^）)\\n]+?)\\s*[）)]")
    private val bracketListenRe = Regex("(?i)(?:^|\\n)\\s*[【\\[]\\s*$LISTEN_LABEL_PATTERN\\s*[】\\]]\\s*[:：]?\\s*\\n?([\\s\\S]*?)$STEM_RESUME_LOOKAHEAD")
    private val lineListenRe = Regex("(?i)(?:^|\\n)\\s*$LISTEN_LABEL_PATTERN\\s*[:：]\\s*\\n?([\\s\\S]*?)$STEM_RESUME_LOOKAHEAD")
    private val sameLineListenRe = Regex("(?i)(?:[。！？!?;；]|\\s)\\s*$LISTEN_LABEL_PATTERN\\s*[:：]\\s*([\\s\\S]*?)$STEM_RESUME_LOOKAHEAD")
    private val cueStemListenRe = Regex("^(听(?:录音|音频|对话|短文|句子|材料|单词|音)[^：:\\n]{0,24}?)\\s*[:：]\\s*\\n?([\\s\\S]+)$")

    private fun extractListenField(item: JSONObject): String {
        val lowerToKey = HashMap<String, String>()
        val it = item.keys()
        while (it.hasNext()) {
            val k = it.next()
            lowerToKey[k.lowercase(Locale.US)] = k
        }
        for (alias in LISTEN_ALIASES) {
            val hit = lowerToKey[alias.lowercase(Locale.US)] ?: continue
            val value = item.nonBlankScalar(hit)
            if (value.isNotEmpty()) return value.take(1000)
        }
        return ""
    }

    /** 兜底剥离模型误塞进题干 q 的听力原文/录音材料段落，防止直接展示在答题屏上并补齐 listen 字段。 */
    fun extractEmbeddedListen(rawQ: String): Pair<String, String> {
        val normalized = rawQ.replace("\r\n", "\n").replace('\r', '\n').trim()
        if (normalized.isEmpty()) return "" to ""
        val patterns = listOf(inlineListenRe to false, bracketListenRe to true, lineListenRe to true, sameLineListenRe to false)
        for ((re, isBlock) in patterns) {
            val match = re.find(normalized) ?: continue
            val extracted = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (extracted.isEmpty()) continue
            val before = normalized.substring(0, match.range.first)
            val after = normalized.substring(match.range.last + 1)
            val sep = if (isBlock && before.trim().isNotEmpty() && after.trim().isNotEmpty() &&
                !before.endsWith('\n') && !after.startsWith('\n')
            ) "\n" else ""
            val cleaned = (before + sep + after)
                .replace(Regex("[^\\S\\n]+\\n"), "\n")
                .replace(Regex("\\n{3,}"), "\n\n")
                .trim()
            return cleaned to extracted.take(1000)
        }
        val cueMatch = cueStemListenRe.find(normalized)
        if (cueMatch != null) {
            val stemPart = cueMatch.groupValues[1].trim()
            val payload = cueMatch.groupValues[2].trim()
            val looksDialogue = Regex("(?m)^\\s*(?:[A-Z]|Boy|Girl|Man|Woman|Teacher|Student|男|女)\\s*[:：]").containsMatchIn(payload)
            val bareQuestionOnly = !looksDialogue && (payload.endsWith("?") || payload.endsWith("？")) && !payload.contains('\n')
            if (payload.isNotEmpty() && !bareQuestionOnly) {
                return stemPart to payload.take(1000)
            }
        }
        return normalized to ""
    }

    private fun normKey(text: String): String =
        text.lowercase(Locale.US).replace(dedupPunctRe, "")

    /** 与宿主 StoreQuestionWrite 口径一致：听力题结合 listen 文本生成复合去重键，避免多道「听录音作答」被误判重复。 */
    fun questionDedupKey(rawStem: String, rawListen: String = ""): String {
        val listen = rawListen.trim()
        val stem = rawStem.trim().ifEmpty { if (listen.isNotEmpty()) "听录音作答" else "" }
        val sk = normKey(stem)
        val lk = normKey(listen)
        return if (lk.isNotEmpty()) "$sk|$lk" else sk
    }

    private fun looksPureEnglish(text: String): Boolean {
        var hasLatin = false
        for (ch in text) {
            val code = ch.code
            if (code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF || code in 0xF900..0xFAFF) return false
            if (ch in 'A'..'Z' || ch in 'a'..'z') hasLatin = true
        }
        return hasLatin
    }

    /** 校验并归一化 AI 生成的题目列表，完整保留听力字段（listen / listenTimes / listenRequired / listenRate）与 language。 */
    fun normalizeGeneratedItems(
        raw: JSONArray,
        existingKeys: MutableSet<String>,
        skipDuplicates: Boolean,
        subject: String,
        level: String,
        bank: String,
        allowedLanguages: List<String> = RuntimeCloudSpeech.LANGUAGES
    ): Pair<JSONArray, Int> {
        val items = JSONArray()
        var duplicate = 0
        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: continue
            val type = item.optString("type")
            val explicitListen = extractListenField(item)
            val rawQ = item.optString("q").trim()
            val (strippedQ, embeddedListen) = extractEmbeddedListen(rawQ)
            val listen = (if (explicitListen.isNotEmpty()) explicitListen else embeddedListen).take(1000)
            val cleanedQ = if (embeddedListen.isNotEmpty()) strippedQ else rawQ
            val q = cleanedQ.ifEmpty { if (listen.isNotEmpty()) "听录音作答" else "" }
            if (type !in ALLOWED_TYPES || q.isEmpty() || q.length > 500) continue
            val key = questionDedupKey(q, listen)
            if (skipDuplicates && key.isNotEmpty() && !existingKeys.add(key)) { duplicate++; continue }
            val next = JSONObject().put("type", type).put("q", q).put("difficulty", item.optInt("difficulty", 2).coerceIn(1, 5))
            val tip = item.optString("tip").trim()
            if (tip.isNotEmpty()) next.put("tip", tip.take(500))
            if (subject.isNotEmpty()) next.put("subject", subject)
            if (level.isNotEmpty()) next.put("level", level)
            if (bank.isNotEmpty()) next.put("bank", bank)
            if (listen.isNotEmpty()) {
                next.put("listen", listen)
                if (item.has("listenTimes")) {
                    next.put("listenTimes", item.optInt("listenTimes", 5).coerceIn(1, 5))
                }
                if (item.has("listenRequired")) {
                    next.put("listenRequired", item.optBoolean("listenRequired", false))
                }
                val rate = item.optDouble("listenRate", -1.0)
                if (rate.isFinite() && rate in 0.7..1.5) next.put("listenRate", rate)
            }
            val rawLang = item.optString("language").trim()
            val normalizedLang = when {
                rawLang.isNotEmpty() && rawLang in allowedLanguages -> rawLang
                listen.isNotEmpty() && looksPureEnglish(listen) && "en-US" in allowedLanguages -> "en-US"
                else -> ""
            }
            if (normalizedLang.isNotEmpty()) next.put("language", normalizedLang)
            when (type) {
                "boolean" -> {
                    next.put("a", JSONArray().put("正确").put("错误"))
                    next.put("k", item.optInt("k", 0).coerceIn(0, 1))
                }
                "text" -> {
                    val answers = item.optJSONArray("answers") ?: JSONArray()
                    val list = (0 until answers.length()).map { answers.optString(it).trim() }.filter { it.isNotEmpty() }.distinct().take(8)
                    if (list.isEmpty()) continue
                    next.put("answers", JSONArray(list))
                }
                "subjective" -> {
                    val model = item.optString("modelAnswer").trim()
                    if (model.isEmpty()) continue
                    next.put("modelAnswer", model.take(800))
                    next.put("rubric", item.optString("rubric").trim().take(500))
                }
                else -> {
                    val options = item.optJSONArray("a") ?: JSONArray()
                    val list = (0 until options.length()).map { options.optString(it).trim() }.take(8)
                    if (list.size < 2 || list.any { it.isEmpty() }) continue
                    next.put("a", JSONArray(list))
                    if (type == "multiple") {
                        val indices = item.optJSONArray("correctIndices") ?: JSONArray()
                        val correct = (0 until indices.length()).map { indices.optInt(it) }.filter { it in list.indices }.distinct().sorted()
                        if (correct.isEmpty()) continue
                        next.put("correctIndices", JSONArray(correct))
                    } else {
                        next.put("k", item.optInt("k", 0).coerceIn(0, list.size - 1))
                    }
                }
            }
            items.put(next)
        }
        return items to duplicate
    }

    fun providersJson(): String = JSONArray().apply {
        fun p(id: String, name: String, base: String, model: String, vision: String = "", note: String = "", keyUrl: String = "") = put(
            JSONObject().put("id", id).put("name", name).put("baseUrl", base).put("model", model)
                .put("visionModel", vision).put("note", note).put("keyUrl", keyUrl)
        )
        p("deepseek", "DeepSeek", "https://api.deepseek.com/v1", "deepseek-flash", "deepseek-flash", "性价比高，支持文字与手写图片（开启“模型支持图像”）", "https://platform.deepseek.com/api_keys")
        p("dashscope", "阿里云百炼（通义千问）", "https://dashscope.aliyuncs.com/compatible-mode/v1", "qwen3.8-flash", "qwen3.8-flash", "", "https://bailian.console.aliyun.com/?apiKey=1")
        p("zhipu", "智谱 GLM", "https://open.bigmodel.cn/api/paas/v4", "glm-4.7-flash", "glm-4.6v-flash", "有免费模型", "https://open.bigmodel.cn/usercenter/apikeys")
        p("moonshot", "月之暗面 Kimi", "https://api.moonshot.cn/v1", "kimi-k3.1-pro", "kimi-k3.1-pro", "", "https://platform.moonshot.cn/console/api-keys")
        p("siliconflow", "硅基流动", "https://api.siliconflow.cn/v1", "Qwen/Qwen3-8B", "Qwen/Qwen3-VL-8B-Instruct", "", "https://cloud.siliconflow.cn/account/ak")
        p("volcengine", "火山方舟（豆包）", "https://ark.cn-beijing.volces.com/api/v3", "doubao-seed-2-1-lite-260915", "doubao-seed-2-1-lite-260915", "模型名填写模型 ID（如 doubao-seed-2-1-lite-260915）；也兼容推理接入点 ID", "https://console.volcengine.com/ark")
        p("openrouter", "OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-6-luna", "openai/gpt-6-luna", "", "https://openrouter.ai/keys")
        p("openai", "OpenAI", "https://api.openai.com/v1", "gpt-6-luna", "gpt-6-luna", "", "https://platform.openai.com/api-keys")
        p("ollama", "本地 Ollama / LM Studio", "http://192.168.1.10:11434/v1", "qwen3:8b", "qwen3-vl:8b", "局域网内的电脑，地址改成那台电脑的 IP；无需 API Key")
        p("custom", "自定义（OpenAI 兼容）", "", "", "")
    }.toString()

    fun generatePrompts(req: AiPromptRequest): Pair<String, String> {
        val labels = mapOf("single" to "单选", "multiple" to "多选", "boolean" to "判断", "text" to "填空", "subjective" to "主观题")
        val system = """你是认真出题的中小学老师。只返回 JSON，不要 Markdown 代码块，不要解释。
格式：{\"items\":[{\"type\":\"single\",\"q\":\"题干\",\"a\":[\"选项\",\"选项\"],\"k\":1,\"difficulty\":2,\"tip\":\"解析\"}]}
type 只能是：single（单选，答案用 k 表示正确选项下标）、multiple（多选，用 correctIndices 数组）、boolean（判断，a 固定为 [\"正确\",\"错误\"]，k 为 0 或 1）、text（填空，用 answers 数组给出可接受答案）、subjective（主观题，用 modelAnswer 和 rubric）。
每题必须有 q、type、difficulty（1-5）和完整答案；解析放在 tip，没有就填空字符串。题干和选项不要使用 HTML。
外语或朗读题可填 language（zh-CN / zh-HK / zh-TW / en-US / en-GB）。
听力题专用规则：凡需要「听录音再作答」的题目，必须把要朗读的原文放进 listen 字段（仅交给语音朗读，绝不展示在屏幕上，≤1000 字），同时 q 只写简短作答指令（如「听录音，选出正确答案」或「听录音，写出听到的单词」），严禁把听力原文写进 q；可按需附 listenTimes（1-5）、listenRequired（true/false）、listenRate（0.7-1.5）。普通阅读题不要填 listen。
涉及数学、物理、化学公式时，优先使用标准 LaTeX 语法（行内公式用 $...$，独立公式用 $$...$$，JSON 字符串中反斜杠需双写如 \\frac{1}{2}）；填空题 answers 仍给出学生可直接键入的纯文本答案（如 "1/2"、"3"）。"""
        val weakPrompt = if (req.weakQuestions.isEmpty()) "" else buildString {
            append("\n以下是孩子近期出错的原题样本，请深入识别每题背后的核心概念与易错陷阱，")
            append("生成【举一反三同考点变式巩固题】：严禁照抄原题题干或数字，必须换用全新数字、情境或逆向问法检验同一知识点，并在 tip 中写出简明分步解析：\n")
            req.weakQuestions.forEachIndexed { idx, (qText, tipText) ->
                append("${idx + 1}. 错题：").append(qText)
                if (tipText.isNotEmpty()) append("（原题解析：").append(tipText).append("）")
                append('\n')
            }
        }
        val difficultyDesc = if (req.difficulty == "mixed") "由易到难混合" else "${req.difficulty} 星"
        val scopeHint = listOfNotNull(
            req.subject.takeIf { it.isNotEmpty() }?.let { "科目：$it" },
            req.level.takeIf { it.isNotEmpty() }?.let { "年级：$it" }
        ).joinToString("，")
        val user = "请出 ${req.count} 道题，范围：${req.topic}。" +
            (if (scopeHint.isNotEmpty()) "$scopeHint。" else "") +
            "题型：${req.types.joinToString("、") { labels[it] ?: it }}。难度：$difficultyDesc。" +
            (if (req.extra.isNotEmpty()) "额外要求：${req.extra}。" else "") +
            (if (!req.withTip) "不需要写解析。" else "每题附清晰易懂的解析。") +
            weakPrompt +
            "只返回 JSON。"
        return system to user
    }

    private fun isMaxTokensRangeError(lower: String): Boolean =
        ("max_tokens" in lower || "max_completion_tokens" in lower) && listOf(
            "range", "exceed", "maximum", "at most", "less than", "<=", "between",
            "too large", "out of", "limit", "invalid max_tokens", "invalid max_completion_tokens"
        ).any { it in lower }

    private fun nextClampedMaxTokens(lower: String, current: Int): Int? {
        val parsed = listOf(maxTokensRangeBracketRe, maxTokensCeilingRe, maxTokensBetweenRe)
            .firstNotNullOfOrNull { re -> re.find(lower)?.groupValues?.getOrNull(1)?.toIntOrNull() }
        if (parsed != null && parsed in 512 until current) return parsed
        return when {
            current > 8192 -> 8192
            current > 4096 -> 4096
            else -> null
        }
    }

    fun applyRequestFallback(bodyJson: String, error: String?): Pair<String, String>? {
        val message = error.orEmpty()
        if (!message.contains("HTTP 400") && !message.contains("HTTP 422")) return null
        val body = JSONObject(bodyJson)
        val lower = message.lowercase(Locale.US)
        if (isMaxTokensRangeError(lower)) {
            val tokenKey = when {
                body.has("max_tokens") -> "max_tokens"
                body.has("max_completion_tokens") -> "max_completion_tokens"
                else -> null
            } ?: return null
            val clamped = nextClampedMaxTokens(lower, body.optInt(tokenKey, 0)) ?: return null
            body.put(tokenKey, clamped)
            return body.toString() to "clamp $tokenKey → $clamped"
        }
        val reason = when {
            body.has("response_format") && ("response_format" in lower || "json_object" in lower) -> {
                body.remove("response_format"); "without response_format"
            }
            body.has("top_p") && "top_p" in lower -> {
                body.remove("top_p"); "without top_p"
            }
            body.has("max_tokens") && ("max_tokens" in lower || "max_completion_tokens" in lower) -> {
                body.put("max_completion_tokens", body.remove("max_tokens")); "max_tokens → max_completion_tokens"
            }
            else -> return null
        }
        return body.toString() to reason
    }

    fun localizeError(code: Int, rawDetail: String?): String {
        val detail = rawDetail.orEmpty().trim()
        val lower = detail.lowercase(Locale.US)
        return when {
            code == 402 || lower.contains("insufficient balance") || lower.contains("insufficient_quota") || lower.contains("exceeded your current quota") ->
                "账户余额不足，请先到服务商平台充值后再试"
            code == 401 || code == 403 || lower.contains("invalid_api_key") || lower.contains("incorrect api key") || lower.contains("authentication fails") ->
                "API Key 无效或没有权限，请检查密钥是否填写正确"
            code == 404 || lower.contains("model_not_found") || lower.contains("does not exist") ->
                "接口地址或模型名称不存在（HTTP $code），请检查接口地址（如 /v1）与模型名称"
            code == 429 || lower.contains("rate limit") || lower.contains("too many requests") ->
                "请求过于频繁或触发限流，请稍后再试"
            code == 400 && (
                (lower.contains("messages.content.type") && lower.contains("'text'")) ||
                    (lower.contains("image_url") && (lower.contains("not support") || lower.contains("unknown variant") || lower.contains("invalid") || lower.contains("非法"))) ||
                    lower.contains("does not support image") ||
                    lower.contains("vision is not supported")
                ) ->
                "当前所选模型不支持识图，请在 AI 设置里换用视觉模型，或关闭「支持识图（手写批改）」"
            lower.contains("context length") || lower.contains("maximum context") ||
                (lower.contains("token") && lower.contains("limit") && !lower.contains("max_tokens") && !lower.contains("max_completion_tokens")) ->
                "输入内容过长，超出模型单次处理上限，请精简后再试"
            code in listOf(500, 502, 503, 504) || lower.contains("overloaded") || lower.contains("service unavailable") ->
                "AI 服务暂时繁忙（HTTP $code），请稍后再试"
            else -> "服务返回错误（HTTP $code）" + if (detail.isNotEmpty()) "：${detail.take(120)}" else ""
        }
    }

    private fun JSONObject.nonBlankScalar(key: String): String {
        if (isNull(key)) return ""
        val value = opt(key) ?: return ""
        if (value is JSONObject || value is JSONArray) return ""
        return value.toString().trim()
    }

    fun extractErrorDetail(text: String): String {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val json = JSONObject(trimmed)
            val errorObj = json.optJSONObject("error")
            errorObj?.nonBlankScalar("message").orEmpty()
                .ifBlank { json.nonBlankScalar("message") }
                .ifBlank { json.nonBlankScalar("error") }
                .ifBlank {
                    errorObj?.let {
                        listOf(it.nonBlankScalar("type"), it.nonBlankScalar("code"))
                            .filter(String::isNotEmpty).distinct().joinToString(": ")
                    }.orEmpty()
                }
                .ifBlank { errorObj?.toString()?.takeIf { it != "{}" }?.take(160).orEmpty() }
                .ifBlank { trimmed.take(160) }
        } catch (_: Exception) {
            trimmed.take(160)
        }
    }

    fun extractJsonObject(text: String): String? {
        val stripped = thinkBlockRe.replace(text, "").trim()
        for (match in fenceBlockRe.findAll(stripped)) {
            findFirstJsonObject(match.groupValues[1])?.let { return it }
        }
        return findFirstJsonObject(stripped)
    }

    private fun findFirstJsonObject(input: String): String? {
        var pos = 0
        while (pos < input.length) {
            val start = input.indexOf('{', pos)
            if (start < 0) return null
            var depth = 0
            var inString = false
            var escaped = false
            var end = -1
            for (i in start until input.length) {
                val c = input[i]
                if (inString) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') inString = false
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) { end = i; break }
                        }
                    }
                }
            }
            if (end > start) {
                val slice = input.substring(start, end + 1)
                try {
                    JSONObject(slice)
                    return slice
                } catch (_: Exception) { }
            }
            pos = start + 1
        }
        return null
    }
}
