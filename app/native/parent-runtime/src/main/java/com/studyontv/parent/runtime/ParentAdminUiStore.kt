package com.studyontv.parent.runtime

import android.content.Context
import com.studyontv.parent.host.ParentHostBridge
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

/**
 * 家长端手机本地常驻 Web 面板存储与按 `uiHash` 增量更新器。
 *
 * 远程连接打开控制台时直接从手机本地磁盘提供 `/admin/` 与静态资源，实现中继静态流量归零；
 * 仅在 `admin-meta.json` 报告新 `uiHash` 时由手机自身网络直连 CDN 拉取并校验 SHA-256 后原子切换。
 * EU 仅本地隐私版（localOnly = true）严禁外联拉取。
 */
object ParentAdminUiStore {
    const val DIR_NAME = "sotv-admin-ui"
    private const val ACTIVE_FILE = "active.json"
    private const val META_TTL_MS = 15L * 60L * 1000L
    private const val FORCE_COOLDOWN_MS = 60L * 1000L
    private const val MAX_ZIP_BYTES = 3_800_000
    private const val MAX_EXTRACT_FILES = 256
    private const val MAX_EXTRACT_TOTAL_BYTES = 12 * 1024 * 1024L

    private val UI_HASH_RE = Regex("^[a-f0-9]{8,32}$")
    private val ZIP_FILE_RE = Regex("^admin-ui-[a-f0-9]{8,32}\\.zip$")
    private val SHA256_RE = Regex("^[a-f0-9]{64}$")

    val CDN_BASES = listOf(
        "https://cdn.jsdelivr.net/gh/chadyi/StudyOnTV@admin-dist",
        "https://fastly.jsdelivr.net/gh/chadyi/StudyOnTV@admin-dist",
        "https://gcore.jsdelivr.net/gh/chadyi/StudyOnTV@admin-dist",
        "https://raw.githubusercontent.com/chadyi/StudyOnTV/admin-dist"
    )

    private const val NOOP_SW_JS =
        "self.addEventListener('install',function(){self.skipWaiting();});" +
            "self.addEventListener('activate',function(e){e.waitUntil(self.registration.unregister());});"

    data class LocalAsset(
        val status: Int,
        val contentType: String,
        val body: ByteArray,
        val cacheControl: String
    )

    data class BundleMeta(
        val uiHash: String,
        val file: String,
        val sha256: String,
        val size: Int
    )

    private val syncLock = Any()
    private val pinLock = Any()
    private val pinnedHashes = HashMap<String, Int>()
    private val inFlightLatchRef = AtomicReference<CountDownLatch?>(null)
    private val monoStartNano = System.nanoTime()

    private fun defaultMonotonicMs(): Long {
        val elapsed = try { android.os.SystemClock.elapsedRealtime() } catch (_: Throwable) { 0L }
        return if (elapsed > 0L) elapsed else ((System.nanoTime() - monoStartNano) / 1_000_000L) + 1_000L
    }

    var monotonicMsProvider: () -> Long = { defaultMonotonicMs() }

    @Volatile private var lastSyncAt: Long = 0L
    @Volatile private var cachedActiveHash: String? = null

    fun rootDir(context: Context): File = File(context.filesDir, DIR_NAME)

    fun activeHash(context: Context): String = activeHashIn(rootDir(context))

    fun activeHashIn(baseDir: File): String {
        val mem = cachedActiveHash
        if (!mem.isNullOrEmpty() && File(File(baseDir, mem), "index.html").isFile) {
            return mem
        }
        val file = File(baseDir, ACTIVE_FILE)
        if (!file.isFile) return ""
        return try {
            val hash = JSONObject(file.readText(Charsets.UTF_8)).optString("uiHash").trim()
            if (UI_HASH_RE.matches(hash) && File(File(baseDir, hash), "index.html").isFile) {
                cachedActiveHash = hash
                hash
            } else ""
        } catch (_: Exception) {
            ""
        }
    }

    /** 拦截在家长端 WebView 内无意义的 PWA / 图标请求，彻底消除跨中继反复拉取图标的流量浪费。 */
    fun shortCircuitPwaAsset(rawTarget: String): LocalAsset? {
        val pathOnly = rawTarget.substringBefore('?').trim()
        return when {
            pathOnly == "/admin/manifest.webmanifest" -> LocalAsset(
                status = 200,
                contentType = "application/manifest+json; charset=utf-8",
                body = "{}".toByteArray(Charsets.UTF_8),
                cacheControl = "public, max-age=86400"
            )
            pathOnly == "/admin/sw.js" -> LocalAsset(
                status = 200,
                contentType = "application/javascript; charset=utf-8",
                body = NOOP_SW_JS.toByteArray(Charsets.UTF_8),
                cacheControl = "no-store"
            )
            pathOnly == "/favicon.ico" || pathOnly.startsWith("/admin/icons/") -> LocalAsset(
                status = 204,
                contentType = "image/png",
                body = ByteArray(0),
                cacheControl = "public, max-age=31536000, immutable"
            )
            else -> null
        }
    }

