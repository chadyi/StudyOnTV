package com.studyontv.runtime

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Base64
import com.studyontv.host.OsActivityDelegate
import com.studyontv.host.OsKernel
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 托管于 `:runtime` 的手机 / 平板拍照作答流程（经宿主 `TranslucentProxyActivity` 承载）：
 * 解决 `GateOverlay` 悬浮锁屏层未绑定 `onShowFileChooser` 导致点击「拍照作答」无反应的问题，
 * 同时补齐 `clipData` / `grantUriPermission` 相机写授权、EXIF 方向校正与相册回退，免重装主包即可生效。
 */
object RuntimePhotoInput {
    const val SLOT = "proxy:photo_input"
    private const val REQ_CAPTURE = 9431
    private const val REQ_PICK = 9432
    private const val MAX_PHOTO_SIDE = 1600
    private const val MAX_DATA_URL_CHARS = 1_800_000
    private const val RESULT_TTL_MS = 300_000L
    private const val PHOTO_MAX_DURATION_MS = 180_000L
    private const val PHOTO_LAUNCH_GRACE_MS = 4_000L
    private const val OVERLAY_RETURN_REFRESH_DELAY_MS = 260L

    private val KNOWN_SYSTEM_MEDIA_PACKAGES = setOf(
        "android",
        "com.miui.gallery",
        "com.android.camera",
        "com.android.camera2",
        "com.huawei.camera",
        "com.huawei.photos",
        "com.hihonor.camera",
        "com.hihonor.photos",
        "com.oplus.camera",
        "com.coloros.gallery3d",
        "com.vivo.camera",
        "com.vivo.gallery",
        "com.sec.android.app.camera",
        "com.sec.android.gallery3d",
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.google.android.providers.media.module",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller"
    )

    private val KNOWN_MEDIA_SUFFIXES = listOf(
        ".camera",
        ".camera2",
        ".gallery",
        ".gallery3d",
        ".photos",
        ".documentsui",
        ".mediapicker",
        ".photopicker",
        ".permissioncontroller"
    )

    private val DENIED_SETTINGS_PACKAGES = setOf(
        "com.android.settings",
        "com.android.tv.settings",
        "com.google.android.tv.settings",
        "com.miui.securitycenter",
        "com.miui.securitymanager",
        "com.miui.guardprovider",
        "com.lbe.security.miui",
        "com.coloros.safecenter",
        "com.oplus.safecenter",
        "com.vivo.permissionmanager",
        "com.iqoo.secure",
        "com.huawei.systemmanager",
        "com.hihonor.systemmanager",
        "com.zui.safecenter"
    )

    private data class PhotoResult(
        val accepted: Boolean,
        val dataUrl: String,
        val error: String,
        val completedAtMs: Long
    )

    private val seq = AtomicLong(0L)
    private val results = ConcurrentHashMap<String, PhotoResult>()
    private val launchedRequests = ConcurrentHashMap<String, Boolean>()
    private val pendingPhotoFiles = ConcurrentHashMap<String, File>()
    @Volatile private var activeRequestId: String = ""

    fun shouldUseRuntimePhotoInput(isTv: Boolean, hasKernel: Boolean): Boolean = !isTv && hasKernel

