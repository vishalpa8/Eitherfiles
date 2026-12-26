package app.aetherfiles.core.indexing

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.local.readAttributesOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** Files with identical content. [files] is ordered with the suggested original first. */
data class DuplicateGroup(
    val sizeBytes: Long,
    val files: List<FileEntry>,
) {
    val wastedBytes: Long get() = sizeBytes * (files.size - 1)
}

data class DuplicateScan(
    val groups: List<DuplicateGroup>,
    val checkedSizes: Int,
    val totalSizes: Int,
    val isComplete: Boolean,
)

/**
 * Finds duplicates in three passes so only real candidates are read fully:
 * equal size (from the index), then a hash of the first and last chunk, then a full SHA-256.
 * Sizes are checked a few at a time in parallel.
 */
@Singleton
class DuplicateFinder @Inject constructor(
    private val dao: FileIndexDao,
) {
    private data class VerifiedCandidate(
        val row: FileIndexEntity,
        val fileKey: Any?,
    )

    fun scan(
        minSizeBytes: Long = DEFAULT_MIN_SIZE_BYTES,
        includeHidden: Boolean = false,
    ): Flow<DuplicateScan> = channelFlow {
        val sizes = dao.duplicateSizeCandidates(minSizeBytes, includeHidden)
        val groups = ConcurrentLinkedQueue<DuplicateGroup>()
        val checked = AtomicInteger()
        val emitMutex = Mutex()
        var lastEmitMs = 0L
        send(DuplicateScan(emptyList(), 0, sizes.size, isComplete = false))

        sizes.chunked(SIZES_PER_QUERY).forEach { chunk ->
            val candidatesBySize = dao.filesWithSizes(chunk, includeHidden).groupBy { it.sizeBytes }
            coroutineScope {
                chunk.forEach { size ->
                    launch(hashing) {
                        groups += duplicatesOfSize(size, candidatesBySize[size].orEmpty())
                        val done = checked.incrementAndGet()
                        emitMutex.withLock {
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMs > EMIT_INTERVAL_MS) {
                                lastEmitMs = now
                                send(DuplicateScan(sortedGroups(groups), done, sizes.size, isComplete = false))
                            }
                        }
                    }
                }
            }
        }
        emitMutex.withLock {
            send(DuplicateScan(sortedGroups(groups), sizes.size, sizes.size, isComplete = true))
        }
    }.flowOn(Dispatchers.IO)

    private fun sortedGroups(groups: Collection<DuplicateGroup>) = groups.sortedByDescending { it.wastedBytes }

    private suspend fun duplicatesOfSize(size: Long, rows: List<FileIndexEntity>): List<DuplicateGroup> {
        val candidates = rows
            .mapNotNull { row ->
                val attrs = File(row.path).readAttributesOrNull(followLinks = false)
                // The time read here (before hashing) lets post-hash verification and later delete
                // confirm the file is still exactly what was hashed.
                if (attrs == null || attrs.isSymbolicLink || !attrs.isRegularFile || attrs.size() != size) {
                    null
                } else {
                    VerifiedCandidate(
                        row = row.copy(modifiedEpochMs = attrs.lastModifiedTime().toMillis()),
                        fileKey = attrs.fileKey(),
                    )
                }
            }
            // Hard links share a file key; removing one of them frees nothing.
            .distinctBy { it.fileKey ?: it.row.path }
        if (candidates.size < 2) return emptyList()
        return candidates
            .groupBy { partialHash(File(it.row.path), size) }
            .filterKeys { it != null }
            .values
            .filter { it.size > 1 }
            .flatMap { partialGroup ->
                partialGroup
                    .groupBy { fullHash(it, size) }
                    .filterKeys { it != null }
                    .values
                    .filter { it.size > 1 }
            }
            .map { exact ->
                val ordered = exact
                    .map { it.row }
                    .sortedWith(compareBy({ it.modifiedEpochMs }, { it.path.length }))
                    .map { it.toFileEntry() }
                DuplicateGroup(size, ordered)
            }
    }

    private fun partialHash(file: File, size: Long): String? = runCatching {
        val attrs = file.readAttributesOrNull(followLinks = false) ?: return null
        if (attrs.isSymbolicLink || !attrs.isRegularFile || attrs.size() != size) return null
        val digest = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { raf ->
            val buffer = ByteArray(PARTIAL_CHUNK)
            val head = raf.read(buffer)
            if (head > 0) digest.update(buffer, 0, head)
            if (size > PARTIAL_CHUNK.toLong()) {
                val tailOffset = maxOf(PARTIAL_CHUNK.toLong(), size - PARTIAL_CHUNK.toLong())
                raf.seek(tailOffset)
                val tail = raf.read(buffer)
                if (tail > 0) digest.update(buffer, 0, tail)
            }
        }
        digest.digest().toHex()
    }.getOrNull()

    private suspend fun fullHash(candidate: VerifiedCandidate, expectedSize: Long): String? = try {
        val file = File(candidate.row.path)
        val before = file.readAttributesOrNull(followLinks = false)
        if (before == null || before.isSymbolicLink || !before.isRegularFile || before.size() != expectedSize) {
            return null
        }
        val digest = MessageDigest.getInstance("SHA-256")
        var totalRead = 0L
        file.inputStream().use { input ->
            val buffer = ByteArray(FULL_BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
                totalRead += read
                if (totalRead > expectedSize) return null
            }
        }
        if (totalRead != expectedSize) return null
        // Re-stat without following links to guarantee the file wasn't modified or replaced during hashing.
        val after = file.readAttributesOrNull(followLinks = false) ?: return null
        val unchanged = !after.isSymbolicLink &&
            after.isRegularFile &&
            after.size() == expectedSize &&
            after.lastModifiedTime().toMillis() == candidate.row.modifiedEpochMs &&
            (candidate.fileKey == null || after.fileKey() == candidate.fileKey)
        if (!unchanged) null else digest.digest().toHex()
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

    companion object {
        const val DEFAULT_MIN_SIZE_BYTES = 100L * 1024
        private const val PARTIAL_CHUNK = 64 * 1024
        private const val FULL_BUFFER = 256 * 1024
        private const val EMIT_INTERVAL_MS = 250L
        private const val SIZES_PER_QUERY = 100
        private const val HASH_PARALLELISM = 3
        private val hashing = Dispatchers.IO.limitedParallelism(HASH_PARALLELISM)
    }
}

private const val HEX_DIGITS = "0123456789abcdef"

internal fun ByteArray.toHex(): String {
    val chars = CharArray(size * 2)
    forEachIndexed { i, byte ->
        val value = byte.toInt() and 0xFF
        chars[i * 2] = HEX_DIGITS[value ushr 4]
        chars[i * 2 + 1] = HEX_DIGITS[value and 0x0F]
    }
    return String(chars)
}
