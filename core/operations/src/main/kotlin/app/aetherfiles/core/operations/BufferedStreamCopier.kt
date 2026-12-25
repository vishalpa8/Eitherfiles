package app.aetherfiles.core.operations

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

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
    suspend fun copy(
        input: InputStream,
        output: OutputStream,
        bufferBytes: Int = defaultBufferBytes,
        digest: MessageDigest? = null,
        shouldPause: () -> Boolean = { false },
        onBytesDelta: (delta: Long) -> Unit = {},
    ): Long {
        val safeBufferSize = bufferBytes.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES)
        val buffer = ByteArray(safeBufferSize)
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
     */
    suspend fun copyLocalResumable(
        sourceFile: File,
        tempFile: File,
        startOffset: Long,
        bufferBytes: Int = defaultBufferBytes,
        shouldPause: () -> Boolean = { false },
        onBytesDelta: (delta: Long) -> Unit = {},
    ): Long {
        val safeBufferSize = bufferBytes.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES)
        val buffer = ByteArray(safeBufferSize)
        var totalPosition = startOffset.coerceAtLeast(0L)
        var pendingDelta = 0L
        var lastReportMs = System.currentTimeMillis()

        RandomAccessFile(sourceFile, "r").use { src ->
            RandomAccessFile(tempFile, "rw").use { dst ->
                if (totalPosition > 0L) {
                    src.seek(totalPosition)
                    dst.seek(totalPosition)
                    dst.setLength(totalPosition)
                } else {
                    dst.setLength(0L)
                }

                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (shouldPause()) {
                        dst.fd.sync()
                        if (pendingDelta > 0L) onBytesDelta(pendingDelta)
                        throw OperationPausedException(totalPosition)
                    }
                    val read = src.read(buffer)
                    if (read == -1) break
                    if (read > 0) {
                        dst.write(buffer, 0, read)
                        totalPosition += read
                        pendingDelta += read

                        val now = System.currentTimeMillis()
                        if (now - lastReportMs >= PROGRESS_THROTTLE_MS) {
                            onBytesDelta(pendingDelta)
                            pendingDelta = 0L
                            lastReportMs = now
                        }
                    }
                }
                dst.fd.sync()
            }
        }
        if (pendingDelta > 0L) {
            onBytesDelta(pendingDelta)
        }
        return totalPosition
    }

    companion object {
        const val MIN_BUFFER_BYTES = 64 * 1024
        const val DEFAULT_BUFFER_BYTES = 256 * 1024
        const val MAX_BUFFER_BYTES = 1024 * 1024
        private const val PROGRESS_THROTTLE_MS = 100L
    }
}
