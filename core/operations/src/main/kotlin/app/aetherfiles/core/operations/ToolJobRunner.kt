package app.aetherfiles.core.operations

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

data class ToolJob(val id: String, val title: String)

/**
 * Runs PDF, archive and file-save jobs outside any screen. Leaving the screen stops the caller
 * waiting while the work finishes cleanly, and [cancel] / [cancelAll] allow explicit cancellation
 * or Android FGS timeout shutdown. Optional [lockKey] serializes in-place writes to the same file.
 */
@Singleton
class ToolJobRunner @Inject constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val keyLocks = ConcurrentHashMap<String, Mutex>()

    private val _running = MutableStateFlow<List<ToolJob>>(emptyList())
    val running: StateFlow<List<ToolJob>> = _running.asStateFlow()

    suspend fun <T> run(title: String, lockKey: String? = null, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val job = ToolJob(UUID.randomUUID().toString(), title)
        val work = scope.async {
            _running.update { it + job }
            try {
                if (lockKey != null) {
                    val mutex = keyLocks.computeIfAbsent(lockKey) { Mutex() }
                    mutex.withLock { block() }
                } else {
                    block()
                }
            } finally {
                activeJobs.remove(job.id)
                _running.update { list -> list - job }
            }
        }
        activeJobs[job.id] = work
        work.invokeOnCompletion { cause ->
            if (cause != null && cause !is CancellationException) {
                Log.w(TAG, "Background tool job '${job.title}' failed", cause)
            }
        }
        return work.await()
    }

    fun cancel(jobId: String) {
        activeJobs.remove(jobId)?.cancel()
    }

    fun cancelAll() {
        val ids = activeJobs.keys.toList()
        ids.forEach { id -> activeJobs.remove(id)?.cancel() }
    }

    private companion object {
        const val TAG = "ToolJobRunner"
    }
}
