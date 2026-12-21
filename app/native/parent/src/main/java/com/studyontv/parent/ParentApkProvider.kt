package com.studyontv.parent

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * 家长端零三方依赖 APK 文件提供器：仅以只读方式向系统安装器暴露 `cacheDir/parent-updates/` 下的校验后 APK。
 */
class ParentApkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    internal fun resolveApkFile(ctx: Context, uri: Uri): File? {
        val segs = uri.pathSegments ?: return null
        if (segs.size != 1) return null
        val name = segs[0]
        if (!isSafeApkFileName(name)) return null
        val dir = File(ctx.cacheDir, CACHE_DIR)
        return File(dir, name)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("missing context")
        val file = resolveApkFile(ctx, uri) ?: throw FileNotFoundException("invalid apk uri")
        if (!file.isFile) throw FileNotFoundException(file.name)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = MIME_APK

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val ctx = context ?: return null
        val file = resolveApkFile(ctx, uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { i ->
            when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> if (file.isFile) file.length() else 0L
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val CACHE_DIR = "parent-updates"
        const val MIME_APK = "application/vnd.android.package-archive"
        private val SAFE_NAME_RE = Regex("^[A-Za-z0-9._-]+\\.apk$")

        internal fun isSafeApkFileName(name: String): Boolean =
            name.isNotEmpty() &&
                name.length <= 96 &&
                !name.contains("..") &&
                !name.contains('/') &&
                !name.contains('\\') &&
                SAFE_NAME_RE.matches(name)

        fun uriFor(context: Context, file: File): Uri =
            Uri.parse("content://${context.packageName}.apk/${file.name}")
    }
}
