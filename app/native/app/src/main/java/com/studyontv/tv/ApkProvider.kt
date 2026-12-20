package com.studyontv.tv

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

class ApkProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun resolveTarget(uri: Uri): Pair<File, Boolean>? {
        val ctx = context ?: return null
        val segs = uri.pathSegments ?: return null
        if (segs.size == 2 && segs[0] == "camera" && CAMERA_NAME_RE.matches(segs[1])) {
            val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
            return File(dir, segs[1]) to true
        }
        val name = uri.lastPathSegment ?: return null
        if (name.contains("..") || name.contains('/') || name.contains('\\')) return null
        val dir = File(ctx.cacheDir, "updates")
        return File(dir, name) to false
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val (file, isCamera) = resolveTarget(uri) ?: throw FileNotFoundException("invalid uri")
        if (isCamera) {
            val flags = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                if (!file.exists()) throw FileNotFoundException(file.absolutePath)
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, flags)
        }
        if (!file.exists()) throw FileNotFoundException(file.absolutePath)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String =
        if (uri.pathSegments?.firstOrNull() == "camera") "image/jpeg"
        else "application/vnd.android.package-archive"

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val (file, isCamera) = resolveTarget(uri) ?: return null
        if (!isCamera) return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols, 1)
        val row = Array<Any?>(cols.size) { i ->
            when (cols[i]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> if (file.exists()) file.length() else 0L
                else -> null
            }
        }
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?,
                        selectionArgs: Array<out String>?): Int = 0

    companion object {
        private val CAMERA_NAME_RE = Regex("^capture_[0-9]+\\.jpg$")

        fun uriFor(context: Context, file: File): Uri =
            Uri.parse("content://" + context.packageName + ".apk/" + file.name)

        fun cameraUriFor(context: Context, file: File): Uri =
            Uri.parse("content://" + context.packageName + ".apk/camera/" + file.name)
    }
}
