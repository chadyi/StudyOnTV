package com.studyontv.tv

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * 题目配图与主观题手写图的本地文件存储。
 *
 * 以前配图与手写 PNG 以几百 KB 的 `data:image/...;base64,...` 直接塞进 SQLite 的 `questions.details`
 * 与 `reviews.payload`：既容易撑爆 Android SQLite 2 MB 的 `CursorWindow`，也会让列表查询和内存暴涨。
 * 现在按内容 SHA-256 落盘到应用私有目录，数据库里只存短路径 `/api/media/<sha256>.<ext>`，相同图片天然去重；
 * 仅在导出备份或发给外部多模态大模型时按需转回 `data:image/...`。
 */
object MediaStore {
    const val PREFIX = "/api/media/"

    private val NAME_PATTERN = Regex("^[0-9a-f]{64}\\.(webp|jpg|png|gif|svg)$")

    /**
     * 扫描 JSON 文本里的媒体引用。Android 自带的 `org.json.JSONObject.toString()` 会把 `/` 转义成 `\/`，
     * 所以必须同时识别 `/api/media/...` 与 `\/api\/media\/...`，否则孤儿清理会误删仍在使用的图片。
     */
    private val JSON_REF_PATTERN = Regex("""(?:/|\\/)api(?:/|\\/)media(?:/|\\/)([0-9a-f]{64}\.(?:webp|jpg|png|gif|svg))""")

    private val SVG_COMMENT = Regex("<!--[\\s\\S]*?-->")
    private val SVG_DOCTYPE_INTERNAL = Regex("<!DOCTYPE\\b[^>]*\\[[\\s\\S]*?\\]\\s*>", RegexOption.IGNORE_CASE)
    private val SVG_DOCTYPE_SIMPLE = Regex("<!DOCTYPE\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val SVG_ENTITY_DECL = Regex("<!ENTITY\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val SVG_DANGEROUS_PAIRED = Regex(
        "<(script|foreignobject|iframe|object|embed|applet|handler|base|meta)\\b[^>]*>[\\s\\S]*?</\\1\\s*>",
        RegexOption.IGNORE_CASE
    )
    private val SVG_DANGEROUS_SINGLE = Regex(
        "<(script|foreignobject|iframe|object|embed|applet|handler|base|meta)\\b[^>]*/?>",
        RegexOption.IGNORE_CASE
    )
    private val SVG_EVENT_ATTR = Regex(
        """(?<=[\s/])on[a-z][a-z0-9_-]*\s*=\s*(?:"[^"]*"|'[^']*'|[^\s/>]+)""",
        RegexOption.IGNORE_CASE
    )
    private val SVG_UNSAFE_URI_ATTR = Regex(
        """(?<=[\s/])(?:xlink:)?(?:href|src|action|formaction)\s*=\s*(?:"\s*(?:javascript|vbscript|data\s*:\s*text/html|data\s*:\s*application/)[^"]*"|'\s*(?:javascript|vbscript|data\s*:\s*text/html|data\s*:\s*application/)[^']*'|[^\s/>]*(?:javascript|vbscript):[^\s/>]*)""",
        RegexOption.IGNORE_CASE
    )
    private val SVG_UNSAFE_INLINE = Regex(
        """(?:javascript|vbscript)\s*:|data\s*:\s*text/html|expression\s*\(|@import\b""",
        RegexOption.IGNORE_CASE
    )
    private val SVG_OPEN_TAG = Regex("^\\s*(?:<\\?xml\\b[^>]*\\?>\\s*)*<svg(?:\\s|>|/)", RegexOption.IGNORE_CASE)
    private val SVG_SELF_CLOSING = Regex("<svg\\b[^>]*/>\\s*$", RegexOption.IGNORE_CASE)
    private val HTML_ENTITY_DEC = Regex("&#(\\d+);?")
    private val HTML_ENTITY_HEX = Regex("&#x([0-9a-fA-F]+);?")
    private val SVG_RESIDUAL_TAG = Regex(
        "<\\s*(?:script|foreignobject|iframe|object|embed|applet|handler|base|meta)\\b|<!(?:doctype|entity)\\b",
        RegexOption.IGNORE_CASE
    )
    private val SVG_RESIDUAL_EVENT = Regex("""(?<=[\s/])on[a-z][a-z0-9_-]*\s*=""", RegexOption.IGNORE_CASE)

    /** 媒体 HTTP 响应安全头：统一防 MIME 嗅探，SVG 强制加沙箱 CSP 阻断脚本执行。 */
    fun mediaResponseHeaders(mime: String, etag: String): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Cache-Control"] = "public, max-age=31536000, immutable"
        headers["ETag"] = etag
        headers["X-Content-Type-Options"] = "nosniff"
        if (mime == "image/svg+xml") {
            headers["Content-Security-Policy"] = "default-src 'none'; style-src 'unsafe-inline'; sandbox"
        }
        return headers
    }

