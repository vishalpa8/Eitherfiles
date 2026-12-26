package app.aetherfiles.core.operations

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentLinkedQueue

internal class OperationPausedException(
    val bytesCopied: Long,
) : Exception("Operation paused by user")

data class CopyStreamOutcome(
    val totalBytes: Long,
    val sourceDigestHex: String? = null,
)

/**
 * Bounded-memory streaming copier supporting cooperative pause, incremental single-pass
 * MessageDigest calculation, and seekable local byte-offset resumption.
 */
class BufferedStreamCopier(
    private val defaultBufferBytes: Int = DEFAULT_BUFFER_BYTES,
) {
    private val bufferPool = ConcurrentLinkedQueue<ByteArray>()

    private fun borrowBuffer(size: Int): ByteArray {
        val pooled = bufferPool.poll()
        return if (pooled != null && pooled.size == size) pooled else ByteArray(size)
    }

    private fun returnBuffer(buffer: ByteArray) {
        if (bufferPool.size < MAX_POOLED_BUFFERS) bufferPool.offer(buffer)
    }

    suspend fun copy(
        input: InputStream,
        output: OutputStream,
        bufferBytes: Int = defaultBufferBytes,
        digest: MessageDigest? = null,
        shouldPause: () -> Boolean = { false },
        onBytesDelta: (delta: Long) -> Unit = {},
    ): Long {
        val buffer = borrowBuffer(bufferBytes.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES))
        try {
            return copyWith(buffer, input, output, digest, shouldPause, onBytesDelta)
        } finally {
            returnBuffer(buffer)
        }
    }

    private suspend fun copyWith(
        buffer: ByteArray,
        input: InputStream,
        output: OutputStream,
        digest: MessageDigest?,
        shouldPause: () -> Boolean,
        onBytesDelta: (delta: Long) -> Unit,
    ): Long {
        var totalCopied = 0L
        var pendingDelta = 0L
        var lastReportMs = System.currentTimeMillis()

        while (true) {
            currentCoroutineContext().ensureActive()
            if (shouldPause()) {
                output.flush()
                if (pendingDelta > 0L) onBytesDelta(pendingDelta)
                throw OperationPausedException(totalCopied)
            }
            val read = input.read(buffer)
            if (read == -1) break
            if (read > 0) {
                output.write(buffer, 0, read)
                digest?.update(buffer, 0, read)
                totalCopied += read
                pendingDelta += read

                val now = System.currentTimeMillis()
                if (now - lastReportMs >= PROGRESS_THROTTLE_MS) {
                    onBytesDelta(pendingDelta)
                    pendingDelta = 0L
                    lastReportMs = now
                }
            }
        }
        output.flush()
        if (pendingDelta > 0L) {
            onBytesDelta(pendingDelta)
        }
        return totalCopied
    }

    /**
     * Seekable local-to-local transfer that safely resumes from [startOffset] when a valid
     * partial temp file already exists, avoiding redundant re-transfer of already written bytes.
     *
     * Bytes move inside the kernel ([FileChannel.transferTo]) in bounded chunks, so there's no
     * user-space buffer on the hot path and pause / progress still apply between chunks.
     * [syncOnComplete] forces the data to disk at the end; it is only needed when the source is
     * deleted afterwards (moves). Plain copies leave that to the OS.
     */
    suspend fun copyLocalResumable(
        sourceFile: File,
        tempFile: File,
        startOffset: Long,
        bufferBytes: Int = defaultBufferBytes,
        syncOnComplete: Boolean = true,
        shouldPause: () -> Boolean = { false },
        onBytesDelta: (delta: Long) -> Unit = {},
    ): Long {
        var position = startOffset.coerceAtLeast(0L)
        var pendingDelta = 0L
        var lastReportMs = System.currentTimeMillis()
        var fallback: ByteBuffer? = null

        FileChannel.open(sourceFile.toPath(), StandardOpenOption.READ).use { src ->
            FileChannel.open(tempFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { dst ->
                dst.truncate(position)
                dst.position(position)
                val size = src.size()

                while (position < size) {
                    currentCoroutineContext().ensureActive()
                    if (shouldPause()) {
                        dst.force(false)
                        if (pendingDelta > 0L) onBytesDelta(pendingDelta)
                        throw OperationPausedException(position)
                    }
                    var moved = src.transferTo(position, minOf(TRANSFER_CHUNK_BYTES, size - position), dst)
                    if (moved <= 0L) {
                        // Some file systems refuse in-kernel copies; read and write the chunk instead.
                        val buffer = fallback ?: ByteBuffer.allocateDirect(
                            bufferBytes.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES),
                        ).also { fallback = it }
                        buffer.clear()
                        val read = src.read(buffer, position)
                        if (read <= 0) break
                        buffer.flip()
                        while (buffer.hasRemaining()) dst.write(buffer)
                        moved = read.toLong()
                    }
                    position += moved
                    pendingDelta += moved

                    val now = System.currentTimeMillis()
                    if (now - lastReportMs >= PROGRESS_THROTTLE_MS) {
                        onBytesDelta(pendingDelta)
                        pendingDelta = 0L
                        lastReportMs = now
                    }
                }
                if (syncOnComplete) dst.force(false)
            }
        }
        if (pendingDelta > 0L) {
            onBytesDelta(pendingDelta)
        }
        return position
    }

    /**
     * Whether the last [windowBytes] of the first [length] bytes of [partial] equal the same range of
     * [source]: a cheap check that a partial copy left by an earlier run is still intact.
     */
    fun prefixTailMatches(source: File, partial: File, length: Long, windowBytes: Long): Boolean = runCatching {
        if (length <= 0L || source.length() < length || partial.length() < length) return@runCatching false
        val start = (length - windowBytes).coerceAtLeast(0L)
        FileChannel.open(source.toPath(), StandardOpenOption.READ).use { a ->
            FileChannel.open(partial.toPath(), StandardOpenOption.READ).use { b ->
                rangesEqual(a, b, start, length - start)
            }
        }
    }.getOrDefault(false)

    private fun rangesEqual(a: FileChannel, b: FileChannel, start: Long, count: Long): Boolean {
        val bufA = ByteBuffer.allocate(COMPARE_CHUNK_BYTES)
        val bufB = ByteBuffer.allocate(COMPARE_CHUNK_BYTES)
        var position = start
        val end = start + count
        while (position < end) {
            val want = minOf(COMPARE_CHUNK_BYTES.toLong(), end - position).toInt()
            bufA.clear()
            bufA.limit(want)
            bufB.clear()
            bufB.limit(want)
            if (!readFully(a, bufA, position) || !readFully(b, bufB, position)) return false
            bufA.flip()
            bufB.flip()
            if (bufA != bufB) return false
            position += want
        }
        return true
    }

    private fun readFully(channel: FileChannel, buffer: ByteBuffer, position: Long): Boolean {
        var offset = position
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer, offset)
            if (read <= 0) return false
            offset += read
        }
        return true
    }

    /** Byte-for-byte comparison of two streams to their end. */
    suspend fun streamsEqual(a: InputStream, b: InputStream, bufferBytes: Int = defaultBufferBytes): Boolean {
        val size = bufferBytes.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES)
        val bufA = ByteArray(size)
        val bufB = ByteArray(size)
        while (true) {
            currentCoroutineContext().ensureActive()
            val readA = readUpTo(a, bufA)
            val readB = readUpTo(b, bufB)
            if (readA != readB) return false
            for (i in 0 until readA) if (bufA[i] != bufB[i]) return false
            if (readA < size) return true
        }
    }

    /** Fills [buffer] unless the stream ends first; returns how many bytes were read. */
    private fun readUpTo(input: InputStream, buffer: ByteArray): Int {
        var filled = 0
        while (filled < buffer.size) {
            val read = input.read(buffer, filled, buffer.size - filled)
            if (read < 0) break
            filled += read
        }
        return filled
    }

    companion object {
        private const val COMPARE_CHUNK_BYTES = 256 * 1024
        const val MIN_BUFFER_BYTES = 64 * 1024
        const val DEFAULT_BUFFER_BYTES = 256 * 1024
        const val MAX_BUFFER_BYTES = 1024 * 1024
        private const val TRANSFER_CHUNK_BYTES = 8L * 1024 * 1024
        private const val MAX_POOLED_BUFFERS = 8
        private const val PROGRESS_THROTTLE_MS = 100L
    }
}
