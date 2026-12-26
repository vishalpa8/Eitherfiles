package app.aetherfiles.core.storage

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import app.aetherfiles.core.model.FileFormatters
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only access to files on SD cards and USB drives for "Open with" and Share. FileProvider's
 * path types only cover primary shared storage, so files on other volumes couldn't be handed to
 * other apps at all. Not exported: other apps only reach a file through a per-URI grant.
 */
class VolumeFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        val file = fileFor(uri) ?: return null
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val names = ArrayList<String>()
        val values = ArrayList<Any?>()
        for (column in columns) {
            when (column) {
                OpenableColumns.DISPLAY_NAME -> { names += column; values += file.name }
                OpenableColumns.SIZE -> { names += column; values += file.length() }
            }
        }
        return MatrixCursor(names.toTypedArray(), 1).apply { addRow(values.toTypedArray()) }
    }

    override fun getType(uri: Uri): String {
        val name = fileFor(uri)?.name ?: return "application/octet-stream"
        val extension = FileFormatters.extractExtension(name, isDirectory = false)
        return if (extension.isEmpty()) {
            "application/octet-stream"
        } else {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "application/octet-stream"
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Files shared by Aether Files are read-only.")
        val file = fileFor(uri) ?: throw FileNotFoundException("No such file: $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    private fun fileFor(uri: Uri): File? {
        val path = uri.path ?: return null
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return null
        val pkg = context?.packageName
        if (pkg != null && isOwnAppDataPath(file.path, pkg)) return null
        return file.takeIf { it.path.startsWith(VOLUMES_ROOT) && it.isFile }
    }

    companion object {
        private const val AUTHORITY_SUFFIX = ".volumefiles"
        private const val VOLUMES_ROOT = "/storage/"

        fun uriFor(context: Context, file: File): Uri? {
            val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return null
            if (!canonical.path.startsWith(VOLUMES_ROOT) || !canonical.isFile) return null
            if (isOwnAppDataPath(canonical.path, context.packageName)) return null
            return Uri.Builder()
                .scheme("content")
                .authority(context.packageName + AUTHORITY_SUFFIX)
                .path(canonical.path)
                .build()
        }

        private fun isOwnAppDataPath(canonicalPath: String, packageName: String): Boolean {
            val marker = "/Android/data/$packageName"
            return canonicalPath.contains("$marker/") || canonicalPath.endsWith(marker)
        }
    }
}
