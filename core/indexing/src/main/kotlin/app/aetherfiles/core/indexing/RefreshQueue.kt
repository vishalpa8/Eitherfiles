package app.aetherfiles.core.indexing

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay

/**
 * Folder sync requests merged per path, so a burst of change signals or folder opens costs one sync
 * per folder. A forced request stays forced when merged with an ordinary one.
 */
internal class RefreshQueue {
    private val pending = LinkedHashMap<String, Boolean>()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    fun offer(path: String, force: Boolean) {
        synchronized(pending) { pending[path] = force || pending[path] == true }
        signal.trySend(Unit)
    }

    /** Waits for a request, lets the burst settle for [settleMs], then takes everything pending (path to force). */
    suspend fun awaitBatch(settleMs: Long): Map<String, Boolean> {
        signal.receive()
        delay(settleMs)
        return synchronized(pending) { LinkedHashMap(pending).also { pending.clear() } }
    }
}