    fun pinActiveHash(context: Context): String {
        val baseDir = rootDir(context)
        return synchronized(pinLock) {
            val h = activeHashIn(baseDir)
            if (h.isNotEmpty()) {
                pinnedHashes[h] = (pinnedHashes[h] ?: 0) + 1
            }
            h
        }
    }

    fun unpinHash(context: Context, hash: String) {
        if (hash.isEmpty()) return
        val baseDir = rootDir(context)
        val shouldCleanup = synchronized(pinLock) {
            val next = (pinnedHashes[hash] ?: 0) - 1
            if (next <= 0) {
                pinnedHashes.remove(hash)
                true
            } else {
                pinnedHashes[hash] = next
                false
            }
        }
        if (shouldCleanup) {
            val active = activeHashIn(baseDir)
            if (active.isNotEmpty() && active != hash) {
                cleanupOldVersions(baseDir, keepHash = active)
            }
        }
    }

    /** 直接从手机本地磁盘读取 `/admin/` 与静态资源；本地尚未就绪时返回 null，交由隧道兜底。 */
    fun readAsset(context: Context, rawTarget: String, preferredHash: String = ""): LocalAsset? =
        readAssetFrom(rootDir(context), rawTarget, preferredHash)

    fun readAssetFrom(baseDir: File, rawTarget: String, preferredHash: String = ""): LocalAsset? {
        val pathOnly = rawTarget.substringBefore('?').trim()
        if (pathOnly != "/admin" && !pathOnly.startsWith("/admin/")) return null
        val activeHash = activeHashIn(baseDir)
        val candidateHashes = ArrayList<String>(2)
        if (preferredHash.isNotEmpty() && UI_HASH_RE.matches(preferredHash)) candidateHashes.add(preferredHash)
        if (activeHash.isNotEmpty() && activeHash != preferredHash) candidateHashes.add(activeHash)
        if (candidateHashes.isEmpty()) return null
        val rel = when {
            pathOnly == "/admin" || pathOnly == "/admin/" -> "index.html"
            else -> pathOnly.removePrefix("/admin/")
        }
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..") || rel.contains('\\') || rel.contains('\u0000')) {
            return null
        }
        for (hash in candidateHashes) {
            val versionDir = File(baseDir, hash)
            val targetFile = File(versionDir, rel)
            val asset = try {
                val baseCanon = versionDir.canonicalPath + File.separator
                val fileCanon = targetFile.canonicalPath
                if (!fileCanon.startsWith(baseCanon) || !targetFile.isFile) null else {
                    val bytes = targetFile.readBytes()
                    val isHtml = rel == "index.html" || rel.endsWith(".html")
                    val isHashedAsset = rel.startsWith("assets/") && rel.substringAfterLast('/').contains('-')
                    val cc = when {
                        isHtml -> "no-cache"
                        isHashedAsset -> "public, max-age=31536000, immutable"
                        else -> "public, max-age=3600"
                    }
                    LocalAsset(200, guessMime(rel), bytes, cc)
                }
            } catch (_: Exception) {
                null
            }
            if (asset != null) return asset
        }
        return null
    }

    fun parseMeta(rawJson: String): BundleMeta? {
        val obj = try { JSONObject(rawJson) } catch (_: Exception) { return null }
        if (obj.optInt("v", 0) != 1) return null
        val uiHash = obj.optString("uiHash").trim().lowercase(Locale.US)
        val file = obj.optString("file").trim()
        val sha256 = obj.optString("sha256").trim().lowercase(Locale.US)
        val size = obj.optInt("size", 0)
        if (!UI_HASH_RE.matches(uiHash)) return null
        if (!ZIP_FILE_RE.matches(file)) return null
        if (!SHA256_RE.matches(sha256)) return null
        if (size < 64 || size > MAX_ZIP_BYTES) return null
        return BundleMeta(uiHash, file, sha256, size)
    }

    /** 首次打开远程面板且本地尚无离线包时短暂等待下载完成，避免冷启动首屏误走中继拉静态资源。 */
    fun ensureReadyBlocking(
        context: Context,
        bridge: ParentHostBridge,
        timeoutMs: Long = 3_500L
    ): Boolean = ensureReadyInDir(rootDir(context), bridge, timeoutMs = timeoutMs)

    fun ensureReadyInDir(
        baseDir: File,
        bridge: ParentHostBridge,
        timeoutMs: Long = 3_500L,
        cdnBases: List<String> = CDN_BASES
    ): Boolean {
        if (activeHashIn(baseDir).isNotEmpty()) return true
        if (bridge.env.localOnly) return false
        val latch = startOrJoinSync(baseDir, bridge, force = false, cdnBases = cdnBases)
        try {
            latch.await(timeoutMs.coerceIn(200L, 10_000L), TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return activeHashIn(baseDir).isNotEmpty()
    }

    private fun startOrJoinSync(
        baseDir: File,
        bridge: ParentHostBridge,
        force: Boolean,
        cdnBases: List<String>
    ): CountDownLatch {
        inFlightLatchRef.get()?.let { return it }
        val fresh = CountDownLatch(1)
        if (!inFlightLatchRef.compareAndSet(null, fresh)) {
            return inFlightLatchRef.get() ?: fresh
        }
        Thread({
            try {
                syncIntoDir(baseDir, bridge, force = force, cdnBases = cdnBases)
            } catch (_: Throwable) {
            } finally {
                inFlightLatchRef.compareAndSet(fresh, null)
                fresh.countDown()
            }
        }, "sotv-admin-ui-sync").apply { isDaemon = true }.start()
        return fresh
    }

    fun syncAsync(context: Context, bridge: ParentHostBridge, force: Boolean = false) {
        if (bridge.env.localOnly) return
        val appCtx = context.applicationContext ?: context
        startOrJoinSync(rootDir(appCtx), bridge, force = force, cdnBases = CDN_BASES)
    }

    fun syncIfNeeded(
        context: Context,
        bridge: ParentHostBridge,
        force: Boolean = false,
        cdnBases: List<String> = CDN_BASES
    ): Boolean = syncIntoDir(rootDir(context), bridge, force = force, cdnBases = cdnBases)

    fun syncIntoDir(
        baseDir: File,
        bridge: ParentHostBridge,
        force: Boolean = false,
        cdnBases: List<String> = CDN_BASES
    ): Boolean {
        if (bridge.env.localOnly) return false
        val now = monotonicMsProvider()
        val hasLocal = activeHashIn(baseDir).isNotEmpty()
        val minInterval = when {
            !hasLocal -> FORCE_COOLDOWN_MS / 2
            force -> FORCE_COOLDOWN_MS
            else -> META_TTL_MS
        }
        if (lastSyncAt > 0L && now >= lastSyncAt && now - lastSyncAt < minInterval) return false

        synchronized(syncLock) {
            val freshNow = monotonicMsProvider()
            val stillHasLocal = activeHashIn(baseDir).isNotEmpty()
            val freshMin = when {
                !stillHasLocal -> FORCE_COOLDOWN_MS / 2
                force -> FORCE_COOLDOWN_MS
                else -> META_TTL_MS
            }
            if (lastSyncAt > 0L && freshNow >= lastSyncAt && freshNow - lastSyncAt < freshMin) return false
            lastSyncAt = freshNow

            var meta: BundleMeta? = null
            var hitBase = ""
            for (base in cdnBases) {
                val cleanBase = base.trimEnd('/')
                val rawResp = try {
                    bridge.httpRequest(
                        JSONObject()
                            .put("method", "GET")
                            .put("url", "$cleanBase/admin-meta.json")
                            .put("timeoutMs", 6_000)
                            .toString()
                    )
                } catch (_: Exception) { "" }
                if (rawResp.isBlank()) continue
                val respObj = try { JSONObject(rawResp) } catch (_: Exception) { continue }
                if (!respObj.optBoolean("ok", false) || respObj.optInt("status", 0) !in 200..299) continue
                val parsed = parseMeta(respObj.optString("body")) ?: continue
                meta = parsed
                hitBase = cleanBase
                break
            }
            val resolvedMeta = meta ?: return false
            if (activeHashIn(baseDir) == resolvedMeta.uiHash) return false

            val orderedBases = ArrayList<String>(cdnBases.size)
            orderedBases.add(hitBase)
            for (b in cdnBases) {
                val clean = b.trimEnd('/')
                if (clean != hitBase) orderedBases.add(clean)
            }
            for (base in orderedBases) {
                val zipResp = try {
                    bridge.httpRequest(
                        JSONObject()
                            .put("method", "GET")
                            .put("url", "$base/${resolvedMeta.file}")
                            .put("binaryResponse", true)
                            .put("timeoutMs", 30_000)
                            .toString()
                    )
                } catch (_: Exception) { "" }
                if (zipResp.isBlank()) continue
                val respObj = try { JSONObject(zipResp) } catch (_: Exception) { continue }
                if (!respObj.optBoolean("ok", false) || respObj.optInt("status", 0) !in 200..299) continue
                val bytes = ParentRemoteCrypto.decodeBase64(respObj.optString("bodyBase64")) ?: continue
                if (installZipBytes(baseDir, resolvedMeta, bytes)) {
                    bridge.log("info", "AdminUiStore", "synced uiHash=${resolvedMeta.uiHash} bytes=${bytes.size} via $base")
                    return true
                }
            }
            return false
        }
    }

    /** 校验 SHA-256、防路径穿越安全解压、原子切换 active.json 并清理旧版目录。 */
    fun installZipBytes(baseDir: File, meta: BundleMeta, zipBytes: ByteArray): Boolean {
        if (zipBytes.size < 64 || zipBytes.size > MAX_ZIP_BYTES) return false
        if (sha256Hex(zipBytes) != meta.sha256) return false
        baseDir.mkdirs()
        val tmpDir = File(baseDir, "tmp-${meta.uiHash}-${System.currentTimeMillis()}")
        try {
            if (!extractZipSafely(zipBytes, tmpDir)) return false
            if (!File(tmpDir, "index.html").isFile) return false
            val targetDir = File(baseDir, meta.uiHash)
            if (targetDir.exists()) targetDir.deleteRecursively()
            if (!tmpDir.renameTo(targetDir)) {
                tmpDir.copyRecursively(targetDir, overwrite = true)
                tmpDir.deleteRecursively()
            }
            if (!File(targetDir, "index.html").isFile) return false
            val activeJson = JSONObject()
                .put("uiHash", meta.uiHash)
                .put("sha256", meta.sha256)
                .put("updatedAt", System.currentTimeMillis())
                .toString()
            val activeTmp = File(baseDir, "$ACTIVE_FILE.tmp")
            val activeDest = File(baseDir, ACTIVE_FILE)
            activeTmp.writeText(activeJson, Charsets.UTF_8)
            if (!activeTmp.renameTo(activeDest)) {
                activeDest.writeText(activeJson, Charsets.UTF_8)
                activeTmp.delete()
            }
            cachedActiveHash = meta.uiHash
            cleanupOldVersions(baseDir, keepHash = meta.uiHash)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            if (tmpDir.exists()) tmpDir.deleteRecursively()
        }
    }

    fun extractZipSafely(zipBytes: ByteArray, destDir: File): Boolean {
        destDir.mkdirs()
        val canonRoot = destDir.canonicalPath + File.separator
        var fileCount = 0
        var totalBytes = 0L
        val buf = ByteArray(8192)
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                val name = entry.name.orEmpty().trim()
                if (name.isEmpty() || name.startsWith("/") || name.contains("..") || name.contains('\\') || name.contains('\u0000')) {
                    return false
                }
                val outFile = File(destDir, name)
                val outCanon = outFile.canonicalPath
                if (!outCanon.startsWith(canonRoot)) return false
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    fileCount++
                    if (fileCount > MAX_EXTRACT_FILES) return false
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            totalBytes += n
                            if (totalBytes > MAX_EXTRACT_TOTAL_BYTES) return false
                            fos.write(buf, 0, n)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        return fileCount > 0
    }

    private fun cleanupOldVersions(baseDir: File, keepHash: String) {
        val pinned = synchronized(pinLock) { pinnedHashes.keys.toSet() }
        val children = baseDir.listFiles() ?: return
        for (child in children) {
            val n = child.name
            if (n == ACTIVE_FILE || n == keepHash || n in pinned) continue
            if (child.isDirectory) child.deleteRecursively()
        }
    }

    fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            sb.append(HEX_CHARS[v ushr 4]).append(HEX_CHARS[v and 0x0F])
        }
        return sb.toString()
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    internal fun guessMime(path: String): String = when {
        path.endsWith(".html") || path.endsWith("/") -> "text/html; charset=utf-8"
        path.endsWith(".js") || path.endsWith(".mjs") -> "application/javascript; charset=utf-8"
        path.endsWith(".css") -> "text/css; charset=utf-8"
        path.endsWith(".svg") -> "image/svg+xml"
        path.endsWith(".png") -> "image/png"
        path.endsWith(".jpg") || path.endsWith(".jpeg") -> "image/jpeg"
        path.endsWith(".webp") -> "image/webp"
        path.endsWith(".woff2") -> "font/woff2"
        path.endsWith(".woff") -> "font/woff"
        path.endsWith(".ttf") -> "font/ttf"
        path.endsWith(".json") -> "application/json; charset=utf-8"
        path.endsWith(".txt") -> "text/plain; charset=utf-8"
        path.endsWith(".ico") -> "image/x-icon"
        else -> "application/octet-stream"
    }

    fun resetForTest() {
        cachedActiveHash = null
        lastSyncAt = 0L
        inFlightLatchRef.set(null)
        synchronized(pinLock) { pinnedHashes.clear() }
        monotonicMsProvider = { defaultMonotonicMs() }
    }
}
