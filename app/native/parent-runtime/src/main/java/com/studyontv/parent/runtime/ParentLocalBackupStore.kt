package com.studyontv.parent.runtime

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 家长端手机本地备份存储：
 * - 数据落盘在应用私有 filesDir/local-backups（GZIP 压缩），零额外系统权限、不受清理缓存影响；
 * - 供局域网与远程控制两条 WebView 路径共用，避免两套 origin 各自孤立；
 * - 支持单次/分片写入、分片读取、按设备滚动保留与一键导出分享。
 */
object ParentLocalBackupStore {
    const val ACTION_META = "localBackupMeta"
    const val ACTION_SET_CONFIG = "localBackupSetConfig"
    const val ACTION_SAVE = "localBackupSave"
    const val ACTION_SAVE_START = "localBackupSaveStart"
    const val ACTION_SAVE_CHUNK = "localBackupSaveChunk"
    const val ACTION_SAVE_FINISH = "localBackupSaveFinish"
    const val ACTION_SAVE_CANCEL = "localBackupSaveCancel"
    const val ACTION_READ = "localBackupRead"
    const val ACTION_DELETE = "localBackupDelete"
    const val ACTION_EXPORT = "localBackupExport"

    internal const val STORE_DIR_NAME = "local-backups"
    private const val STAGING_DIR_NAME = "staging"
    private const val INDEX_FILE_NAME = "index.json"
    private const val CONFIG_FILE_NAME = "config.json"

    const val MAX_PER_DEVICE = 5
    const val MAX_TOTAL = 15
    private const val MAX_SINGLE_RAW_BYTES = 32L * 1024L * 1024L
    private const val MAX_TOTAL_STORED_BYTES = 64L * 1024L * 1024L
    private const val MAX_CONCURRENT_SESSIONS = 4
    private const val SESSION_TTL_MS = 10L * 60L * 1000L
    private const val DEFAULT_INTERVAL_HOURS = 24
    private const val DEFAULT_READ_CHUNK_CHARS = 180_000
    private val ALLOWED_INTERVALS = setOf(24, 72, 168)
    private val SAFE_ID_RE = Regex("^[A-Za-z0-9_-]{4,64}$")

    private data class WriteSession(
        val id: String,
        val deviceKey: String,
        val deviceName: String,
        val auto: Boolean,
        val tempFile: File,
        val createdAt: Long,
        val createdAtMono: Long,
        var writtenBytes: Long = 0L
    )

    private val monoStartNano = System.nanoTime()

    private fun defaultMonotonicMs(): Long {
        val elapsed = try { android.os.SystemClock.elapsedRealtime() } catch (_: Throwable) { 0L }
        return if (elapsed > 0L) elapsed else ((System.nanoTime() - monoStartNano) / 1_000_000L) + 1_000L
    }

    private data class ReadCache(
        val id: String,
        val mtime: Long,
        val text: String
    )

    private val lock = Any()
    private val sessions = LinkedHashMap<String, WriteSession>()
    @Volatile private var readCache: ReadCache? = null

    fun isBackupAction(action: String): Boolean = action == ACTION_META ||
        action == ACTION_SET_CONFIG ||
        action == ACTION_SAVE ||
        action == ACTION_SAVE_START ||
        action == ACTION_SAVE_CHUNK ||
        action == ACTION_SAVE_FINISH ||
        action == ACTION_SAVE_CANCEL ||
        action == ACTION_READ ||
        action == ACTION_DELETE ||
        action == ACTION_EXPORT

    fun handleAction(context: Context, action: String, payloadJson: String): String {
        val root = File(context.filesDir, STORE_DIR_NAME)
        return handleActionInDir(root, context, action, payloadJson)
    }