    /**
     * SVG 服务端二次清洗：多轮剥离危险标签、事件属性、危险协议与 DOCTYPE/ENTITY，
     * 解码字符实体复检残余风险，并校验必须为完整 `<svg>...</svg>` 或自闭合 `<svg .../>`。
     */
    fun sanitizeSvg(rawBytes: ByteArray, maxBytes: Int = 2_000_000): ByteArray {
        require(rawBytes.isNotEmpty() && rawBytes.size <= maxBytes) { "SVG 大小超出限制" }
        var text = rawBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
        require(!text.contains('\u0000')) { "SVG 包含非法控制字符" }
        repeat(4) {
            val before = text
            text = SVG_COMMENT.replace(text, "")
            text = SVG_DOCTYPE_INTERNAL.replace(text, "")
            text = SVG_DOCTYPE_SIMPLE.replace(text, "")
            text = SVG_ENTITY_DECL.replace(text, "")
            text = SVG_DANGEROUS_PAIRED.replace(text, "")
            text = SVG_DANGEROUS_SINGLE.replace(text, "")
            text = SVG_EVENT_ATTR.replace(text, "")
            text = SVG_UNSAFE_URI_ATTR.replace(text, "")
            text = SVG_UNSAFE_INLINE.replace(text, "")
            if (text == before) return@repeat
        }
        val cleaned = text.trim()
        val validStructure = SVG_OPEN_TAG.containsMatchIn(cleaned) &&
            (cleaned.endsWith("</svg>", ignoreCase = true) || SVG_SELF_CLOSING.containsMatchIn(cleaned))
        require(validStructure) { "不是有效的 SVG 图形" }
        val decodedProbe = decodeNumericEntities(cleaned)
        val compactProbe = buildString(decodedProbe.length) {
            for (ch in decodedProbe) if (ch.code >= 0x20 && ch != '\u007F') append(ch)
        }
        require(
            !SVG_RESIDUAL_TAG.containsMatchIn(decodedProbe) &&
                !SVG_RESIDUAL_EVENT.containsMatchIn(decodedProbe) &&
                !SVG_UNSAFE_INLINE.containsMatchIn(compactProbe)
        ) { "SVG 包含不安全内容" }
        val out = cleaned.toByteArray(Charsets.UTF_8)
        require(out.isNotEmpty() && out.size <= maxBytes) { "SVG 大小超出限制" }
        return out
    }

    private fun decodeNumericEntities(input: String): String {
        val afterHex = HTML_ENTITY_HEX.replace(input) { m ->
            val cp = m.groupValues[1].toIntOrNull(16)
            if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
        }
        return HTML_ENTITY_DEC.replace(afterHex) { m ->
            val cp = m.groupValues[1].toIntOrNull()
            if (cp != null && cp in 1..0x10FFFF) String(Character.toChars(cp)) else m.value
        }
    }

    fun isValidName(name: String): Boolean = NAME_PATTERN.matches(name)

    fun isMediaPath(value: String): Boolean {
        val trimmed = value.trim()
        return trimmed.startsWith(PREFIX) && NAME_PATTERN.matches(trimmed.substring(PREFIX.length))
    }

