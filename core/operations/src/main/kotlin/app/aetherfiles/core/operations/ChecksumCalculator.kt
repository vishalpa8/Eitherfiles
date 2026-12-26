package app.aetherfiles.core.operations

import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.runSuspendCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Bounded-memory incremental checksum calculator supporting SHA-256 and SHA-512.
 * Never loads entire files into memory and checks coroutine cancellation per chunk.
 */
@Singleton
class ChecksumCalculator @Inject constructor(
    private val providerLookup: ProviderLookup,
) {
    suspend fun compute(
        input: InputStream,
        algorithm: ChecksumAlgorithm,
        bufferBytes: Int = DEFAULT_BUFFER_BYTES,
    ): String {
        val jca = requireNotNull(algorithm.jcaName) { "ChecksumAlgorithm.NONE cannot be hashed." }
        val digest = MessageDigest.getInstance(jca)
        val buffer = ByteArray(bufferBytes.coerceIn(MIN_BUFFER_BYTES, MAX_BUFFER_BYTES))
        while (true) {
            currentCoroutineContext().ensureActive()
            val read = input.read(buffer)
            if (read == -1) break
            if (read > 0) {
                digest.update(buffer, 0, read)
            }
        }
        return toHex(digest.digest())
    }

    suspend fun computeForFile(
        file: File,
        algorithm: ChecksumAlgorithm,
        bufferBytes: Int = DEFAULT_BUFFER_BYTES,
    ): String = withContext(Dispatchers.IO) {
        Files.newInputStream(file.toPath()).use { stream ->
            compute(stream, algorithm, bufferBytes)
        }
    }

    suspend fun computeForReference(
        reference: StorageReference,
        algorithm: ChecksumAlgorithm,
    ): Result<String> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val provider = providerLookup.providerFor(reference.providerId)
            provider.openInputStream(reference).getOrThrow().use { stream ->
                compute(stream, algorithm)
            }
        }
    }

    companion object {
        private const val MIN_BUFFER_BYTES = 64 * 1024
        private const val DEFAULT_BUFFER_BYTES = 256 * 1024
        private const val MAX_BUFFER_BYTES = 1024 * 1024
        private val HEX_CHARS = "0123456789abcdef".toCharArray()

        fun toHex(bytes: ByteArray): String {
            val out = CharArray(bytes.size * 2)
            for (i in bytes.indices) {
                val v = bytes[i].toInt() and 0xFF
                out[i * 2] = HEX_CHARS[v ushr 4]
                out[i * 2 + 1] = HEX_CHARS[v and 0x0F]
            }
            return String(out)
        }
    }
}