    fun handleActionInDir(
        rootDir: File,
        context: Context?,
        action: String,
        payloadJson: String,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val payload = try {
            JSONObject(payloadJson.ifBlank { "{}" })
        } catch (_: Exception) {
            return errJson("invalid_json")
        }
        return when (action) {
            ACTION_META -> handleMeta(rootDir)
            ACTION_SET_CONFIG -> handleSetConfig(rootDir, payload, nowMs)
            ACTION_SAVE -> handleSingleSave(rootDir, payload, nowMs)
            ACTION_SAVE_START -> handleSaveStart(rootDir, payload, nowMs)
            ACTION_SAVE_CHUNK -> handleSaveChunk(payload)
            ACTION_SAVE_FINISH -> handleSaveFinish(rootDir, payload, nowMs)
            ACTION_SAVE_CANCEL -> handleSaveCancel(payload)
            ACTION_READ -> handleRead(rootDir, payload)
            ACTION_DELETE -> handleDelete(rootDir, payload)
            ACTION_EXPORT -> handleExport(rootDir, context, payload)
            else -> errJson("unsupported_action")
        }
    }

    private fun handleMeta(rootDir: File): String = synchronized(lock) {
        val items = loadIndexLocked(rootDir)
        val cfg = loadConfigLocked(rootDir)
        JSONObject()
            .put("ok", true)
            .put("handled", true)
            .put("storage", "app")
            .put("config", cfg)
            .put("items", itemsToJson(items))
            .toString()
    }

    private fun handleSetConfig(rootDir: File, payload: JSONObject, nowMs: Long): String = synchronized(lock) {
        rootDir.mkdirs()
        val cfg = loadConfigLocked(rootDir)
        if (payload.has("enabled")) cfg.put("enabled", payload.optBoolean("enabled", true))
        if (payload.has("intervalHours")) {
            val hours = payload.optInt("intervalHours", DEFAULT_INTERVAL_HOURS)
            cfg.put("intervalHours", if (hours in ALLOWED_INTERVALS) hours else DEFAULT_INTERVAL_HOURS)
        }
        val touchKey = payload.optString("touchDeviceKey").trim()
        if (touchKey.isNotEmpty()) {
            val checks = cfg.optJSONObject("lastCheckByDevice") ?: JSONObject().also { cfg.put("lastCheckByDevice", it) }
            checks.put(touchKey, payload.optLong("checkedAt", nowMs))
        }
        writeAtomicUtf8(File(rootDir, CONFIG_FILE_NAME), cfg.toString())
        JSONObject().put("ok", true).put("handled", true).put("config", cfg).toString()
    }

