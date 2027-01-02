package com.studyontv.tv

import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 手机 / 平板受控端本机家长管理页的文件导出与快速分享器：
 * 仅在家长验证通过的 `ParentActivity` 桥接中开放，落盘至 `下载/StudyOnTV/` 并拉起系统分享面板，
 * 拉起前放行 `GateService` 系统页白名单避免管控遮挡分享弹窗。
 */
internal object DeviceFileExporter {
    const val ACTION_EXPORT_FILE = "exportFile"
    const val ACTION_EXPORT_START = "exportFileStart"
    const val ACTION_EXPORT_CHUNK = "exportFileChunk"
    const val ACTION_EXPORT_FINISH = "exportFileFinish"
    const val ACTION_EXPORT_CANCEL = "exportFileCancel"

    private const val STAGING_DIR = "exports-staging"
    private const val MAX_EXPORT_BYTES = 64L * 1024L * 1024L
    private const val MAX_CONCURRENT_SESSIONS = 4
    private const val SESSION_TTL_MS = 10L * 60L * 1000L
    private const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    private const val MAX_CACHED_FILES = 16

    private val ALLOWED_EXTENSIONS = setOf(
        "zip", "json", "md", "txt", "jpg", "jpeg", "png",
        "pdf", "csv", "html", "docx", "mp3", "wav", "m4a"
    )
    private val INVALID_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+")

    private data class ExportSession(
        val id: String,
        val fileName: String,
        val tempFile: File,
        val createdAt: Long,
        var writtenBytes: Long = 0L
    )

    private val sessionsLock = Any()
    private val sessions = LinkedHashMap<String, ExportSession>()

    fun handleAction(activity: Activity, action: String, payloadJson: String): String {
        val payload = try {
            JSONObject(payloadJson.ifBlank { "{}" })
        } catch (_: Exception) {
            return errJson("invalid_json")
        }
        return when (action) {
            ACTION_EXPORT_FILE -> handleSingleShot(activity, payload)
            ACTION_EXPORT_START -> handleStart(activity, payload)
            ACTION_EXPORT_CHUNK -> handleChunk(payload)
            ACTION_EXPORT_FINISH -> handleFinish(activity, payload)
            ACTION_EXPORT_CANCEL -> handleCancel(payload)
            else -> errJson("unsupported_action")
        }
    }

