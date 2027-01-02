package com.sahl.voice

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Saves and shares Obsidian-ready BME Markdown notes using Android SAF
 * (`ACTION_OPEN_DOCUMENT_TREE`) with persisted URI permissions.
 */
object BmeObsidianExporter {
    const val MIME_MARKDOWN = "text/markdown"
    private const val EXPORT_DIR = "bme_exports"

    fun pickFolderIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
    )

    fun persistFolderUri(context: Context, prefs: SecurePrefs, uri: Uri): Boolean = runCatching {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        val label = runCatching {
            DocumentsContract.getTreeDocumentId(uri)
                .substringAfter(':')
                .substringAfterLast('/')
                .ifBlank { uri.lastPathSegment.orEmpty() }
        }.getOrDefault(uri.lastPathSegment.orEmpty()).ifBlank { "Obsidian Inbox" }
        prefs.obsidianFolderUri = uri.toString()
        prefs.obsidianFolderLabel = label
        true
    }.getOrDefault(false)

    fun hasSavedFolder(prefs: SecurePrefs): Boolean = prefs.obsidianFolderUri.isNotBlank()

    fun saveToObsidianFolder(
        context: Context,
        prefs: SecurePrefs,
        fileName: String,
        markdown: String
    ): Result<String> = runCatching {
        val treeUriStr = prefs.obsidianFolderUri
        require(treeUriStr.isNotBlank()) { "No Obsidian folder selected" }
        val treeUri = Uri.parse(treeUriStr)
        val treeDocUri = DocumentsContract.buildDocumentUriUsingTree(
            treeUri,
            DocumentsContract.getTreeDocumentId(treeUri)
        )
        val docUri = DocumentsContract.createDocument(
            context.contentResolver,
            treeDocUri,
            MIME_MARKDOWN,
            fileName
        ) ?: error("Could not create Markdown file in selected folder")
        val stream = context.contentResolver.openOutputStream(docUri, "wt")
            ?: error("Could not open output stream for Markdown file")
        stream.use { it.write(markdown.toByteArray(Charsets.UTF_8)) }
        fileName
    }

    fun exportDir(context: Context): File = File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }

    fun shareMarkdown(context: Context, fileName: String, markdown: String): Boolean = runCatching {
        val dir = exportDir(context)
        // Clean stale temp exports older than 1 hour
        val cutoff = System.currentTimeMillis() - 60 * 60 * 1000L
        dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        val safeName = fileName.replace(Regex("""[\\/]"""), "_").ifBlank { "bme_note.md" }
        val file = File(dir, safeName)
        file.writeText(markdown, Charsets.UTF_8)
        val uri = BmeNoteFileProvider.uri(context, safeName)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_MARKDOWN
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, safeName.removeSuffix(".md"))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, safeName))
        true
    }.getOrDefault(false)
}

/**
 * Minimal read-only ContentProvider for sharing temporary BME Markdown files.
 */
class BmeNoteFileProvider : ContentProvider() {
    override fun onCreate() = true

    override fun getType(uri: Uri): String = BmeObsidianExporter.MIME_MARKDOWN

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only note")
        return ParcelFileDescriptor.open(resolveFile(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val file = resolveFile(uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) file.name else file.length() })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private fun resolveFile(uri: Uri): File {
        val ctx = requireNotNull(context)
        val name = uri.lastPathSegment?.takeIf { !it.contains("..") && !it.contains('/') && !it.contains('\\') }
            ?: throw FileNotFoundException("Invalid note path")
        val file = File(BmeObsidianExporter.exportDir(ctx), name)
        if (!file.isFile) throw FileNotFoundException("Note file not found")
        return file
    }

    companion object {
        fun uri(context: Context, fileName: String): Uri = Uri.Builder()
            .scheme("content")
            .authority("${context.packageName}.bmenoteprovider")
            .appendPath(fileName)
            .build()
    }
}