    /**
     * 兼容 Android API 21+ 与纯 JVM 单元测试的 Base64 解码：
     * `unitTests.isReturnDefaultValues = true` 下 `android.jar` 的空壳 `Base64.decode` 会返回 `null`，
     * 此时回退到 JVM 标准库 `java.util.Base64`。
     */
    @Suppress("NewApi")
    internal fun decodeBase64(raw: String): ByteArray {
        val clean = raw.trim()
        require(clean.isNotEmpty()) { "图片数据为空" }
        try {
            val decoded = android.util.Base64.decode(clean, android.util.Base64.DEFAULT)
            if (decoded != null) return decoded
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: Throwable) {
            // 纯 JVM 单测环境回退到 java.util.Base64
        }
        val compact = buildString(clean.length) {
            for (ch in clean) if (!ch.isWhitespace()) append(ch)
        }
        return java.util.Base64.getDecoder().decode(compact)
    }

    @Suppress("NewApi")
    internal fun encodeBase64(bytes: ByteArray): String {
        try {
            val encoded = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
            if (encoded != null) return encoded
        } catch (_: Throwable) {
            // 纯 JVM 单测环境回退到 java.util.Base64
        }
        return java.util.Base64.getEncoder().encodeToString(bytes)
    }

    /**
     * 解析 `data:image/(webp|jpeg|jpg|png|gif|svg+xml);base64,<payload>` 并按 SHA-256 原子落盘，
     * 返回 `/api/media/<sha256>.<ext>`。不用正则匹配整段大文本，避免百 KB 级字符串触发正则栈溢出。
     */
    fun saveDataUrl(dir: File, dataUrl: String, maxDecodedBytes: Int = 2_000_000): String {
        val trimmed = dataUrl.trim()
        val prefix = "data:image/"
        val marker = ";base64,"
        val markerIndex = trimmed.indexOf(marker, ignoreCase = true)
        require(trimmed.startsWith(prefix, ignoreCase = true) && markerIndex > prefix.length) { "图片格式不受支持" }
        val subtype = trimmed.substring(prefix.length, markerIndex).substringBefore(';').trim().lowercase(Locale.US)
        val ext = when (subtype) {
            "jpeg", "jpg" -> "jpg"
            "webp" -> "webp"
            "png" -> "png"
            "gif" -> "gif"
            "svg+xml" -> "svg"
            else -> throw IllegalArgumentException("不支持的图片格式：$subtype")
        }
        val payload = trimmed.substring(markerIndex + marker.length)
        val rawBytes = decodeBase64(payload)
        require(rawBytes.isNotEmpty() && rawBytes.size <= maxDecodedBytes) { "图片大小超出限制" }
        val bytes = if (ext == "svg") sanitizeSvg(rawBytes, maxDecodedBytes) else rawBytes
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(Locale.US, it) }
        val name = "$sha256.$ext"
        if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
            throw IllegalStateException("无法创建媒体目录")
        }
        val target = File(dir, name)
        if (!target.exists() || target.length() != bytes.size.toLong()) {
            val temp = File(dir, "$name.${UUID.randomUUID()}.tmp")
            try {
                temp.outputStream().use { out ->
                    out.write(bytes)
                    try { out.fd.sync() } catch (_: Exception) { }
                }
                if (!temp.renameTo(target)) {
                    // Windows 文件系统在目标已存在时 renameTo 可能返回 false
                    if (!target.exists() || target.length() != bytes.size.toLong()) {
                        target.delete()
                        if (!temp.renameTo(target)) temp.copyTo(target, overwrite = true)
                    }
                }
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
        return "$PREFIX$name"
    }

    /**
     * 归一化题目配图引用：本地媒体路径和合法外链原样保留，`data:image/` 自动转存成本地文件。
     */
    fun normalizeImageRef(
        dir: File,
        raw: String,
        maxDataUrlLen: Int = 900_000,
        maxDecodedBytes: Int = 650_000,
        label: String = "配图"
    ): String {
        val value = raw.trim()
        if (value.isEmpty()) return ""
        if (isMediaPath(value)) return value
        if ((value.startsWith("https://") || value.startsWith("http://")) && value.length <= 2048) return value
        if (value.startsWith("data:image/", ignoreCase = true) && value.length <= maxDataUrlLen) {
            return try {
                saveDataUrl(dir, value, maxDecodedBytes)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("${label}地址无效")
            }
        }
        throw IllegalArgumentException("${label}地址无效")
    }

    /** 严格按文件名白名单读取媒体字节与 MIME，彻底阻断目录穿越。 */
    fun readMedia(dir: File, name: String): Pair<ByteArray, String>? {
        if (!NAME_PATTERN.matches(name)) return null
        val file = File(dir, name)
        if (!file.isFile) return null
        val canonicalDir = try { dir.canonicalFile } catch (_: Exception) { return null }
        val canonicalFile = try { file.canonicalFile } catch (_: Exception) { return null }
        if (canonicalFile.parentFile != canonicalDir) return null
        val mime = when (name.substringAfterLast('.')) {
            "webp" -> "image/webp"
            "jpg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            else -> return null
        }
        val bytes = try { canonicalFile.readBytes() } catch (_: Exception) { return null }
        return bytes to mime
    }

    /**
     * 把 `/api/media/...` 还原成 `data:<mime>;base64,...`（用于整机备份导出、题库导出、送外部视觉模型批改）。
     * 非媒体路径原样返回；本地文件已丢失时返回空串。
     */
    fun toDataUrl(dir: File, ref: String): String {
        val trimmed = ref.trim()
        if (!isMediaPath(trimmed)) return ref
        val name = trimmed.substring(PREFIX.length)
        val (bytes, mime) = readMedia(dir, name) ?: return ""
        return "data:$mime;base64,${encodeBase64(bytes)}"
    }

    /** 导出题库 / 整机备份时把题目的本地媒体引用内联回 Data URL，使导出的 JSON 在其他设备上可独立导入。 */
    fun inlineQuestionMedia(dir: File, item: JSONObject): JSONObject {
        val copy = JSONObject(item.toString())
        val image = copy.optString("image")
        if (image.isNotEmpty()) {
            copy.put("image", toDataUrl(dir, image))
        }
        val images = copy.optJSONArray("images")
        if (images != null) {
            val inlinedImages = JSONArray()
            for (i in 0 until images.length()) {
                val raw = images.optString(i)
                if (raw.isEmpty()) continue
                val converted = toDataUrl(dir, raw)
                if (converted.isNotEmpty()) inlinedImages.put(converted)
            }
            copy.put("images", inlinedImages)
            if (copy.optString("image").isEmpty() && inlinedImages.length() > 0) {
                copy.put("image", inlinedImages.getString(0))
            }
        }
        val optionImages = copy.optJSONArray("optionImages")
        if (optionImages != null) {
            // 选项配图必须与选项下标一一对齐，空位或缺失文件保留为空字符串，不能压缩下标
            val inlinedOptions = JSONArray()
            for (i in 0 until optionImages.length()) {
                val raw = optionImages.optString(i)
                inlinedOptions.put(if (raw.isEmpty()) "" else toDataUrl(dir, raw))
            }
            copy.put("optionImages", inlinedOptions)
        }
        return copy
    }

    fun collectMediaNamesFromJson(raw: String, out: MutableSet<String>) {
        if (raw.isEmpty() || !raw.contains("media")) return
        for (match in JSON_REF_PATTERN.findAll(raw)) {
            out.add(match.groupValues[1])
        }
    }

    /** 清理不再被题库、批改记录或进行中任务引用的孤儿媒体文件，返回删除数量。 */
    fun pruneUnreferenced(dir: File, referenced: Set<String>): Int {
        if (!dir.exists()) return 0
        val files = dir.listFiles() ?: return 0
        var removed = 0
        val now = System.currentTimeMillis()
        for (file in files) {
            if (!file.isFile) continue
            val name = file.name
            if (NAME_PATTERN.matches(name) && name !in referenced) {
                if (file.delete()) removed++
            } else if (name.endsWith(".tmp") && now - file.lastModified() > 300_000L) {
                file.delete()
            }
        }
        return removed
    }
}
