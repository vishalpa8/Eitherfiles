package app.aetherfiles.core.storage.mediastore

import android.util.Log
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.storage.local.LocalStorageProvider
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/** Asks the system media scanner to reconcile whole folder trees with what is on disk. */
fun interface MediaScanRequester {
    /** Suspends until the scanner has finished with [folders]. */
    suspend fun rescanFolders(folders: List<String>)
}

/**
 * Keeps Android's media index (MediaStore) in step with local file changes. Gallery and every other
 * media app only show files MediaStore knows about, and moves, copies, renames and deletes done
 * through java.io/NIO never tell it, so moved photos vanish from Gallery and deleted ones linger as
 * broken thumbnails. Every local folder reported to [FileChangeNotifier] is rescanned here.
 *
 * Scans run one batch at a time; changes reported meanwhile are merged by the notifier into the
 * next batch.
 */
@Singleton
class MediaIndexSync @Inject constructor(
    private val changeNotifier: FileChangeNotifier,
    private val scanner: MediaScanRequester,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, err ->
            Log.w(TAG, "Media rescan failed", err)
        },
    )
    private val started = AtomicBoolean(false)

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            changeNotifier.changes.collect { change ->
                val folders = foldersToScan(
                    change.directories
                        .filter { it.providerId == LocalStorageProvider.PROVIDER_ID }
                        .map { it.id },
                )
                if (folders.isEmpty()) return@collect
                runCatching { scanner.rescanFolders(folders) }
                    .onFailure { Log.w(TAG, "Media rescan of $folders failed", it) }
            }
        }
    }

    companion object {
        private const val TAG = "MediaIndexSync"

        /**
         * Folders to hand to the scanner for [changed]: Recycle Bin paths are dropped, a folder that
         * no longer exists is replaced by its nearest existing ancestor (its stale rows live under
         * it), and folders inside another listed folder are dropped because a scan covers the
         * whole tree.
         */
        internal fun foldersToScan(
            changed: Collection<String>,
            isDirectory: (String) -> Boolean = { File(it).isDirectory },
        ): List<String> {
            val existing = changed.asSequence()
                .map { it.trimEnd('/') }
                .filter { it.isNotEmpty() && !isInRecycleBin(it) }
                .mapNotNull { nearestExistingDirectory(it, isDirectory) }
                .toSortedSet(compareBy<String> { it.length }.thenBy { it })
            val roots = ArrayList<String>(existing.size)
            for (path in existing) {
                if (roots.none { path.startsWith("$it/") }) roots += path
            }
            return roots
        }

        private fun isInRecycleBin(path: String): Boolean =
            path.split('/').any { it == RECYCLE_BIN_FOLDER_NAME }

        private fun nearestExistingDirectory(path: String, isDirectory: (String) -> Boolean): String? {
            var current = path
            while (isInsideVolume(current)) {
                if (isDirectory(current)) return current
                current = current.substringBeforeLast('/', missingDelimiterValue = "")
            }
            return null
        }

        /** Never climbs to "/storage" or "/storage/emulated": scanning those would walk every volume. */
        private fun isInsideVolume(path: String): Boolean {
            val segments = path.split('/').filter { it.isNotEmpty() }
            return when {
                segments.size < 2 -> false
                segments[0] == "storage" && segments[1] == "emulated" -> segments.size >= 3
                else -> true
            }
        }
    }
}