    private fun handleSingleSave(rootDir: File, payload: JSONObject, nowMs: Long): String {
        val jsonText = payload.optString("json")
        if (jsonText.isBlank()) return errJson("empty_backup")
        val bytes = jsonText.toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_SINGLE_RAW_BYTES) return errJson("backup_too_large")
        val deviceKey = normalizeDeviceKey(payload.optString("deviceKey"))
        val deviceName = normalizeDeviceName(payload.optString("deviceName"))
        val auto = payload.optBoolean("auto", false)
        return commitBackupBytes(rootDir, deviceKey, deviceName, auto, bytes, nowMs)
    }

    private fun handleSaveStart(rootDir: File, payload: JSONObject, nowMs: Long): String {
        val expired: List<WriteSession>
        val activeFiles: Set<String>
        val result = synchronized(lock) {
            expired = collectStaleSessionsLocked(nowMs)
            if (sessions.size >= MAX_CONCURRENT_SESSIONS) {
                activeFiles = sessions.values.map { it.tempFile.name }.toSet()
                return@synchronized errJson("too_many_sessions")
            }
            val staging = File(rootDir, STAGING_DIR_NAME).apply { mkdirs() }
            val id = "s_" + UUID.randomUUID().toString().replace("-", "").take(16)
            val tempFile = File(staging, "$id.part")
            sessions[id] = WriteSession(
                id = id,
                deviceKey = normalizeDeviceKey(payload.optString("deviceKey")),
                deviceName = normalizeDeviceName(payload.optString("deviceName")),
                auto = payload.optBoolean("auto", false),
                tempFile = tempFile,
                createdAt = nowMs,
                createdAtMono = defaultMonotonicMs()
            )
            activeFiles = sessions.values.map { it.tempFile.name }.toSet()
            JSONObject().put("ok", true).put("handled", true).put("id", id).toString()
        }
        // 在释放全局 lock 后再获取单会话锁删临时文件，避免与 handleSaveChunk 形成 AB-BA 死锁
        for (s in expired) {
            synchronized(s) {
                try { s.tempFile.delete() } catch (_: Throwable) { }
            }
        }
        cleanupOrphanStagingFiles(rootDir, activeFiles, nowMs)
        return result
    }

    private fun handleSaveChunk(payload: JSONObject): String {
        val id = payload.optString("id").trim()
        val chunk = payload.optString("chunk")
        if (id.isEmpty() || chunk.isEmpty()) return errJson("invalid_chunk")
        val bytes = chunk.toByteArray(Charsets.UTF_8)
        val session = synchronized(lock) { sessions[id] } ?: return errJson("session_not_found")
        var removeAfter = false
        val resp = synchronized(session) {
            if (session.writtenBytes + bytes.size > MAX_SINGLE_RAW_BYTES) {
                removeAfter = true
                try { session.tempFile.delete() } catch (_: Throwable) { }
                return@synchronized errJson("backup_too_large")
            }
            try {
                FileOutputStream(session.tempFile, true).use { it.write(bytes) }
                session.writtenBytes += bytes.size
                JSONObject().put("ok", true).put("handled", true).put("written", session.writtenBytes).toString()
            } catch (e: Exception) {
                removeAfter = true
                try { session.tempFile.delete() } catch (_: Throwable) { }
                errJson(e.message ?: "write_failed")
            }
        }
        if (removeAfter) {
            synchronized(lock) {
                if (sessions[id] === session) sessions.remove(id)
            }
        }
        return resp
    }

    private fun handleSaveFinish(rootDir: File, payload: JSONObject, nowMs: Long): String {
        val id = payload.optString("id").trim()
        val session = synchronized(lock) { sessions.remove(id) } ?: return errJson("session_not_found")
        val bytes = synchronized(session) {
            try {
                if (!session.tempFile.isFile || session.tempFile.length() <= 0L) return errJson("empty_backup")
                if (session.tempFile.length() > MAX_SINGLE_RAW_BYTES) return errJson("backup_too_large")
                session.tempFile.readBytes()
            } catch (e: Exception) {
                return errJson(e.message ?: "save_failed")
            } finally {
                try { session.tempFile.delete() } catch (_: Throwable) { }
            }
        }
        return try {
            commitBackupBytes(rootDir, session.deviceKey, session.deviceName, session.auto, bytes, nowMs)
        } catch (e: Exception) {
            errJson(e.message ?: "save_failed")
        }
    }

    private fun handleSaveCancel(payload: JSONObject): String {
        val id = payload.optString("id").trim()
        val session = synchronized(lock) { sessions.remove(id) }
        if (session != null) {
            synchronized(session) {
                try { session.tempFile.delete() } catch (_: Throwable) { }
            }
        }
        return JSONObject().put("ok", true).put("handled", true).toString()
    }

    private fun commitBackupBytes(
        rootDir: File,
        deviceKey: String,
        deviceName: String,
        auto: Boolean,
        rawBytes: ByteArray,
        nowMs: Long
    ): String {
        val parsed = try {
            JSONObject(String(rawBytes, Charsets.UTF_8))
        } catch (_: Exception) {
            return errJson("invalid_backup_json")
        }
        val (childrenCount, questionsCount) = extractCounts(parsed)
        val fingerprint = canonicalFingerprint(parsed)

        return synchronized(lock) {
            rootDir.mkdirs()
            val items = loadIndexLocked(rootDir).toMutableList()
            val cfg = loadConfigLocked(rootDir)
            val checks = cfg.optJSONObject("lastCheckByDevice") ?: JSONObject().also { cfg.put("lastCheckByDevice", it) }
            checks.put(deviceKey, nowMs)

            if (auto) {
                val latestSameDevice = items.firstOrNull { it.optString("deviceKey") == deviceKey }
                if (latestSameDevice != null && latestSameDevice.optString("fingerprint") == fingerprint) {
                    latestSameDevice.put("updatedAt", nowMs)
                    if (deviceName.isNotEmpty()) latestSameDevice.put("deviceName", deviceName)
                    writeAtomicUtf8(File(rootDir, INDEX_FILE_NAME), itemsToJson(items).toString())
                    writeAtomicUtf8(File(rootDir, CONFIG_FILE_NAME), cfg.toString())
                    return@synchronized JSONObject()
                        .put("ok", true)
                        .put("handled", true)
                        .put("deduplicated", true)
                        .put("item", latestSameDevice)
                        .toString()
                }
            }

            val id = "bkp_${nowMs}_${UUID.randomUUID().toString().replace("-", "").take(6)}"
            val target = snapshotFile(rootDir, id) ?: return@synchronized errJson("invalid_id")
            val tmp = File(rootDir, "$id.json.gz.tmp")
            try {
                FileOutputStream(tmp).use { fos ->
                    GZIPOutputStream(fos).use { gz -> gz.write(rawBytes) }
                }
                replaceFileAtomic(tmp, target)
            } catch (e: Exception) {
                try { tmp.delete() } catch (_: Throwable) { }
                return@synchronized errJson(e.message ?: "compress_failed")
            }

            val entry = JSONObject()
                .put("id", id)
                .put("deviceKey", deviceKey)
                .put("deviceName", deviceName)
                .put("createdAt", nowMs)
                .put("updatedAt", nowMs)
                .put("auto", auto)
                .put("childrenCount", childrenCount)
                .put("questionsCount", questionsCount)
                .put("rawBytes", rawBytes.size.toLong())
                .put("storedBytes", target.length())
                .put("fingerprint", fingerprint)

            items.add(0, entry)
            val kept = pruneItemsLocked(rootDir, items)
            writeAtomicUtf8(File(rootDir, INDEX_FILE_NAME), itemsToJson(kept).toString())
            writeAtomicUtf8(File(rootDir, CONFIG_FILE_NAME), cfg.toString())
            JSONObject()
                .put("ok", true)
                .put("handled", true)
                .put("deduplicated", false)
                .put("item", entry)
                .toString()
        }
    }

    private fun handleRead(rootDir: File, payload: JSONObject): String {
        val id = payload.optString("id").trim()
        val file = snapshotFile(rootDir, id) ?: return errJson("invalid_id")
        if (!file.isFile) return errJson("not_found")
        val offset = payload.optInt("offset", 0).coerceAtLeast(0)
        val length = payload.optInt("length", DEFAULT_READ_CHUNK_CHARS).coerceIn(1024, 512_000)
        val text = try {
            loadDecompressedText(id, file)
        } catch (e: Exception) {
            return errJson(e.message ?: "read_failed")
        }
        val total = text.length
        val start = offset.coerceAtMost(total)
        val end = (start + length).coerceAtMost(total)
        val chunk = text.substring(start, end)
        val done = end >= total
        if (done) readCache = null
        return JSONObject()
            .put("ok", true)
            .put("handled", true)
            .put("chunk", chunk)
            .put("nextOffset", end)
            .put("totalChars", total)
            .put("done", done)
            .toString()
    }

    private fun handleDelete(rootDir: File, payload: JSONObject): String = synchronized(lock) {
        val id = payload.optString("id").trim()
        val file = snapshotFile(rootDir, id) ?: return errJson("invalid_id")
        val items = loadIndexLocked(rootDir).filterNot { it.optString("id") == id }
        try { file.delete() } catch (_: Throwable) { }
        if (readCache?.id == id) readCache = null
        writeAtomicUtf8(File(rootDir, INDEX_FILE_NAME), itemsToJson(items).toString())
        JSONObject().put("ok", true).put("handled", true).toString()
    }

    private fun handleExport(rootDir: File, context: Context?, payload: JSONObject): String {
        val ctx = context ?: return errJson("no_context")
        val id = payload.optString("id").trim()
        val file = snapshotFile(rootDir, id) ?: return errJson("invalid_id")
        if (!file.isFile) return errJson("not_found")
        val meta = synchronized(lock) { loadIndexLocked(rootDir).firstOrNull { it.optString("id") == id } }
        val ts = meta?.optLong("createdAt", System.currentTimeMillis()) ?: System.currentTimeMillis()
        val ymd = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date(ts))
        val safeName = ParentFileExporter.sanitizeFileName("studyontv-backup-$ymd.json")
        val stagingDir = File(ctx.cacheDir, "exports-staging").apply { mkdirs() }
        val tempJson = File(stagingDir, "local-exp-${System.currentTimeMillis()}.json")
        return try {
            gunzipToFile(file, tempJson)
            ParentFileExporter.saveAndShareFile(ctx, safeName, "application/json", tempJson, share = true).toString()
        } catch (e: Exception) {
            errJson(e.message ?: "export_failed")
        } finally {
            try { tempJson.delete() } catch (_: Throwable) { }
        }
    }

    private fun loadDecompressedText(id: String, file: File): String {
        val mtime = file.lastModified()
        readCache?.let { cached ->
            if (cached.id == id && cached.mtime == mtime) return cached.text
        }
        val out = ByteArrayOutputStream()
        FileInputStream(file).use { fis ->
            GZIPInputStream(fis).use { gz ->
                val buf = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val n = gz.read(buf)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_SINGLE_RAW_BYTES) throw IllegalStateException("backup_too_large")
                    out.write(buf, 0, n)
                }
            }
        }
        val text = out.toString("UTF-8")
        readCache = ReadCache(id, mtime, text)
        return text
    }

    private fun gunzipToFile(sourceGz: File, target: File) {
        FileInputStream(sourceGz).use { fis ->
            GZIPInputStream(fis).use { gz ->
                FileOutputStream(target).use { out ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = gz.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_SINGLE_RAW_BYTES) throw IllegalStateException("backup_too_large")
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    private fun pruneItemsLocked(rootDir: File, rawItems: List<JSONObject>): List<JSONObject> {
        val sorted = rawItems.sortedByDescending { it.optLong("createdAt", 0L) }
        val perDeviceCount = HashMap<String, Int>()
        val kept = ArrayList<JSONObject>()
        val removed = ArrayList<JSONObject>()
        var totalStored = 0L

        for (item in sorted) {
            val key = item.optString("deviceKey")
            val devCount = perDeviceCount[key] ?: 0
            val stored = item.optLong("storedBytes", 0L).coerceAtLeast(0L)
            val overPerDevice = devCount >= MAX_PER_DEVICE
            val overTotal = kept.size >= MAX_TOTAL
            val overBytes = kept.isNotEmpty() && totalStored + stored > MAX_TOTAL_STORED_BYTES
            if (overPerDevice || overTotal || overBytes) {
                removed.add(item)
            } else {
                kept.add(item)
                perDeviceCount[key] = devCount + 1
                totalStored += stored
            }
        }
        for (item in removed) {
            val f = snapshotFile(rootDir, item.optString("id"))
            if (f != null) try { f.delete() } catch (_: Throwable) { }
        }
        return kept
    }

    private fun loadIndexLocked(rootDir: File): List<JSONObject> {
        val file = File(rootDir, INDEX_FILE_NAME)
        if (!file.isFile) return emptyList()
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val f = snapshotFile(rootDir, obj.optString("id"))
                if (f != null && f.isFile) out.add(obj)
            }
            out.sortedByDescending { it.optLong("createdAt", 0L) }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadConfigLocked(rootDir: File): JSONObject {
        val file = File(rootDir, CONFIG_FILE_NAME)
        val raw = if (file.isFile) {
            try { JSONObject(file.readText(Charsets.UTF_8)) } catch (_: Exception) { JSONObject() }
        } else JSONObject()
        val hours = raw.optInt("intervalHours", DEFAULT_INTERVAL_HOURS)
        return JSONObject()
            .put("enabled", raw.optBoolean("enabled", true))
            .put("intervalHours", if (hours in ALLOWED_INTERVALS) hours else DEFAULT_INTERVAL_HOURS)
            .put("lastCheckByDevice", raw.optJSONObject("lastCheckByDevice") ?: JSONObject())
    }

    private fun itemsToJson(items: List<JSONObject>): JSONArray {
        val arr = JSONArray()
        for (item in items) arr.put(item)
        return arr
    }

    private fun snapshotFile(rootDir: File, rawId: String): File? {
        if (!SAFE_ID_RE.matches(rawId)) return null
        val file = File(rootDir, "$rawId.json.gz")
        val canonicalRoot = rootDir.canonicalPath
        val canonicalFile = file.canonicalPath
        if (!canonicalFile.startsWith(canonicalRoot + File.separator)) return null
        return file
    }

    private fun extractCounts(backup: JSONObject): Pair<Int, Int> {
        val root = backup.optJSONObject("backup") ?: backup
        val children = root.optJSONArray("children")?.length() ?: 1
        val questions = root.optJSONArray("questions")?.length()
            ?: root.optJSONArray("items")?.length()
            ?: 0
        return children to questions
    }

    internal fun canonicalFingerprint(backup: JSONObject): String {
        val sb = StringBuilder(2048)
        appendCanonical(sb, backup, isTopLevel = true)
        val digest = MessageDigest.getInstance("SHA-256").digest(sb.toString().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun appendCanonical(sb: StringBuilder, value: Any?, isTopLevel: Boolean = false) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is JSONObject -> {
                sb.append('{')
                val keys = ArrayList<String>()
                val iter = value.keys()
                while (iter.hasNext()) {
                    val k = iter.next()
                    if (isTopLevel && (k == "exportedAt" || k == "generatedAt")) continue
                    keys.add(k)
                }
                keys.sort()
                for (i in keys.indices) {
                    if (i > 0) sb.append(',')
                    val k = keys[i]
                    sb.append(JSONObject.quote(k)).append(':')
                    appendCanonical(sb, value.opt(k), isTopLevel = false)
                }
                sb.append('}')
            }
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    appendCanonical(sb, value.opt(i), isTopLevel = false)
                }
                sb.append(']')
            }
            is String -> sb.append(JSONObject.quote(value))
            else -> sb.append(value.toString())
        }
    }

    private fun normalizeDeviceKey(raw: String): String =
        raw.trim().ifEmpty { "default" }.take(96)

    private fun normalizeDeviceName(raw: String): String =
        raw.trim().ifEmpty { "StudyOnTV" }.take(64)

    private fun collectStaleSessionsLocked(nowMs: Long): List<WriteSession> {
        val nowMono = defaultMonotonicMs()
        val expired = ArrayList<WriteSession>()
        val it = sessions.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            val s = entry.value
            val expiredByMono = nowMono >= s.createdAtMono && nowMono - s.createdAtMono > SESSION_TTL_MS
            val expiredByWall = nowMs < s.createdAt || nowMs - s.createdAt > SESSION_TTL_MS
            if (expiredByMono || expiredByWall) {
                expired.add(s)
                it.remove()
            }
        }
        return expired
    }

    private fun cleanupOrphanStagingFiles(rootDir: File, activeFileNames: Set<String>, nowMs: Long) {
        val staging = File(rootDir, STAGING_DIR_NAME)
        val files = staging.listFiles() ?: return
        for (f in files) {
            if (!f.isFile || !f.name.endsWith(".part") || f.name in activeFileNames) continue
            if (nowMs - f.lastModified() > SESSION_TTL_MS) {
                try { f.delete() } catch (_: Throwable) { }
            }
        }
    }

    private fun writeAtomicUtf8(target: File, text: String) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        replaceFileAtomic(tmp, target)
    }

    private fun replaceFileAtomic(tmp: File, target: File) {
        if (tmp.renameTo(target)) return
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    private fun errJson(code: String): String =
        JSONObject().put("ok", false).put("handled", true).put("error", code).toString()
}
