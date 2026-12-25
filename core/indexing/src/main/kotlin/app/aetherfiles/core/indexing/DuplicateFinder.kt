package app.aetherfiles.core.indexing

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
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
 */
@Singleton
class DuplicateFinder @Inject constructor(
    private val dao: FileIndexDao,
) {
    fun scan(
        minSizeBytes: Long = DEFAULT_MIN_SIZE_BYTES,
        includeHidden: Boolean = false,
    ): Flow<DuplicateScan> = flow {
        val sizes = dao.duplicateSizeCandidates(minSizeBytes, includeHidden)
        val groups = mutableListOf<DuplicateGroup>()
        var lastEmit = 0L
        emit(DuplicateScan(emptyList(), 0, sizes.size, isComplete = false))

        sizes.forEachIndexed { index, size ->
            currentCoroutineContext().ensureActive()
            val candidates = dao.filesWithSize(size, includeHidden)
                .map { File(it.path) to it }
                .filter { (file, _) -> file.isFile && file.length() == size }
            if (candidates.size > 1) {
                candidates
                    .groupBy { (file, _) -> partialHash(file, size) }
                    .filterKeys { it != null }
                    .values
                    .filter { it.size > 1 }
                    .forEach { partialGroup ->
                        partialGroup
                            .groupBy { (file, _) -> fullHash(file) }
                            .filterKeys { it != null }
                            .values
                            .filter { it.size > 1 }
                            .forEach { exact ->
                                val ordered = exact
                                    .map { it.second }
                                    .sortedWith(compareBy({ it.modifiedEpochMs }, { it.path.length }))
                                    .map { it.toFileEntry() }
                                groups += DuplicateGroup(size, ordered)
                            }
                    }
            }
            val now = System.currentTimeMillis()
            if (now - lastEmit > EMIT_INTERVAL_MS) {
                lastEmit = now
                emit(DuplicateScan(sortedGroups(groups), index + 1, sizes.size, isComplete = false))
            }
        }
        emit(DuplicateScan(sortedGroups(groups), sizes.size, sizes.size, isComplete = true))
    }.flowOn(Dispatchers.IO)

    private fun sortedGroups(groups: List<DuplicateGroup>) = groups.sortedByDescending { it.wastedBytes }

    private fun partialHash(file: File, size: Long): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file, "r").use { raf ->
            val buffer = ByteArray(PARTIAL_CHUNK)
            val head = raf.read(buffer)
            if (head > 0) digest.update(buffer, 0, head)
            if (size > PARTIAL_CHUNK * 2L) {
                raf.seek(size - PARTIAL_CHUNK)
                val tail = raf.read(buffer)
                if (tail > 0) digest.update(buffer, 0, tail)
            }
        }
        digest.digest().toHex()
    }.getOrNull()

    private suspend fun fullHash(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(FULL_BUFFER).use { input ->
            val buffer = ByteArray(FULL_BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        digest.digest().toHex()
    }.getOrNull()

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    companion object {
        const val DEFAULT_MIN_SIZE_BYTES = 100L * 1024
        private const val PARTIAL_CHUNK = 64 * 1024
        private const val FULL_BUFFER = 256 * 1024
        private const val EMIT_INTERVAL_MS = 250L
    }
}
