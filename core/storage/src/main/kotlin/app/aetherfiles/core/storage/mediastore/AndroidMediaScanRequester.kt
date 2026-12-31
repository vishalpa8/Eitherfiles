package app.aetherfiles.core.storage.mediastore

import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlin.coroutines.resume

/**
 * On Android 10+ the media scanner walks a requested folder's whole tree, adding new files,
 * refreshing changed ones and dropping rows whose file is gone. Older scanners only look at the
 * exact path given, so there the tree is diffed against MediaStore here and only the differences
 * are sent.
 */
class AndroidMediaScanRequester @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaScanRequester {

    override suspend fun rescanFolders(folders: List<String>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            scan(folders)
        } else {
            folders.forEach { legacyRescan(it) }
        }
    }

    private suspend fun scan(paths: List<String>) {
        if (paths.isEmpty()) return
        // A scanner that never calls back must not stall every later rescan.
        withTimeoutOrNull(SCAN_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                val remaining = AtomicInteger(paths.size)
                MediaScannerConnection.scanFile(context, paths.toTypedArray(), null) { _, _ ->
                    if (remaining.decrementAndGet() == 0 && cont.isActive) cont.resume(Unit)
                }
            }
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun legacyRescan(folder: String) {
        val uri = MediaStore.Files.getContentUri("external")
        val indexed = HashMap<String, IndexedFile>()
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED),
            "${MediaStore.MediaColumns.DATA} LIKE ?",
            // "_" and "%" in folder names over-match; rows from other folders still exist, so they are never deleted.
            arrayOf("$folder/%"),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val path = c.getString(1) ?: continue
                indexed[path] = IndexedFile(c.getLong(0), c.getLong(2), c.getLong(3))
            }
        }

        val toScan = ArrayList<String>()
        File(folder).walkTopDown()
            .onEnter { it.path == folder || !it.name.startsWith('.') }
            .filter { it.isFile && !it.name.startsWith('.') }
            .forEach { file ->
                val row = indexed.remove(file.path)
                if (row == null || row.size != file.length() || row.modifiedSec != file.lastModified() / 1000) {
                    toScan += file.path
                }
            }

        val vanished = indexed.filterKeys { !File(it).exists() }.values.map { it.id }
        // These media providers delete the file along with its row; a file put back at the path
        // since the check above must survive, so only the row goes.
        val rowsOnly = uri.buildUpon().appendQueryParameter("deletedata", "false").build()
        vanished.chunked(DELETE_CHUNK).forEach { ids ->
            context.contentResolver.delete(rowsOnly, "${MediaStore.MediaColumns._ID} IN (${ids.joinToString(",")})", null)
        }
        toScan.chunked(SCAN_CHUNK).forEach { scan(it) }
    }

    private class IndexedFile(val id: Long, val size: Long, val modifiedSec: Long)

    private companion object {
        const val SCAN_TIMEOUT_MS = 120_000L
        const val SCAN_CHUNK = 200
        const val DELETE_CHUNK = 500
    }
}
