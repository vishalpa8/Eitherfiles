package app.aetherfiles.core.operations

import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FilterSpec
import app.aetherfiles.core.model.StorageReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import javax.inject.Inject
import javax.inject.Singleton

data class SearchSnapshot(
    val matches: List<FileEntry>,
    val scannedCount: Int,
    val isComplete: Boolean,
    /** The search stopped at its result limit; more matches may exist. */
    val isTruncated: Boolean = false,
)

/**
 * Cancellable, incremental breadth-first search across any registered StorageProvider roots.
 * Emits progressive batches so the UI stays responsive even on large directory trees.
 */
@Singleton
class LocalSearchEngine @Inject constructor(
    private val providerLookup: ProviderLookup,
) {
    fun search(
        roots: List<StorageReference>,
        filter: FilterSpec,
        maxResults: Int = DEFAULT_MAX_RESULTS,
        maxDepth: Int = DEFAULT_MAX_DEPTH,
    ): Flow<SearchSnapshot> = flow {
        val matches = mutableListOf<FileEntry>()
        var scanned = 0
        var lastEmitMs = System.currentTimeMillis()
        val visited = HashSet<String>()
        val queue = ArrayDeque<Pair<StorageReference, Int>>()
        roots.forEach { queue.add(it to 0) }

        while (queue.isNotEmpty() && matches.size < maxResults) {
            currentCoroutineContext().ensureActive()
            val (dirRef, depth) = queue.removeFirst()
            if (!visited.add(dirRef.stableKey)) continue

            val provider = runCatching { providerLookup.providerFor(dirRef.providerId) }.getOrNull() ?: continue
            val children = provider.listChildren(dirRef, showHidden = filter.showHidden)
                .getOrNull() ?: continue

            for (entry in children) {
                currentCoroutineContext().ensureActive()
                scanned++
                if (FileFormatters.matchesFilter(entry, filter)) {
                    matches += entry
                    if (matches.size >= maxResults) break
                }
                if (entry.isDirectory && depth < maxDepth) {
                    queue.add(entry.reference to (depth + 1))
                }
            }

            val now = System.currentTimeMillis()
            if (now - lastEmitMs >= EMIT_INTERVAL_MS) {
                emit(SearchSnapshot(matches = matches.toList(), scannedCount = scanned, isComplete = false))
                lastEmitMs = now
            }
        }

        emit(
            SearchSnapshot(
                matches = matches.toList(),
                scannedCount = scanned,
                isComplete = true,
                isTruncated = matches.size >= maxResults,
            ),
        )
    }.flowOn(Dispatchers.IO)

    companion object {
        const val DEFAULT_MAX_RESULTS = 500

        // Deep enough for real folder trees; it only stops folder links that loop back up.
        const val DEFAULT_MAX_DEPTH = 64
        private const val EMIT_INTERVAL_MS = 120L
    }
}
