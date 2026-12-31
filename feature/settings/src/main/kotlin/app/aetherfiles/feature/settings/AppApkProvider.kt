package app.aetherfiles.feature.settings

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Serves exactly one file, read-only: this app's own installed APK, so it can be passed on to
 * another phone. Nothing else in the app's storage is reachable through it.
 */
class AppApkProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = APK_MIME

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val context = requireNotNull(context)
        val columns = projection?.filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }?.toTypedArray()
            ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        return MatrixCursor(columns, 1).apply {
            addRow(columns.map { if (it == OpenableColumns.DISPLAY_NAME) fileName(context) else apk(context).length() })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("The app file is read-only")
        val file = apk(requireNotNull(context))
        if (!file.isFile) throw FileNotFoundException("App file not found")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"

        private fun apk(context: Context) = File(context.applicationInfo.sourceDir)

        private fun versionName(context: Context): String =
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

        fun fileName(context: Context): String = shareFileName(versionName(context))

        internal fun shareFileName(version: String): String {
            val safe = version.replace(Regex("[^A-Za-z0-9._-]"), "").trim('.', '-', '_')
            return if (safe.isEmpty()) "AetherFiles.apk" else "AetherFiles-$safe.apk"
        }

        /** Size of the app file, or null when it was installed in parts and can't be sent as one file. */
        fun shareableSize(context: Context): Long? {
            val info = context.applicationInfo
            if (!info.splitSourceDirs.isNullOrEmpty()) return null
            return File(info.sourceDir).takeIf { it.isFile }?.length()
        }

        /** A share sheet for the app's APK, without this app itself as a target. */
        fun shareIntent(context: Context): Intent {
            val uri = Uri.parse("content://${context.packageName}.apk/${fileName(context)}")
            val send = Intent(Intent.ACTION_SEND)
                .setType(APK_MIME)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, "Aether Files")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newUri(context.contentResolver, fileName(context), uri)
            val self = context.packageManager.queryIntentActivities(send, PackageManager.MATCH_DEFAULT_ONLY)
                .filter { it.activityInfo.packageName == context.packageName }
                .map { ComponentName(it.activityInfo.packageName, it.activityInfo.name) }
            return Intent.createChooser(send, "Share Aether Files")
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, self.toTypedArray())
        }
    }
}
