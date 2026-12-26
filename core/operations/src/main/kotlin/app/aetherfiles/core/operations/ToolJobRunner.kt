package app.aetherfiles.core.operations

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class ToolJob(val id: String, val title: String)

/**
 * Runs PDF and archive jobs outside any screen. Leaving the screen used to cancel them halfway; here
 * they finish (the caller just stops waiting), and the transfer service keeps the app alive meanwhile.
 */
@Singleton
class ToolJobRunner @Inject constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _running = MutableStateFlow<List<ToolJob>>(emptyList())
    val running: StateFlow<List<ToolJob>> = _running.asStateFlow()

    suspend fun <T> run(title: String, block: suspend () -> T): T {
        val job = ToolJob(UUID.randomUUID().toString(), title)
        _running.update { it + job }
        val work = scope.async {
            try {
                block()
            } finally {
                _running.update { list -> list - job }
            }
        }
        return work.await()
    }
}
