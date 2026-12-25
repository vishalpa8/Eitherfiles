package app.aetherfiles.core.archive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Multi-format archive inspection, safe extraction (Zip Slip + bomb protected), and AES-256 ZIP creation.
 */
@Singleton
class ArchiveEngine @Inject constructor() {

    fun detectFormat(fileName: String): ArchiveFormat? {
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> ArchiveFormat.TAR_GZ
            lower.endsWith(".tar.bz2") || lower.endsWith(".tbz2") || lower.endsWith(".tbz") -> ArchiveFormat.TAR_BZ2
            lower.endsWith(".tar.xz") || lower.endsWith(".txz") -> ArchiveFormat.TAR_XZ
            lower.endsWith(".tar.zst") || lower.endsWith(".tzst") -> ArchiveFormat.TAR_ZST
            lower.endsWith(".zip") || lower.endsWith(".jar") -> ArchiveFormat.ZIP
            lower.endsWith(".7z") -> ArchiveFormat.SEVEN_Z
            lower.endsWith(".tar") -> ArchiveFormat.TAR
            lower.endsWith(".gz") -> ArchiveFormat.GZIP
            lower.endsWith(".bz2") -> ArchiveFormat.BZIP2
            lower.endsWith(".xz") -> ArchiveFormat.XZ
            lower.endsWith(".zst") -> ArchiveFormat.ZSTD
            else -> null
        }
    }

    fun isArchive(fileName: String): Boolean = detectFormat(fileName) != null

    /** Suggests a clean folder name for "Extract to folder" (strips multi-part extensions like `.tar.gz`). */
    fun defaultExtractFolderName(fileName: String): String {
        val lower = fileName.lowercase(Locale.ROOT)
        val suffix = listOf(".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst", ".tgz", ".tbz2", ".txz", ".tzst")
            .firstOrNull { lower.endsWith(it) }
        val stripped = if (suffix != null) {
            fileName.dropLast(suffix.length)
        } else {
            val dot = fileName.lastIndexOf('.')
            if (dot > 0) fileName.substring(0, dot) else fileName
        }
        return stripped.ifBlank { "Extracted" }
    }

    suspend fun inspect(
        archiveFile: File,
        password: String? = null,
    ): ArchiveInspection = withContext(Dispatchers.IO) {
        val format = detectFormat(archiveFile.name)
            ?: throw ArchiveException.UnsupportedFormat("Unsupported archive format: ${archiveFile.name}")

        when (format) {
            ArchiveFormat.ZIP -> inspectZip(archiveFile, password)
            ArchiveFormat.SEVEN_Z -> inspectSevenZ(archiveFile, password)
            ArchiveFormat.TAR,
            ArchiveFormat.TAR_GZ,
            ArchiveFormat.TAR_BZ2,
            ArchiveFormat.TAR_XZ,
            ArchiveFormat.TAR_ZST,
            -> inspectTar(archiveFile, format)
            ArchiveFormat.GZIP,
            ArchiveFormat.BZIP2,
            ArchiveFormat.XZ,
            ArchiveFormat.ZSTD,
            -> {
                val innerName = defaultExtractFolderName(archiveFile.name)
                ArchiveInspection(
                    file = archiveFile,
                    format = format,
                    entries = listOf(
                        ArchiveEntryInfo(
                            path = innerName,
                            name = innerName,
                            isDirectory = false,
                            uncompressedBytes = -1L,
                            compressedBytes = archiveFile.length(),
                            isEncrypted = false,
                            lastModifiedEpochMs = archiveFile.lastModified(),
                        ),
                    ),
                    isEncrypted = false,
                    totalUncompressedBytes = -1L,
                )
            }
        }
    }

    suspend fun extract(
        archiveFile: File,
        destinationDir: File,
        password: String? = null,
        limits: ArchiveSecurityLimits = ArchiveSecurityLimits(),
        onProgress: (ArchiveProgress) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        val format = detectFormat(archiveFile.name)
            ?: throw ArchiveException.UnsupportedFormat("Unsupported archive format: ${archiveFile.name}")

        if (!destinationDir.exists() && !destinationDir.mkdirs()) {
            throw ArchiveException("Couldn't create destination folder.")
        }
        val canonicalDest = destinationDir.canonicalFile
        val guard = ExtractionGuard(
            canonicalDest = canonicalDest,
            archiveSizeBytes = archiveFile.length().coerceAtLeast(1L),
            limits = limits,
        )

        when (format) {
            ArchiveFormat.ZIP -> extractZip(archiveFile, password, guard, onProgress)
            ArchiveFormat.SEVEN_Z -> extractSevenZ(archiveFile, password, guard, onProgress)
            ArchiveFormat.TAR,
            ArchiveFormat.TAR_GZ,
            ArchiveFormat.TAR_BZ2,
            ArchiveFormat.TAR_XZ,
            ArchiveFormat.TAR_ZST,
            -> extractTar(archiveFile, format, guard, onProgress)
            ArchiveFormat.GZIP,
            ArchiveFormat.BZIP2,
            ArchiveFormat.XZ,
            ArchiveFormat.ZSTD,
            -> extractSingleStream(archiveFile, format, guard, onProgress)
        }
    }

    /**
     * Compresses [sources] into [destinationZip]. Writes to a `.aetherpart` sibling file first
     * and atomically renames on completion so partial archives are never left behind.
     */
    suspend fun compressToZip(
        sources: List<File>,
        destinationZip: File,
        password: String? = null,
        onProgress: (ArchiveProgress) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "Nothing selected to compress." }
        destinationZip.parentFile?.mkdirs()
        val partFile = File(destinationZip.parentFile, ".${destinationZip.name}.aetherpart")
        if (partFile.exists()) partFile.delete()

        val allFiles = mutableListOf<Pair<File, String>>()
        sources.forEach { src ->
            collectForZip(src, src.name, allFiles)
        }

        val usePassword = !password.isNullOrEmpty()
        val zipFile = if (usePassword) ZipFile(partFile, password.toCharArray()) else ZipFile(partFile)
        var bytesDone = 0L
        try {
            allFiles.forEachIndexed { idx, (file, entryPath) ->
                currentCoroutineContext().ensureActive()
                val params = ZipParameters().apply {
                    compressionMethod = CompressionMethod.DEFLATE
                    compressionLevel = CompressionLevel.NORMAL
                    fileNameInZip = entryPath
                    if (usePassword) {
                        isEncryptFiles = true
                        encryptionMethod = EncryptionMethod.AES
                        aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                    }
                }
                if (file.isDirectory) {
                    params.fileNameInZip = if (entryPath.endsWith("/")) entryPath else "$entryPath/"
                    zipFile.addFolder(file, params)
                } else {
                    zipFile.addFile(file, params)
                    bytesDone += file.length()
                }
                onProgress(
                    ArchiveProgress(
                        currentEntry = file.name,
                        processedEntries = idx + 1,
                        totalEntries = allFiles.size,
                        bytesProcessed = bytesDone,
                    ),
                )
            }
            zipFile.close()
            if (destinationZip.exists()) destinationZip.delete()
            if (!partFile.renameTo(destinationZip)) {
                throw ArchiveException("Couldn't finalize archive ${destinationZip.name}.")
            }
            destinationZip
        } catch (t: Throwable) {
            runCatching { zipFile.close() }
            partFile.delete()
            throw t
        }
    }

    private fun collectForZip(file: File, relativePath: String, out: MutableList<Pair<File, String>>) {
        if (file.isDirectory) {
            val children = file.listFiles()
            if (children.isNullOrEmpty()) {
                out += file to relativePath
            } else {
                children.forEach { child ->
                    collectForZip(child, "$relativePath/${child.name}", out)
                }
            }
        } else if (file.isFile) {
            out += file to relativePath
        }
    }

    private fun inspectZip(archiveFile: File, password: String?): ArchiveInspection {
        val zip = if (!password.isNullOrEmpty()) ZipFile(archiveFile, password.toCharArray()) else ZipFile(archiveFile)
        return zip.use { z ->
            val headers = try {
                z.fileHeaders
            } catch (e: ZipException) {
                throw mapZipException(e)
            }
            val entries = headers.map { h ->
                val cleanPath = h.fileName.trimEnd('/')
                ArchiveEntryInfo(
                    path = cleanPath,
                    name = cleanPath.substringAfterLast('/'),
                    isDirectory = h.isDirectory,
                    uncompressedBytes = h.uncompressedSize.coerceAtLeast(0L),
                    compressedBytes = h.compressedSize.coerceAtLeast(0L),
                    isEncrypted = h.isEncrypted,
                    lastModifiedEpochMs = h.lastModifiedTimeEpoch,
                )
            }
            ArchiveInspection(
                file = archiveFile,
                format = ArchiveFormat.ZIP,
                entries = entries,
                isEncrypted = headers.any { it.isEncrypted },
                totalUncompressedBytes = entries.sumOf { it.uncompressedBytes },
            )
        }
    }

    private suspend fun extractZip(
        archiveFile: File,
        password: String?,
        guard: ExtractionGuard,
        onProgress: (ArchiveProgress) -> Unit,
    ): Int {
        val zip = if (!password.isNullOrEmpty()) ZipFile(archiveFile, password.toCharArray()) else ZipFile(archiveFile)
        return zip.use { z ->
            val headers = try {
                z.fileHeaders
            } catch (e: ZipException) {
                throw mapZipException(e)
            }
            if (headers.any { it.isEncrypted } && password.isNullOrEmpty()) {
                throw ArchiveException.PasswordRequired()
            }
            var count = 0
            headers.forEachIndexed { idx, header ->
                currentCoroutineContext().ensureActive()
                val target = guard.resolveEntry(header.fileName)
                if (header.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    try {
                        z.getInputStream(header).use { input ->
                            guard.copyBounded(input, target)
                        }
                    } catch (e: ZipException) {
                        target.delete()
                        throw mapZipException(e)
                    }
                    count++
                }
                onProgress(
                    ArchiveProgress(
                        currentEntry = target.name,
                        processedEntries = idx + 1,
                        totalEntries = headers.size,
                        bytesProcessed = guard.totalBytesWritten,
                    ),
                )
            }
            count
        }
    }

    private fun inspectSevenZ(archiveFile: File, password: String?): ArchiveInspection {
        val builder = SevenZFile.builder().setFile(archiveFile)
        if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
        return try {
            builder.get().use { sz ->
                val entries = sz.entries.map { e ->
                    val clean = e.name.trimEnd('/')
                    ArchiveEntryInfo(
                        path = clean,
                        name = clean.substringAfterLast('/'),
                        isDirectory = e.isDirectory,
                        uncompressedBytes = e.size.coerceAtLeast(0L),
                        compressedBytes = -1L,
                        isEncrypted = false,
                        lastModifiedEpochMs = if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0L,
                    )
                }
                ArchiveInspection(
                    file = archiveFile,
                    format = ArchiveFormat.SEVEN_Z,
                    entries = entries,
                    isEncrypted = false,
                    totalUncompressedBytes = entries.sumOf { it.uncompressedBytes },
                )
            }
        } catch (e: Exception) {
            if (e.message?.contains("password", ignoreCase = true) == true) {
                if (password.isNullOrEmpty()) throw ArchiveException.PasswordRequired()
                else throw ArchiveException.WrongPassword()
            }
            throw ArchiveException("Couldn't read 7Z archive: ${e.message ?: "corrupted file"}", e)
        }
    }

    private suspend fun extractSevenZ(
        archiveFile: File,
        password: String?,
        guard: ExtractionGuard,
        onProgress: (ArchiveProgress) -> Unit,
    ): Int {
        val builder = SevenZFile.builder().setFile(archiveFile)
        if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
        return try {
            builder.get().use { sz ->
                val total = sz.entries.count()
                var processed = 0
                var fileCount = 0
                while (true) {
                    val entry = sz.nextEntry ?: break
                    currentCoroutineContext().ensureActive()
                    val target = guard.resolveEntry(entry.name)
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        sz.getInputStream(entry).use { input ->
                            guard.copyBounded(input, target)
                        }
                        fileCount++
                    }
                    processed++
                    onProgress(
                        ArchiveProgress(
                            currentEntry = target.name,
                            processedEntries = processed,
                            totalEntries = total,
                            bytesProcessed = guard.totalBytesWritten,
                        ),
                    )
                }
                fileCount
            }
        } catch (e: ArchiveException) {
            throw e
        } catch (e: Exception) {
            if (e.message?.contains("password", ignoreCase = true) == true) {
                if (password.isNullOrEmpty()) throw ArchiveException.PasswordRequired()
                else throw ArchiveException.WrongPassword()
            }
            throw ArchiveException("Couldn't extract 7Z archive: ${e.message ?: "error"}", e)
        }
    }

    private fun openTarStream(archiveFile: File, format: ArchiveFormat): TarArchiveInputStream {
        val buffered = BufferedInputStream(archiveFile.inputStream(), STREAM_BUFFER)
        val decompressed: InputStream = when (format) {
            ArchiveFormat.TAR -> buffered
            ArchiveFormat.TAR_GZ -> GzipCompressorInputStream(buffered, true)
            ArchiveFormat.TAR_BZ2 -> BZip2CompressorInputStream(buffered, true)
            ArchiveFormat.TAR_XZ -> XZCompressorInputStream(buffered, true)
            ArchiveFormat.TAR_ZST -> ZstdCompressorInputStream(buffered)
            else -> buffered
        }
        return TarArchiveInputStream(decompressed)
    }

    private suspend fun inspectTar(archiveFile: File, format: ArchiveFormat): ArchiveInspection {
        val entries = mutableListOf<ArchiveEntryInfo>()
        openTarStream(archiveFile, format).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                currentCoroutineContext().ensureActive()
                val clean = entry.name.trimEnd('/')
                entries += ArchiveEntryInfo(
                    path = clean,
                    name = clean.substringAfterLast('/'),
                    isDirectory = entry.isDirectory,
                    uncompressedBytes = entry.size.coerceAtLeast(0L),
                    compressedBytes = -1L,
                    isEncrypted = false,
                    lastModifiedEpochMs = entry.lastModifiedDate?.time ?: 0L,
                )
            }
        }
        return ArchiveInspection(
            file = archiveFile,
            format = format,
            entries = entries,
            isEncrypted = false,
            totalUncompressedBytes = entries.sumOf { it.uncompressedBytes },
        )
    }

    private suspend fun extractTar(
        archiveFile: File,
        format: ArchiveFormat,
        guard: ExtractionGuard,
        onProgress: (ArchiveProgress) -> Unit,
    ): Int {
        var processed = 0
        var fileCount = 0
        openTarStream(archiveFile, format).use { tar ->
            while (true) {
                val entry = tar.nextEntry ?: break
                currentCoroutineContext().ensureActive()
                // Never create symlinks or device nodes from untrusted archives.
                if (entry.isSymbolicLink || entry.isLink) continue
                val target = guard.resolveEntry(entry.name)
                if (entry.isDirectory) {
                    target.mkdirs()
                } else if (entry.isFile) {
                    target.parentFile?.mkdirs()
                    guard.copyBounded(tar, target)
                    fileCount++
                }
                processed++
                onProgress(
                    ArchiveProgress(
                        currentEntry = target.name,
                        processedEntries = processed,
                        totalEntries = 0,
                        bytesProcessed = guard.totalBytesWritten,
                    ),
                )
            }
        }
        return fileCount
    }

    private suspend fun extractSingleStream(
        archiveFile: File,
        format: ArchiveFormat,
        guard: ExtractionGuard,
        onProgress: (ArchiveProgress) -> Unit,
    ): Int {
        val outputName = defaultExtractFolderName(archiveFile.name)
        val target = guard.resolveEntry(outputName)
        val buffered = BufferedInputStream(archiveFile.inputStream(), STREAM_BUFFER)
        val stream: InputStream = when (format) {
            ArchiveFormat.GZIP -> GzipCompressorInputStream(buffered, true)
            ArchiveFormat.BZIP2 -> BZip2CompressorInputStream(buffered, true)
            ArchiveFormat.XZ -> XZCompressorInputStream(buffered, true)
            ArchiveFormat.ZSTD -> ZstdCompressorInputStream(buffered)
            else -> buffered
        }
        stream.use { input ->
            guard.copyBounded(input, target)
        }
        onProgress(
            ArchiveProgress(
                currentEntry = target.name,
                processedEntries = 1,
                totalEntries = 1,
                bytesProcessed = guard.totalBytesWritten,
            ),
        )
        return 1
    }

    private fun mapZipException(e: ZipException): ArchiveException = when (e.type) {
        ZipException.Type.WRONG_PASSWORD -> ArchiveException.WrongPassword()
        ZipException.Type.UNKNOWN_COMPRESSION_METHOD -> ArchiveException.UnsupportedFormat(e.message ?: "Unsupported ZIP method")
        else -> if (e.message?.contains("password", ignoreCase = true) == true) {
            ArchiveException.WrongPassword()
        } else {
            ArchiveException(e.message ?: "ZIP archive error", e)
        }
    }

    /** Enforces Zip Slip canonical containment, entry count limit, max total bytes, and ratio cap. */
    private class ExtractionGuard(
        private val canonicalDest: File,
        private val archiveSizeBytes: Long,
        private val limits: ArchiveSecurityLimits,
    ) {
        private val destPrefix = canonicalDest.path.trimEnd(File.separatorChar) + File.separator
        private var entriesSeen = 0
        var totalBytesWritten: Long = 0L
            private set

        fun resolveEntry(rawName: String): File {
            entriesSeen++
            if (entriesSeen > limits.maxEntries) {
                throw ArchiveException.SecurityViolation(
                    "Archive contains too many entries (limit ${limits.maxEntries}).",
                )
            }
            val normalized = rawName.replace('\\', '/').trimStart('/')
            if (normalized.isEmpty() || normalized.contains('\u0000')) {
                throw ArchiveException.SecurityViolation("Invalid archive entry path.")
            }
            val candidate = File(canonicalDest, normalized).canonicalFile
            if (candidate != canonicalDest && !candidate.path.startsWith(destPrefix)) {
                throw ArchiveException.SecurityViolation(
                    "Blocked unsafe path outside destination folder: $rawName",
                )
            }
            return candidate
        }

        suspend fun copyBounded(input: InputStream, target: File) {
            val buffer = ByteArray(STREAM_BUFFER)
            try {
                target.outputStream().use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        totalBytesWritten += n
                        if (totalBytesWritten > limits.maxTotalBytes) {
                            throw ArchiveException.SecurityViolation(
                                "Blocked archive bomb: extracted size exceeds safety limit.",
                            )
                        }
                        if (totalBytesWritten >= limits.ratioCheckThresholdBytes) {
                            val ratio = totalBytesWritten.toDouble() / archiveSizeBytes.toDouble()
                            if (ratio > limits.maxCompressionRatio) {
                                throw ArchiveException.SecurityViolation(
                                    "Blocked archive bomb: suspicious compression ratio (${ratio.toInt()}:1).",
                                )
                            }
                        }
                        output.write(buffer, 0, n)
                    }
                }
            } catch (t: Throwable) {
                target.delete()
                throw t
            }
        }
    }

    companion object {
        private const val STREAM_BUFFER = 64 * 1024
    }
}
