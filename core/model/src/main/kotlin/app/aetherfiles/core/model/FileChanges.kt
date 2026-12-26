package app.aetherfiles.core.model

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.CopyOnWriteArraySet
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
 *
 * Each collector gets its own pending set: a burst while it is busy is merged into one change
 * rather than dropped, so no folder is ever left stale.
 */
@Singleton
class FileChangeNotifier @Inject constructor() {
    private class Subscriber {
        val pending = LinkedHashSet<StorageReference>()
        val signal = Channel<Unit>(Channel.CONFLATED)
    }

    private val subscribers = CopyOnWriteArraySet<Subscriber>()

    val changes: Flow<FileChange> = flow {
        val subscriber = Subscriber()
        subscribers += subscriber
        try {
            while (true) {
                subscriber.signal.receive()
                val batch = synchronized(subscriber) {
                    subscriber.pending.toSet().also { subscriber.pending.clear() }
                }
                if (batch.isNotEmpty()) emit(FileChange(batch))
            }
        } finally {
            subscribers -= subscriber
        }
    }

    fun notifyChanged(directories: Collection<StorageReference?>) {
        val dirs = directories.filterNotNull()
        if (dirs.isEmpty()) return
        for (subscriber in subscribers) {
            synchronized(subscriber) { subscriber.pending += dirs }
            subscriber.signal.trySend(Unit)
        }
    }
}
