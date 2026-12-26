package app.aetherfiles.core.operations

import app.aetherfiles.core.model.AtomicFileWriter
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FilterSpec
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.StorageReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.nio.file.Files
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
        if (maxResults <= 0) {
            emit(SearchSnapshot(matches = emptyList(), scannedCount = 0, isComplete = true, isTruncated = false))
            return@flow
        }
        val matches = mutableListOf<FileEntry>()
        val seenMatchKeys = HashSet<String>()
        var scanned = 0
        var truncated = false
        var lastEmitMonoMs = System.nanoTime() / 1_000_000L
        val visited = HashSet<String>()
        val queue = ArrayDeque<Pair<StorageReference, Int>>()
        roots.forEach { queue.add(it to 0) }

        while (queue.isNotEmpty() && !truncated) {
            currentCoroutineContext().ensureActive()
            val (dirRef, depth) = queue.removeFirst()
            val visitKey = visitKeyFor(dirRef)
            if (!visited.add(visitKey)) continue

            val provider = runCatching { providerLookup.providerFor(dirRef.providerId) }.getOrNull() ?: continue
            val listing = provider.listChildren(dirRef, showHidden = filter.showHidden)
            listing.exceptionOrNull()?.let { err ->
                if (err is CancellationException) throw err
            }
            val children = listing.getOrNull() ?: continue

            for (entry in children) {
                currentCoroutineContext().ensureActive()
                if (shouldSkipEntry(entry)) continue
                scanned++
                if (FileFormatters.matchesFilter(entry, filter)) {
                    if (matches.size >= maxResults) {
                        if (entry.reference.stableKey !in seenMatchKeys) {
                            truncated = true
                            break
                        }
                    } else if (seenMatchKeys.add(entry.reference.stableKey)) {
                        matches += entry
                    }
                }
                if (entry.isDirectory && depth < maxDepth && !isLocalSymlink(entry.reference)) {
                    queue.add(entry.reference to (depth + 1))
                }
                val now = System.nanoTime() / 1_000_000L
                if (now - lastEmitMonoMs >= EMIT_INTERVAL_MS) {
                    emit(SearchSnapshot(matches = matches.toList(), scannedCount = scanned, isComplete = false))
                    lastEmitMonoMs = now
                }
            }
        }

        emit(
            SearchSnapshot(
                matches = matches.toList(),
                scannedCount = scanned,
                isComplete = true,
                isTruncated = truncated,
            ),
        )
    }.flowOn(Dispatchers.IO)

    private fun shouldSkipEntry(entry: FileEntry): Boolean {
        if (entry.name == RECYCLE_BIN_FOLDER_NAME || entry.name == ".aether_trash") return true
        if (!entry.isDirectory && entry.name.endsWith(AtomicFileWriter.PART_SUFFIX)) return true
        return false
    }

    private fun visitKeyFor(ref: StorageReference): String {
        if (ref.providerId != LOCAL_PROVIDER_ID) return ref.stableKey
        val canonical = runCatching { File(ref.id).canonicalPath }.getOrDefault(ref.id)
        return "${ref.providerId}::$canonical"
    }

    private fun isLocalSymlink(ref: StorageReference): Boolean {
        if (ref.providerId != LOCAL_PROVIDER_ID) return false
        return runCatching { Files.isSymbolicLink(File(ref.id).toPath()) }.getOrDefault(false)
    }

    companion object {
        const val DEFAULT_MAX_RESULTS = 500

        // Deep enough for real folder trees; canonical path tracking prevents symlink-cycle loops.
        const val DEFAULT_MAX_DEPTH = 64
        private const val EMIT_INTERVAL_MS = 120L
        private const val LOCAL_PROVIDER_ID = "local"
    }
}
