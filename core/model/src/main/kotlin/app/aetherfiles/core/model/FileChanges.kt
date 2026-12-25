package app.aetherfiles.core.model

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Hidden Recycle Bin folder kept at the root of each storage volume; never indexed or searched. */
const val RECYCLE_BIN_FOLDER_NAME = ".AetherTrash"

/** Folders whose direct contents changed (items added, removed, or renamed). */
data class FileChange(val directories: Set<StorageReference>)

/**
 * App-wide signal that files changed on disk. Whatever changes files (operations, Recycle Bin)
 * reports the affected folders here, and every view that caches listings (browser, analyzer,
 * duplicates, the index) refreshes from it, so all screens agree after a delete or restore.
 */
@Singleton
class FileChangeNotifier @Inject constructor() {
    private val _changes = MutableSharedFlow<FileChange>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val changes: SharedFlow<FileChange> = _changes.asSharedFlow()

    fun notifyChanged(directories: Collection<StorageReference?>) {
        val dirs = directories.filterNotNull().toSet()
        if (dirs.isNotEmpty()) _changes.tryEmit(FileChange(dirs))
    }
}
