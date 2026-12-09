package com.sahl.voice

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

class ApkFileProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String? =
        if (uri == uri(requireNotNull(context))) AppUpdater.APK_MIME_TYPE else null

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only APK")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val apk = file(uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) apk.name else apk.length() })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private fun file(uri: Uri): File {
        val owner = requireNotNull(context)
        if (uri != uri(owner)) throw FileNotFoundException("Unknown update APK")
        val apk = AppUpdater.updateApk(owner)
        if (!apk.isFile) throw FileNotFoundException("Update APK is missing")
        return apk
    }

    companion object {
        internal fun uri(context: Context): Uri = Uri.Builder()
            .scheme("content")
            .authority("${context.packageName}.apkprovider")
            .appendPath(AppUpdater.APK_NAME)
            .build()
    }
}