    fun isAllowedCameraOrPickerPackage(pkg: String?, allowedPackages: Set<String>): Boolean {
        val clean = pkg?.trim().orEmpty()
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.US)
        if (lower in DENIED_SETTINGS_PACKAGES) return false
        if (clean in allowedPackages) return true
        if (lower in KNOWN_SYSTEM_MEDIA_PACKAGES) return true
        return KNOWN_MEDIA_SUFFIXES.any { lower.endsWith(it) }
    }

    fun computeDecodeSampleSize(srcWidth: Int, srcHeight: Int, maxSide: Int = MAX_PHOTO_SIDE): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || maxSide <= 0) return 1
        var sample = 1
        val limit = maxSide * 2
        while (srcWidth / sample > limit || srcHeight / sample > limit) {
            sample *= 2
        }
        return sample
    }

    fun computeScaledSize(srcWidth: Int, srcHeight: Int, maxSide: Int = MAX_PHOTO_SIDE): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxSide <= 0) return srcWidth.coerceAtLeast(1) to srcHeight.coerceAtLeast(1)
        if (srcWidth <= maxSide && srcHeight <= maxSide) return srcWidth to srcHeight
        val ratio = minOf(maxSide.toFloat() / srcWidth.toFloat(), maxSide.toFloat() / srcHeight.toFloat())
        return (srcWidth * ratio).toInt().coerceAtLeast(1) to (srcHeight * ratio).toInt().coerceAtLeast(1)
    }

    fun exifOrientationToDegrees(orientation: Int): Int = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSPOSE -> 90
        ExifInterface.ORIENTATION_ROTATE_180 -> 180
        ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSVERSE -> 270
        else -> 0
    }

    fun exifOrientationFlipsHorizontally(orientation: Int): Boolean = when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
        ExifInterface.ORIENTATION_TRANSPOSE,
        ExifInterface.ORIENTATION_TRANSVERSE -> true
        else -> false
    }

    fun exifOrientationFlipsVertically(orientation: Int): Boolean =
        orientation == ExifInterface.ORIENTATION_FLIP_VERTICAL

    internal fun resetInMemoryState() {
        results.clear()
        launchedRequests.clear()
        pendingPhotoFiles.clear()
        activeRequestId = ""
    }

    internal fun open(kernel: OsKernel, gatePolicy: RuntimeGatePolicy, payloadJson: String): String {
        if (!shouldUseRuntimePhotoInput(kernel.bridge.isTv(), hasKernel = true)) {
            return JSONObject().put("ok", false).put("handled", false).toString()
        }
        val input = try { JSONObject(payloadJson) } catch (_: Throwable) { JSONObject() }
        val requestId = input.optString("requestId").trim().ifEmpty { "rtph_${seq.incrementAndGet()}" }
        val fromOverlay = input.optBoolean("overlay", gatePolicy.lastTickHasGateOverlay())
        val nowMs = gatePolicy.nowElapsedMs()
        pruneExpiredResults(nowMs)
        results.remove(requestId)
        activeRequestId = requestId

        val allowedPkgs = collectAllowedPackages(kernel.appContext)
        gatePolicy.beginPhotoCapture(
            token = requestId,
            allowedPackages = allowedPkgs,
            nowMs = nowMs,
            maxDurationMs = PHOTO_MAX_DURATION_MS,
            launchGraceMs = PHOTO_LAUNCH_GRACE_MS
        )
        if (fromOverlay) {
            try { kernel.bridge.hideGates() } catch (_: Throwable) { }
        }

        val extras = Bundle().apply {
            putString("requestId", requestId)
            putBoolean("fromOverlay", fromOverlay)
        }
        val flags = Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
        val opened = kernel.openProxyActivity(SLOT, extras, translucent = true, flags = flags)
        if (!opened) {
            if (activeRequestId == requestId) activeRequestId = ""
            gatePolicy.endPhotoCapture(token = requestId, nowMs = gatePolicy.nowElapsedMs(), returnGraceMs = 0L)
            if (fromOverlay) {
                try { kernel.bridge.refreshGateNow() } catch (_: Throwable) { }
            }
            return JSONObject()
                .put("ok", false)
                .put("handled", true)
                .put("error", "当前设备无法打开相机或相册")
                .toString()
        }
        return JSONObject()
            .put("ok", true)
            .put("handled", true)
            .put("requestId", requestId)
            .toString()
    }

    fun complete(requestId: String, accepted: Boolean, dataUrl: String, error: String, nowMs: Long) {
        if (requestId.isEmpty()) return
        if (activeRequestId == requestId) activeRequestId = ""
        results[requestId] = PhotoResult(
            accepted = accepted,
            dataUrl = dataUrl,
            error = error,
            completedAtMs = nowMs
        )
    }

    internal fun takeResult(requestId: String): String {
        val id = requestId.trim()
        if (id.isEmpty()) return JSONObject().put("ready", false).put("pending", false).toString()
        val found = results.remove(id)
        if (found != null) {
            return JSONObject()
                .put("ready", true)
                .put("accepted", found.accepted)
                .put("dataUrl", found.dataUrl)
                .put("error", found.error)
                .toString()
        }
        return JSONObject()
            .put("ready", false)
            .put("pending", activeRequestId == id)
            .toString()
    }

    private fun pruneExpiredResults(nowMs: Long) {
        val expired = ArrayList<String>()
        for (entry in results.entries) {
            if (nowMs - entry.value.completedAtMs > RESULT_TTL_MS) expired.add(entry.key)
        }
        for (key in expired) results.remove(key)
    }

    private fun collectAllowedPackages(context: Context): Set<String> {
        val out = LinkedHashSet<String>()
        val pm = try { context.packageManager } catch (_: Throwable) { null } ?: return out
        val selfPkg = try { context.packageName } catch (_: Throwable) { "" }
        val probes = listOf(
            Intent(MediaStore.ACTION_IMAGE_CAPTURE),
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
            Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"),
            Intent(Intent.ACTION_PICK).setType("image/*")
        )
        for (probe in probes) {
            try {
                @Suppress("DEPRECATION")
                val list = pm.queryIntentActivities(probe, 0)
                for (info in list) {
                    val pkg = info.activityInfo?.packageName?.trim().orEmpty()
                    if (pkg.isEmpty() || pkg == selfPkg) continue
                    val lower = pkg.lowercase(Locale.US)
                    if (lower in DENIED_SETTINGS_PACKAGES) continue
                    val appFlags = info.activityInfo?.applicationInfo?.flags ?: 0
                    val isSystem = (appFlags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                    if (isSystem || lower in KNOWN_SYSTEM_MEDIA_PACKAGES || KNOWN_MEDIA_SUFFIXES.any { lower.endsWith(it) }) {
                        out.add(pkg)
                    }
                }
            } catch (_: Throwable) { }
        }
        return out
    }

    internal fun createDelegate(activity: Activity, kernel: OsKernel, gatePolicy: RuntimeGatePolicy): OsActivityDelegate =
        PhotoInputDelegate(activity, kernel, gatePolicy)

    private class PhotoInputDelegate(
        private val activity: Activity,
        private val kernel: OsKernel,
        private val gatePolicy: RuntimeGatePolicy
    ) : OsActivityDelegate {
        private val mainHandler = Handler(Looper.getMainLooper())
        private val requestId: String get() = activity.intent?.getStringExtra("requestId").orEmpty()
        private val fromOverlay: Boolean get() = activity.intent?.getBooleanExtra("fromOverlay", false) == true
        private var delivered = false
        private var pendingPhotoFile: File? = null

        override fun onCreate(savedInstanceState: Bundle?) {
            val req = requestId
            pendingPhotoFile = if (req.isNotEmpty()) pendingPhotoFiles[req] else null
            if (req.isNotEmpty() && launchedRequests.putIfAbsent(req, true) != null) {
                return
            }
            gatePolicy.extendPhotoLaunchGrace(req, gatePolicy.nowElapsedMs(), PHOTO_LAUNCH_GRACE_MS)
            if (launchCameraOrPicker()) return
            finishWith(accepted = false, dataUrl = "", error = "当前设备无法打开相机或相册")
        }

        private fun launchCameraOrPicker(): Boolean {
            val captureIntent = buildCaptureIntent()
            if (captureIntent != null) {
                try {
                    @Suppress("DEPRECATION")
                    activity.startActivityForResult(captureIntent, REQ_CAPTURE)
                    return true
                } catch (e: Throwable) {
                    kernel.log("warn", "Photo", "camera capture start failed: ${e.javaClass.simpleName}: ${e.message ?: ""}")
                    cleanupTempFile()
                }
            }
            val pickIntent = Intent(Intent.ACTION_GET_CONTENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            return try {
                @Suppress("DEPRECATION")
                activity.startActivityForResult(pickIntent, REQ_PICK)
                true
            } catch (e: Throwable) {
                kernel.log("warn", "Photo", "gallery picker start failed: ${e.javaClass.simpleName}: ${e.message ?: ""}")
                false
            }
        }

        private fun buildCaptureIntent(): Intent? = try {
            val dir = File(activity.cacheDir, "camera").apply {
                mkdirs()
                listFiles()
                    ?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000L }
                    ?.forEach { runCatching { it.delete() } }
            }
            val photoFile = File(dir, "capture_${System.currentTimeMillis()}.jpg")
            val uri = Uri.parse("content://${kernel.fileProviderAuthority()}/camera/${photoFile.name}")
            val cam = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                putExtra(MediaStore.EXTRA_OUTPUT, uri)
                clipData = ClipData.newRawUri("photo", uri)
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            @Suppress("DEPRECATION")
            val resolved = activity.packageManager.queryIntentActivities(cam, 0)
            if (resolved.isEmpty() && cam.resolveActivity(activity.packageManager) == null) {
                null
            } else {
                for (info in resolved) {
                    val pkg = info.activityInfo?.packageName.orEmpty()
                    if (pkg.isNotEmpty()) {
                        runCatching {
                            activity.grantUriPermission(
                                pkg,
                                uri,
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    }
                }
                pendingPhotoFile = photoFile
                if (requestId.isNotEmpty()) pendingPhotoFiles[requestId] = photoFile
                cam
            }
        } catch (e: Throwable) {
            kernel.log("warn", "Photo", "build capture intent failed: ${e.javaClass.simpleName}: ${e.message ?: ""}")
            null
        }

        override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
            if (requestCode != REQ_CAPTURE && requestCode != REQ_PICK) return
            if (resultCode != Activity.RESULT_OK) {
                cleanupTempFile()
                finishWith(accepted = false, dataUrl = "", error = "")
                return
            }
            val file = pendingPhotoFile ?: pendingPhotoFiles[requestId]
            val pickedUri = data?.data
            @Suppress("DEPRECATION")
            val inlineThumb = data?.extras?.get("data") as? Bitmap
            Thread {
                val encoded = try {
                    encodeCapturedPhoto(activity, file, pickedUri, inlineThumb)
                } catch (e: Throwable) {
                    kernel.log("warn", "Photo", "encode photo failed: ${e.javaClass.simpleName}: ${e.message ?: ""}")
                    null
                } finally {
                    if (file != null) runCatching { file.delete() }
                }
                mainHandler.post {
                    pendingPhotoFile = null
                    if (requestId.isNotEmpty()) pendingPhotoFiles.remove(requestId)
                    if (!encoded.isNullOrEmpty()) {
                        finishWith(accepted = true, dataUrl = encoded, error = "")
                    } else {
                        finishWith(accepted = false, dataUrl = "", error = "照片读取失败，请重新拍摄")
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        private fun finishWith(accepted: Boolean, dataUrl: String, error: String) {
            if (delivered) return
            delivered = true
            if (requestId.isNotEmpty()) {
                launchedRequests.remove(requestId)
                pendingPhotoFiles.remove(requestId)
            }
            complete(requestId, accepted = accepted, dataUrl = dataUrl, error = error, nowMs = gatePolicy.nowElapsedMs())
            restoreGatePolicy()
            if (!activity.isFinishing && !activity.isDestroyed) {
                activity.finish()
            }
        }

        private fun restoreGatePolicy() {
            val nowMs = gatePolicy.nowElapsedMs()
            val ended = gatePolicy.endPhotoCapture(
                token = requestId,
                nowMs = nowMs,
                returnGraceMs = if (fromOverlay) 0L else 800L
            )
            if (fromOverlay && ended) {
                try { kernel.bridge.refreshGateNow() } catch (_: Throwable) { }
                mainHandler.postDelayed({
                    try { kernel.bridge.refreshGateNow() } catch (_: Throwable) { }
                }, OVERLAY_RETURN_REFRESH_DELAY_MS)
            }
        }

        private fun cleanupTempFile() {
            val f = pendingPhotoFile ?: if (requestId.isNotEmpty()) pendingPhotoFiles.remove(requestId) else null
            f?.let { runCatching { it.delete() } }
            pendingPhotoFile = null
        }

        override fun onDestroy() {
            if (!delivered && !activity.isChangingConfigurations) {
                delivered = true
                if (requestId.isNotEmpty()) launchedRequests.remove(requestId)
                cleanupTempFile()
                complete(requestId, accepted = false, dataUrl = "", error = "", nowMs = gatePolicy.nowElapsedMs())
                restoreGatePolicy()
            }
        }
    }

    private fun encodeCapturedPhoto(context: Context, photoFile: File?, pickedUri: Uri?, inlineThumb: Bitmap?): String? {
        val rawBitmap = when {
            photoFile != null && photoFile.isFile && photoFile.length() > 0L -> decodeFileBitmap(photoFile)
            pickedUri != null -> decodeUriBitmap(context, pickedUri)
            inlineThumb != null -> inlineThumb
            else -> null
        } ?: return null

        val prepared = normalizeBitmapForUpload(rawBitmap, MAX_PHOTO_SIDE)
        return try {
            val jpeg82 = compressToDataUrl(prepared, 82)
            if (jpeg82.length <= MAX_DATA_URL_CHARS) jpeg82 else compressToDataUrl(prepared, 65)
        } finally {
            if (prepared !== inlineThumb) {
                runCatching { prepared.recycle() }
            }
            if (rawBitmap !== prepared && rawBitmap !== inlineThumb) {
                runCatching { rawBitmap.recycle() }
            }
        }
    }

    private fun decodeFileBitmap(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeDecodeSampleSize(bounds.outWidth, bounds.outHeight, MAX_PHOTO_SIDE)
        }
        val decoded = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } catch (_: Throwable) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return applyExifOrientation(decoded, orientation)
    }

    private fun decodeUriBitmap(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = computeDecodeSampleSize(bounds.outWidth, bounds.outHeight, MAX_PHOTO_SIDE)
        }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orientation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                resolver.openInputStream(uri)?.use { stream: InputStream ->
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (_: Throwable) {
                ExifInterface.ORIENTATION_NORMAL
            }
        } else {
            ExifInterface.ORIENTATION_NORMAL
        }
        return applyExifOrientation(decoded, orientation)
    }

    private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
        val deg = exifOrientationToDegrees(orientation)
        val flipH = exifOrientationFlipsHorizontally(orientation)
        val flipV = exifOrientationFlipsVertically(orientation)
        if (deg == 0 && !flipH && !flipV) return source
        val matrix = Matrix()
        if (deg != 0) matrix.postRotate(deg.toFloat())
        if (flipH) matrix.postScale(-1f, 1f)
        if (flipV) matrix.postScale(1f, -1f)
        return try {
            val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            if (rotated !== source) runCatching { source.recycle() }
            rotated
        } catch (_: Throwable) {
            source
        }
    }

    private fun normalizeBitmapForUpload(source: Bitmap, maxSide: Int): Bitmap {
        val (targetW, targetH) = computeScaledSize(source.width, source.height, maxSide)
        val needsScale = targetW != source.width || targetH != source.height
        val needsOpaqueBg = source.hasAlpha()
        if (!needsScale && !needsOpaqueBg) return source
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val scaled = if (needsScale) Bitmap.createScaledBitmap(source, targetW, targetH, true) else source
        canvas.drawBitmap(scaled, 0f, 0f, null)
        if (scaled !== source) runCatching { scaled.recycle() }
        return out
    }

    private fun compressToDataUrl(bitmap: Bitmap, quality: Int): String {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)
        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return "data:image/jpeg;base64,$b64"
    }
}
