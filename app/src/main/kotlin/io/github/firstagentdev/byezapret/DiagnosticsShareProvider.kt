package io.github.firstagentdev.byezapret

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Minimal read-only provider for one report under the app-private cache directory.
 * Exported=false + transient URI grant; rejects traversal, unrelated files and writes.
 */
class DiagnosticsShareProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only provider")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only provider")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only provider")

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("read-only")
        val name = uri.lastPathSegment?.takeIf { it.matches(Regex("report-[0-9a-f]{32}\\.json")) }
            ?: throw FileNotFoundException("invalid report path")
        val base = File(requireNotNull(context).cacheDir, "diagnostic_reports").canonicalFile
        val file = File(base, name).canonicalFile
        if (file.parentFile != base || !file.isFile) throw FileNotFoundException("report not found")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }
}