    internal fun sanitizeFileName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val stripped = INVALID_NAME_CHARS.replace(base, "-")
            .replace("..", "_")
            .trim('.', ' ', '-')
        val dotIdx = stripped.lastIndexOf('.')
        val rawStem = if (dotIdx > 0) stripped.substring(0, dotIdx) else stripped
        val rawExt = if (dotIdx > 0 && dotIdx < stripped.length - 1) {
            stripped.substring(dotIdx + 1).lowercase(Locale.US)
        } else {
            ""
        }
        val ext = if (rawExt in ALLOWED_EXTENSIONS) rawExt else "txt"
        val cleanStem = rawStem.trim('.', ' ', '-').ifEmpty { "studyontv-export" }
        val maxStemLen = (96 - ext.length - 1).coerceAtLeast(8)
        val stem = (if (cleanStem.length > maxStemLen) cleanStem.substring(0, maxStemLen) else cleanStem)
            .trimEnd('.', ' ', '-')
            .ifEmpty { "studyontv-export" }
        return "$stem.$ext"
    }

    private fun resolveMediaStoreMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
        "zip" -> "application/zip"
        "json" -> "application/json"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "txt" -> "text/plain"
        "pdf" -> "application/pdf"
        "csv" -> "text/csv"
        "html" -> "text/html"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        else -> "application/octet-stream"
    }

    private fun resolveShareMime(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase(Locale.US)) {
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "zip" -> "application/zip"
        "pdf" -> "application/pdf"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a" -> "audio/mp4"
        else -> "application/octet-stream"
    }

    private fun b64Val(c: Char): Int = when (c) {
        in 'A'..'Z' -> c.code - 'A'.code
        in 'a'..'z' -> c.code - 'a'.code + 26
        in '0'..'9' -> c.code - '0'.code + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    private fun decodeBase64(raw: String): ByteArray? {
        val clean = StringBuilder(raw.length)
        for (ch in raw) if (!ch.isWhitespace()) clean.append(ch)
        val len = clean.length
        if (len == 0) return ByteArray(0)
        if (len % 4 != 0) return null
        val pad = when {
            clean[len - 1] == '=' && clean[len - 2] == '=' -> 2
            clean[len - 1] == '=' -> 1
            else -> 0
        }
        val out = ByteArray((len / 4) * 3 - pad)
        var outIdx = 0
        var i = 0
        while (i < len) {
            val v0 = b64Val(clean[i]); val v1 = b64Val(clean[i + 1])
            val c2 = clean[i + 2]; val c3 = clean[i + 3]
            val v2 = if (c2 == '=' && i + 4 == len) 0 else b64Val(c2)
            val v3 = if (c3 == '=' && i + 4 == len) 0 else b64Val(c3)
            if (v0 < 0 || v1 < 0 || v2 < 0 || v3 < 0 || (c2 == '=' && c3 != '=')) return null
            val triple = (v0 shl 18) or (v1 shl 12) or (v2 shl 6) or v3
            out[outIdx++] = ((triple ushr 16) and 0xFF).toByte()
            if (outIdx < out.size) out[outIdx++] = ((triple ushr 8) and 0xFF).toByte()
            if (outIdx < out.size) out[outIdx++] = (triple and 0xFF).toByte()
            i += 4
        }
        return out
    }

    private fun handleSingleShot(activity: Activity, payload: JSONObject): String {
        val name = sanitizeFileName(payload.optString("filename"))
        val share = payload.optBoolean("share", true)
        val bytes = decodeBase64(payload.optString("base64")) ?: return errJson("invalid_base64")
        if (bytes.size.toLong() > MAX_EXPORT_BYTES) return errJson("file_too_large")
        val stagingDir = File(activity.cacheDir, STAGING_DIR).apply { mkdirs() }
        val tempFile = File(stagingDir, "single-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}.part")
        return try {
            tempFile.writeBytes(bytes)
            saveAndShareFile(activity, name, tempFile, share).toString()
        } catch (e: Exception) {
            errJson(e.message ?: "export_failed")
        } finally {
            try { tempFile.delete() } catch (_: Throwable) { }
        }
    }

    private fun handleStart(context: Context, payload: JSONObject): String {
        val name = sanitizeFileName(payload.optString("filename"))
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        val stagingDir = File(context.cacheDir, STAGING_DIR).apply { mkdirs() }
        val tempFile = File(stagingDir, "$id.part")
        synchronized(sessionsLock) {
            pruneStaleSessionsLocked()
            while (sessions.size >= MAX_CONCURRENT_SESSIONS) {
                val oldest = sessions.keys.firstOrNull() ?: break
                sessions.remove(oldest)?.tempFile?.delete()
            }
            sessions[id] = ExportSession(id, name, tempFile, System.currentTimeMillis())
        }
        return JSONObject().put("ok", true).put("handled", true).put("id", id).toString()
    }

    private fun handleChunk(payload: JSONObject): String {
        val id = payload.optString("id").trim()
        val bytes = decodeBase64(payload.optString("base64")) ?: return errJson("invalid_base64")
        synchronized(sessionsLock) {
            val active = sessions[id] ?: return errJson("session_not_found")
            if (active.writtenBytes + bytes.size > MAX_EXPORT_BYTES) {
                sessions.remove(id)?.tempFile?.delete()
                return errJson("file_too_large")
            }
            try {
                FileOutputStream(active.tempFile, true).use { it.write(bytes) }
            } catch (e: Exception) {
                sessions.remove(id)?.tempFile?.delete()
                return errJson(e.message ?: "write_failed")
            }
            active.writtenBytes += bytes.size
        }
        return JSONObject().put("ok", true).put("handled", true).toString()
    }

    private fun handleFinish(activity: Activity, payload: JSONObject): String {
        val id = payload.optString("id").trim()
        val share = payload.optBoolean("share", true)
        val session = synchronized(sessionsLock) { sessions.remove(id) } ?: return errJson("session_not_found")
        return try {
            if (!session.tempFile.isFile) return errJson("empty_file")
            saveAndShareFile(activity, session.fileName, session.tempFile, share).toString()
        } catch (e: Exception) {
            errJson(e.message ?: "export_failed")
        } finally {
            try { session.tempFile.delete() } catch (_: Throwable) { }
        }
    }

    private fun handleCancel(payload: JSONObject): String {
        val id = payload.optString("id").trim()
        synchronized(sessionsLock) { sessions.remove(id)?.tempFile?.delete() }
        return JSONObject().put("ok", true).put("handled", true).toString()
    }

    private fun pruneStaleSessionsLocked() {
        val now = System.currentTimeMillis()
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (now - entry.value.createdAt > SESSION_TTL_MS) {
                try { entry.value.tempFile.delete() } catch (_: Throwable) { }
                it.remove()
            }
        }
    }

    private fun saveAndShareFile(activity: Activity, safeName: String, sourceFile: File, share: Boolean): JSONObject {
        val mediaUri = saveToDownloadsMediaStore(activity, safeName, sourceFile)
        val legacySavedPath = if (mediaUri == null && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            try {
                val base = activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
                if (base != null) {
                    val dir = File(base, "StudyOnTV").apply { mkdirs() }
                    val dest = File(dir, safeName)
                    sourceFile.copyTo(dest, overwrite = true)
                    dest.absolutePath
                } else ""
            } catch (_: Throwable) {
                ""
            }
        } else ""
        val saved = mediaUri != null || legacySavedPath.isNotEmpty()
        val savedPath = if (mediaUri != null) "Download/StudyOnTV/$safeName" else legacySavedPath
        val exportsDir = File(activity.cacheDir, ApkProvider.EXPORTS_DIR).apply { mkdirs() }
        pruneCachedExports(exportsDir)
        val cached = File(exportsDir, safeName)
        val providerUri = try {
            sourceFile.copyTo(cached, overwrite = true)
            ApkProvider.exportUriFor(activity, cached)
        } catch (_: Throwable) {
            null
        }
        val shareUri = providerUri ?: mediaUri
        if (share && shareUri != null) {
            AdminAuth.markVerified()
            try { GateService.openingSystemPage(parentAuthorized = true) } catch (_: Exception) { }
            val send = Intent(Intent.ACTION_SEND).apply {
                type = resolveShareMime(safeName)
                putExtra(Intent.EXTRA_STREAM, shareUri)
                putExtra(Intent.EXTRA_SUBJECT, safeName)
                putExtra(Intent.EXTRA_TITLE, safeName)
                clipData = ClipData.newUri(activity.contentResolver, safeName, shareUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, safeName).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val launched = runOnMainSync {
                try {
                    activity.startActivity(chooser)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
            if (launched) {
                return JSONObject()
                    .put("ok", true)
                    .put("handled", true)
                    .put("mode", "shared")
                    .put("saved", saved)
                    .put("savedPath", savedPath)
                    .put("filename", safeName)
            }
        }
        if (saved) {
            return JSONObject()
                .put("ok", true)
                .put("handled", true)
                .put("mode", "saved")
                .put("saved", true)
                .put("savedPath", savedPath)
                .put("filename", safeName)
        }
        return JSONObject()
            .put("ok", false)
            .put("handled", false)
            .put("error", "storage_unavailable")
    }

    private fun saveToDownloadsMediaStore(context: Context, safeName: String, sourceFile: File): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
            put(MediaStore.MediaColumns.MIME_TYPE, resolveMediaStoreMime(safeName))
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/StudyOnTV")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = try {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
        } catch (_: Throwable) {
            null
        } ?: return null
        return try {
            val out = resolver.openOutputStream(uri) ?: throw IllegalStateException("openOutputStream null")
            sourceFile.inputStream().use { input -> out.use { output -> input.copyTo(output) } }
            val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, ready, null, null)
            uri
        } catch (_: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) { }
            null
        }
    }

    private fun pruneCachedExports(dir: File) {
        val now = System.currentTimeMillis()
        val files = dir.listFiles()?.filter { it.isFile } ?: return
        val kept = ArrayList<File>()
        for (f in files) {
            if (now - f.lastModified() > CACHE_TTL_MS) {
                try { f.delete() } catch (_: Throwable) { }
            } else {
                kept.add(f)
            }
        }
        if (kept.size > MAX_CACHED_FILES) {
            kept.sortBy { it.lastModified() }
            for (i in 0 until kept.size - MAX_CACHED_FILES) {
                try { kept[i].delete() } catch (_: Throwable) { }
            }
        }
    }

    private fun runOnMainSync(block: () -> Boolean): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val ok = AtomicBoolean(false)
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                ok.set(block())
            } finally {
                latch.countDown()
            }
        }
        latch.await(3, TimeUnit.SECONDS)
        return ok.get()
    }

    private fun errJson(code: String): String =
        JSONObject().put("ok", false).put("handled", false).put("error", code).toString()
}
