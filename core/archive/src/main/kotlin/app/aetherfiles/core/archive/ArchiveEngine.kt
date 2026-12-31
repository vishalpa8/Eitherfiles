package app.aetherfiles.core.archive

import app.aetherfiles.core.model.AtomicFileWriter
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.ProgressThrottle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.FileHeader
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.PasswordRequiredException
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZMethod
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.zstandard.ZstdCompressorInputStream
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.Deflater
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
            lower.endsWith(".rar") -> ArchiveFormat.RAR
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

    /**
     * Lists [archiveFile]. Stops after [maxEntries] (marking the result truncated). Formats that must be
     * decompressed to enumerate (tar.*) report partial listings through [onListing], throttled.
     */
    suspend fun inspect(
        archiveFile: File,
        password: String? = null,
        maxEntries: Int = Int.MAX_VALUE,
        onListing: (ArchiveListingProgress) -> Unit = {},
    ): ArchiveInspection = withContext(Dispatchers.IO) {
        val format = detectFormat(archiveFile.name)
            ?: throw ArchiveException.UnsupportedFormat("Unsupported archive format: ${archiveFile.name}")
        // Zip4j reads an empty file as a new, empty archive.
        if (archiveFile.isFile && archiveFile.length() == 0L) throw ArchiveException.Damaged()

        try {
            inspectFormat(archiveFile, format, password, maxEntries, onListing)
        } catch (e: Exception) {
            if (e is CancellationException || e is ArchiveException) throw e
            throw ArchiveException.Damaged(e)
        }
    }

    private suspend fun inspectFormat(
        archiveFile: File,
        format: ArchiveFormat,
        password: String?,
        maxEntries: Int,
        onListing: (ArchiveListingProgress) -> Unit,
    ): ArchiveInspection =
        when (format) {
            ArchiveFormat.ZIP -> inspectZip(archiveFile, password, maxEntries)
            ArchiveFormat.SEVEN_Z -> inspectSevenZ(archiveFile, password, maxEntries)
            ArchiveFormat.RAR -> inspectRar(archiveFile, password, maxEntries)
            ArchiveFormat.TAR,
            ArchiveFormat.TAR_GZ,
            ArchiveFormat.TAR_BZ2,
            ArchiveFormat.TAR_XZ,
            ArchiveFormat.TAR_ZST,
            -> inspectTar(archiveFile, format, maxEntries, onListing)
            ArchiveFormat.GZIP,
            ArchiveFormat.BZIP2,
            ArchiveFormat.XZ,
            ArchiveFormat.ZSTD,
            -> {
                // Validate the stream header so corrupt single-stream files fail fast on inspect.
                FileInputStream(archiveFile).use { raw ->
                    decompressor(format, raw).use { /* header validated */ }
                }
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

    /**
     * Extracts into [destinationDir]. Directories merge with existing ones; files never overwrite
     * existing files and get a `name (n).ext` sibling instead.
     */
    suspend fun extract(
        archiveFile: File,
        destinationDir: File,
        password: String? = null,
        limits: ArchiveSecurityLimits = ArchiveSecurityLimits(),
        onProgress: (ArchiveProgress) -> Unit = {},
    ): Int = withContext(Dispatchers.IO) {
        val format = detectFormat(archiveFile.name)
            ?: throw ArchiveException.UnsupportedFormat("Unsupported archive format: ${archiveFile.name}")
        if (archiveFile.isFile && archiveFile.length() == 0L) throw ArchiveException.Damaged()

        val existedBefore = destinationDir.exists()
        val spaceProbeDir = if (existedBefore) destinationDir else destinationDir.parentFile ?: destinationDir
        val initialFree = runCatching { spaceProbeDir.usableSpace }.getOrDefault(0L)
        if (initialFree in 1 until limits.minFreeBytes) {
            throw ArchiveException.OutOfSpace("Not enough free space to extract this archive.")
        }
        if (!existedBefore && !destinationDir.mkdirs() && !destinationDir.isDirectory) {
            throw ArchiveException("Couldn't create destination folder.")
        }
        val guard = ExtractionGuard(
            canonicalDest = destinationDir.canonicalFile,
            archiveSizeBytes = archiveFile.length().coerceAtLeast(1L),
            limits = limits,
            onProgress = onProgress,
        )

        val count = try {
            when (format) {
                ArchiveFormat.ZIP -> extractZip(archiveFile, password, guard)
                ArchiveFormat.SEVEN_Z -> extractSevenZ(archiveFile, password, guard)
                ArchiveFormat.RAR -> extractRar(archiveFile, password, guard)
                ArchiveFormat.TAR,
                ArchiveFormat.TAR_GZ,
                ArchiveFormat.TAR_BZ2,
                ArchiveFormat.TAR_XZ,
                ArchiveFormat.TAR_ZST,
                -> extractTar(archiveFile, format, guard)
                ArchiveFormat.GZIP,
                ArchiveFormat.BZIP2,
                ArchiveFormat.XZ,
                ArchiveFormat.ZSTD,
                -> extractSingleStream(archiveFile, format, guard)
            }
        } catch (e: Exception) {
            if (!existedBefore && destinationDir.list().isNullOrEmpty()) {
                runCatching { destinationDir.delete() }
            }
            throw when {
                e is CancellationException || e is ArchiveException.OutOfSpace -> e
                e.isOutOfSpace() -> ArchiveException.OutOfSpace(cause = e)
                e is ArchiveException -> e
                // Writes are already WriteFailed, so anything left came from reading the archive.
                else -> ArchiveException.Damaged(e)
            }
        }
        guard.reportProgress(force = true)
        count
    }

    /**
     * Streams [sources] into [destinationZip] through a single ZIP writer. Output goes to a
     * `.aetherpart` sibling that is published only after the archive is complete, so failures and
     * cancellation never leave a partial archive behind. Nothing already there is replaced: if the
     * name was taken meanwhile, the archive is saved as `name (n).zip`; returns where it went.
     */
    suspend fun compressToZip(
        sources: List<File>,
        destinationZip: File,
        password: String? = null,
        onProgress: (ArchiveProgress) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        require(sources.isNotEmpty()) { "Nothing selected to compress." }
        if (password != null && password.isEmpty()) {
            throw ArchiveException("Password cannot be empty.")
        }
        val excludedDestination = runCatching { destinationZip.canonicalFile }.getOrDefault(destinationZip.absoluteFile)
        val items = collectForZip(sources, excludedDestination)
        val totalBytes = items.sumOf { it.sizeBytes }
        val passwordChars = password?.toCharArray()
        val encrypt = passwordChars != null
        val buffer = ByteArray(COPY_BUFFER)
        val throttle = ProgressThrottle()
        var bytesDone = 0L

        fun report(item: ZipSource, processed: Int, force: Boolean = false) {
            if (!throttle.shouldEmit(force)) return
            onProgress(
                ArchiveProgress(
                    currentEntry = item.file.name,
                    processedEntries = processed,
                    totalEntries = items.size,
                    bytesProcessed = bytesDone,
                    totalBytes = totalBytes,
                ),
            )
        }

        try {
            AtomicFileWriter.writeNew(destinationZip) { part ->
                val out = BufferedOutputStream(FileOutputStream(part), COPY_BUFFER)
                val sink = if (passwordChars != null) AesZipSink(out, passwordChars) else PlainZipSink(out)
                sink.use { zos ->
                    items.forEachIndexed { idx, item ->
                        currentCoroutineContext().ensureActive()
                        val storeCrc = if (!encrypt && shouldStore(item)) crcOf(item.file, buffer) else null
                        zos.begin(item, isPrecompressed(item), storeCrc)
                        if (!item.isDirectory) {
                            val crc = if (storeCrc != null) CRC32() else null
                            var written = 0L
                            FileInputStream(item.file).use { input ->
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buffer)
                                    if (n < 0) break
                                    zos.write(buffer, 0, n)
                                    crc?.update(buffer, 0, n)
                                    written += n
                                    bytesDone += n
                                    report(item, idx)
                                }
                            }
                            if (crc != null && (crc.value != storeCrc || written != item.sizeBytes)) {
                                throw ArchiveException("${item.file.name} changed while it was being compressed.")
                            }
                        }
                        zos.end()
                        report(item, idx + 1, force = idx == items.lastIndex)
                    }
                }
            }
        } catch (e: Exception) {
            when {
                e is CancellationException || e is ArchiveException -> throw e
                e.isOutOfSpace() -> throw ArchiveException.OutOfSpace(cause = e)
                else -> throw e
            }
        }
    }

    private suspend fun collectForZip(sources: List<File>, excludedDestination: File): List<ZipSource> {
        val out = ArrayList<ZipSource>()
        val pending = ArrayDeque<Pair<File, String>>()
        // Sources can come from different folders (category views), so two may share a name; a ZIP
        // can't hold the same path twice.
        val topNames = HashSet<String>()
        val named = sources.map { src ->
            val name = if (topNames.add(src.name)) {
                src.name
            } else {
                FileFormatters.generateUniqueName(src.name, src.isDirectory) { it in topNames }.also { topNames += it }
            }
            src to name
        }
        named.asReversed().forEach { pending.addLast(it) }
        val topLevel = sources.toHashSet()
        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (file, entryPath) = pending.removeLast()
            if (file.name.endsWith(".aetherpart") || file.name.startsWith(".aether-")) continue
            val canonical = runCatching { file.canonicalFile }.getOrNull()
            if (canonical != null && canonical == excludedDestination) continue
            val path = file.toPath()
            val own = runCatching {
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull() ?: continue
            // Never follow nested symlinks (files or directories) when compressing.
            if (own.isSymbolicLink && file !in topLevel) continue
            val attrs = if (own.isSymbolicLink) {
                runCatching { Files.readAttributes(path, BasicFileAttributes::class.java) }.getOrNull() ?: continue
            } else {
                own
            }
            when {
                attrs.isDirectory -> {
                    val children = file.listFiles()
                    if (children.isNullOrEmpty()) {
                        out += ZipSource(file, entryPath, isDirectory = true, sizeBytes = 0L, attrs.lastModifiedTime().toMillis())
                    } else {
                        for (i in children.indices.reversed()) {
                            val child = children[i]
                            pending.addLast(child to "$entryPath/${child.name}")
                        }
                    }
                }
                attrs.isRegularFile -> out += ZipSource(
                    file = file,
                    entryPath = entryPath,
                    isDirectory = false,
                    sizeBytes = attrs.size(),
                    lastModifiedEpochMs = attrs.lastModifiedTime().toMillis(),
                )
            }
        }
        return out
    }

    private interface ZipSink : Closeable {
        /** [storeCrc] non-null means the entry is written STORED with size and CRC in the local header. */
        fun begin(item: ZipSource, precompressed: Boolean, storeCrc: Long?)
        fun write(buffer: ByteArray, offset: Int, length: Int)
        fun end()
    }

    private class PlainZipSink(out: OutputStream) : ZipSink {
        private val zos = java.util.zip.ZipOutputStream(out)

        override fun begin(item: ZipSource, precompressed: Boolean, storeCrc: Long?) {
            val entry = java.util.zip.ZipEntry(item.zipEntryName)
            entry.time = item.lastModifiedEpochMs
            when {
                item.isDirectory || storeCrc != null -> {
                    entry.method = java.util.zip.ZipEntry.STORED
                    entry.size = if (item.isDirectory) 0L else item.sizeBytes
                    entry.compressedSize = entry.size
                    entry.crc = storeCrc ?: 0L
                }
                else -> {
                    entry.method = java.util.zip.ZipEntry.DEFLATED
                    zos.setLevel(if (precompressed) Deflater.BEST_SPEED else Deflater.DEFAULT_COMPRESSION)
                }
            }
            zos.putNextEntry(entry)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) = zos.write(buffer, offset, length)

        override fun end() = zos.closeEntry()

        override fun close() = zos.close()
    }

    private class AesZipSink(out: OutputStream, password: CharArray) : ZipSink {
        private val zos = ZipOutputStream(out, password)
        private val params = ZipParameters().apply {
            encryptionMethod = EncryptionMethod.AES
            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
            compressionMethod = CompressionMethod.DEFLATE
        }

        override fun begin(item: ZipSource, precompressed: Boolean, storeCrc: Long?) {
            params.fileNameInZip = item.zipEntryName
            params.lastModifiedFileTime = item.lastModifiedEpochMs.coerceAtLeast(DOS_EPOCH_MS)
            params.isEncryptFiles = !item.isDirectory
            params.compressionLevel = if (precompressed) CompressionLevel.FASTEST else CompressionLevel.NORMAL
            zos.putNextEntry(params)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) = zos.write(buffer, offset, length)

        override fun end() {
            zos.closeEntry()
        }

        override fun close() = zos.close()
    }

    private fun shouldStore(item: ZipSource): Boolean =
        !item.isDirectory && item.sizeBytes in 1L until ZIP32_LIMIT && isPrecompressed(item)

    private fun isPrecompressed(item: ZipSource): Boolean =
        FileFormatters.extractExtension(item.file.name, item.isDirectory) in PRECOMPRESSED_EXTENSIONS

    private suspend fun crcOf(file: File, buffer: ByteArray): Long {
        val crc = CRC32()
        FileInputStream(file).use { input ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                crc.update(buffer, 0, n)
            }
        }
        return crc.value
    }

    private fun openZip4j(archiveFile: File, password: String?): ZipFile =
        if (!password.isNullOrEmpty()) ZipFile(archiveFile, password.toCharArray()) else ZipFile(archiveFile)

    private fun readZipHeaders(zip: ZipFile): List<FileHeader> = try {
        zip.fileHeaders
    } catch (e: ZipException) {
        throw mapZipException(e)
    }

    private fun inspectZip(archiveFile: File, password: String?, maxEntries: Int): ArchiveInspection =
        openZip4j(archiveFile, password).use { z ->
            val headers = readZipHeaders(z)
            val entries = headers.asSequence().take(maxEntries).map { h ->
                val cleanPath = h.fileName.replace('\\', '/').trimEnd('/')
                ArchiveEntryInfo(
                    path = cleanPath,
                    name = cleanPath.substringAfterLast('/'),
                    isDirectory = h.isDirectory,
                    uncompressedBytes = h.uncompressedSize.coerceAtLeast(0L),
                    compressedBytes = h.compressedSize.coerceAtLeast(0L),
                    isEncrypted = h.isEncrypted,
                    lastModifiedEpochMs = h.lastModifiedTimeEpoch,
                )
            }.toList()
            ArchiveInspection(
                file = archiveFile,
                format = ArchiveFormat.ZIP,
                entries = entries,
                isEncrypted = headers.any { it.isEncrypted },
                totalUncompressedBytes = headers.sumOf { it.uncompressedSize.coerceAtLeast(0L) },
                isTruncated = headers.size > entries.size,
            )
        }

    private suspend fun extractZip(archiveFile: File, password: String?, guard: ExtractionGuard): Int {
        val anyEncrypted = openZip4j(archiveFile, password).use { z ->
            val headers = readZipHeaders(z)
            val encrypted = headers.any { it.isEncrypted }
            if (encrypted && password.isNullOrEmpty()) throw ArchiveException.PasswordRequired()
            encrypted
        }
        if (!anyEncrypted) {
            openJdkZip(archiveFile)?.let { (zip, entries) ->
                return zip.use { extractJdkZip(it, entries, guard) }
            }
        }
        return openZip4j(archiveFile, password).use { z -> extractZip4j(z, readZipHeaders(z), guard) }
    }

    /** Opens with the platform reader (single descriptor, pooled inflaters), or null if it can't decode the names. */
    private fun openJdkZip(archiveFile: File): Pair<java.util.zip.ZipFile, List<java.util.zip.ZipEntry>>? {
        val zip = runCatching { java.util.zip.ZipFile(archiveFile) }.getOrNull() ?: return null
        return try {
            val entries = zip.entries().toList()
            // The platform reader finds entry data by name, so every copy of a repeated name would
            // get the same bytes. Zip4j reads each entry from its own header instead.
            if (entries.mapTo(HashSet(entries.size * 2)) { it.name }.size != entries.size) {
                zip.close()
                return null
            }
            zip to entries
        } catch (_: Exception) {
            runCatching { zip.close() }
            null
        }
    }

    private suspend fun extractJdkZip(
        zip: java.util.zip.ZipFile,
        entries: List<java.util.zip.ZipEntry>,
        guard: ExtractionGuard,
    ): Int {
        var count = 0
        entries.forEachIndexed { idx, entry ->
            currentCoroutineContext().ensureActive()
            guard.beginEntry(entry.name, idx, entries.size)
            if (entry.isDirectory) {
                guard.resolveDirectory(entry.name)
            } else {
                val target = guard.resolveFile(entry.name)
                // ZipFile, unlike ZipInputStream and zip4j, doesn't check the stored CRC.
                zip.getInputStream(entry).use { input -> guard.copyBounded(input, target, expectedCrc = entry.crc) }
                count++
            }
        }
        return count
    }

    private suspend fun extractZip4j(z: ZipFile, headers: List<FileHeader>, guard: ExtractionGuard): Int {
        var count = 0
        headers.forEachIndexed { idx, header ->
            currentCoroutineContext().ensureActive()
            guard.beginEntry(header.fileName, idx, headers.size)
            if (header.isDirectory) {
                guard.resolveDirectory(header.fileName)
            } else {
                val target = guard.resolveFile(header.fileName)
                try {
                    z.getInputStream(header).use { input -> guard.copyBounded(input, target) }
                } catch (e: ZipException) {
                    throw mapZipException(e)
                }
                count++
            }
        }
        return count
    }

    private fun openSevenZ(archiveFile: File, password: String?): SevenZFile {
        val builder = SevenZFile.builder().setFile(archiveFile)
        if (!password.isNullOrEmpty()) builder.setPassword(password.toCharArray())
        return builder.get()
    }

    private fun SevenZArchiveEntry.isAesEncrypted(): Boolean =
        contentMethods?.any { it.method == SevenZMethod.AES256SHA256 } == true

    private fun inspectSevenZ(archiveFile: File, password: String?, maxEntries: Int): ArchiveInspection {
        return try {
            openSevenZ(archiveFile, password).use { sz ->
                val all = sz.entries.toList().filterNot { it.isAntiItem }
                val entries = all.asSequence().take(maxEntries).map { e ->
                    val clean = e.name.replace('\\', '/').trimEnd('/')
                    ArchiveEntryInfo(
                        path = clean,
                        name = clean.substringAfterLast('/'),
                        isDirectory = e.isDirectory,
                        uncompressedBytes = e.size.coerceAtLeast(0L),
                        compressedBytes = -1L,
                        isEncrypted = e.isAesEncrypted(),
                        lastModifiedEpochMs = if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0L,
                    )
                }.toList()
                ArchiveInspection(
                    file = archiveFile,
                    format = ArchiveFormat.SEVEN_Z,
                    entries = entries,
                    isEncrypted = all.any { it.isAesEncrypted() },
                    totalUncompressedBytes = all.sumOf { it.size.coerceAtLeast(0L) },
                    isTruncated = all.size > entries.size,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw mapSevenZException(archiveFile, e, password, encryptedContent = false, action = "read")
        }
    }

    private suspend fun extractSevenZ(archiveFile: File, password: String?, guard: ExtractionGuard): Int {
        var encryptedContent = false
        return try {
            openSevenZ(archiveFile, password).use { sz ->
                val all = sz.entries.toList()
                encryptedContent = all.any { it.isAesEncrypted() }
                if (encryptedContent && password.isNullOrEmpty()) throw ArchiveException.PasswordRequired()
                val entryStream = SevenZEntryStream(sz)
                var processed = 0
                var fileCount = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = sz.nextEntry ?: break
                    if (entry.isAntiItem) {
                        processed++
                        continue
                    }
                    guard.beginEntry(entry.name, processed, all.size)
                    if (entry.isDirectory) {
                        guard.resolveDirectory(entry.name)
                    } else {
                        val target = guard.resolveFile(entry.name)
                        guard.copyBounded(entryStream, target)
                        fileCount++
                    }
                    processed++
                }
                fileCount
            }
        } catch (e: ArchiveException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw mapSevenZException(archiveFile, e, password, encryptedContent, action = "extract")
        }
    }

    private fun inspectRar(archiveFile: File, password: String?, maxEntries: Int): ArchiveInspection =
        synchronized(RarArchive.lock) {
            RarArchive.open(archiveFile, password, RarNative.MODE_LIST).use { rar ->
                val entries = ArrayList<ArchiveEntryInfo>()
                var total = 0L
                var anyEncrypted = rar.hasEncryptedHeaders
                var truncated = false
                while (true) {
                    val header = rar.next() ?: break
                    rar.skip()
                    anyEncrypted = anyEncrypted || header.isEncrypted
                    total += header.unpackedBytes.coerceAtLeast(0L)
                    if (entries.size >= maxEntries) {
                        truncated = true
                        continue
                    }
                    val clean = header.name.replace('\\', '/').trimEnd('/')
                    entries += ArchiveEntryInfo(
                        path = clean,
                        name = clean.substringAfterLast('/'),
                        isDirectory = header.isDirectory,
                        uncompressedBytes = header.unpackedBytes.coerceAtLeast(0L),
                        compressedBytes = header.packedBytes.coerceAtLeast(0L),
                        isEncrypted = header.isEncrypted,
                        lastModifiedEpochMs = header.lastModifiedEpochMs,
                    )
                }
                ArchiveInspection(
                    file = archiveFile,
                    format = ArchiveFormat.RAR,
                    entries = entries,
                    isEncrypted = anyEncrypted,
                    totalUncompressedBytes = total,
                    isTruncated = truncated,
                )
            }
        }

    private suspend fun extractRar(archiveFile: File, password: String?, guard: ExtractionGuard): Int {
        val job = currentCoroutineContext()[Job]
        return synchronized(RarArchive.lock) {
            // Listed first, so a locked archive asks for its password before anything is written.
            val total = RarArchive.open(archiveFile, password, RarNative.MODE_LIST).use { rar ->
                var count = 0
                while (true) {
                    val header = rar.next() ?: break
                    rar.skip()
                    if (header.isEncrypted && password.isNullOrEmpty()) throw ArchiveException.PasswordRequired()
                    count++
                }
                count
            }
            RarArchive.open(archiveFile, password, RarNative.MODE_EXTRACT).use { rar ->
                var processed = 0
                var fileCount = 0
                while (true) {
                    if (job?.isActive == false) throw CancellationException("Extraction cancelled")
                    val header = rar.next() ?: break
                    guard.beginEntry(header.name, processed, total)
                    when {
                        // Never create symlinks, hardlinks or junctions from untrusted archives.
                        header.isLink -> rar.skip()
                        header.isDirectory -> {
                            guard.resolveDirectory(header.name)
                            rar.skip()
                        }
                        else -> {
                            val target = guard.resolveFile(header.name)
                            guard.writeBounded(target) { write ->
                                rar.read(header) { buffer, length ->
                                    if (job?.isActive == false) throw CancellationException("Extraction cancelled")
                                    write(buffer, length)
                                }
                            }
                            fileCount++
                        }
                    }
                    processed++
                }
                fileCount
            }
        }
    }

    private fun hasEncryptedSevenZHeader(archiveFile: File): Boolean = try {
        SevenZFile.builder().setFile(archiveFile).get().use { false }
    } catch (_: PasswordRequiredException) {
        true
    } catch (e: Exception) {
        e.message?.contains("password", ignoreCase = true) == true
    }

    private fun mapSevenZException(
        archiveFile: File,
        e: Exception,
        password: String?,
        encryptedContent: Boolean,
        action: String,
    ): ArchiveException {
        val mentionsPassword = e is PasswordRequiredException || e.message?.contains("password", ignoreCase = true) == true
        return when {
            e.isOutOfSpace() -> ArchiveException.OutOfSpace(cause = e)
            mentionsPassword && password.isNullOrEmpty() -> ArchiveException.PasswordRequired()
            mentionsPassword -> ArchiveException.WrongPassword()
            !password.isNullOrEmpty() && e is IOException && (encryptedContent || hasEncryptedSevenZHeader(archiveFile)) ->
                ArchiveException.WrongPassword()
            else -> ArchiveException("Couldn't $action 7Z archive: ${e.message ?: "corrupted file"}", e)
        }
    }

    private fun decompressor(format: ArchiveFormat, raw: InputStream): InputStream {
        val buffered = BufferedInputStream(raw, STREAM_BUFFER)
        return when (format) {
            ArchiveFormat.TAR_GZ, ArchiveFormat.GZIP -> GzipCompressorInputStream(buffered, true)
            ArchiveFormat.TAR_BZ2, ArchiveFormat.BZIP2 -> BZip2CompressorInputStream(buffered, true)
            ArchiveFormat.TAR_XZ, ArchiveFormat.XZ -> XZCompressorInputStream(buffered, true)
            ArchiveFormat.TAR_ZST, ArchiveFormat.ZSTD -> ZstdCompressorInputStream(buffered)
            else -> buffered
        }
    }

    private suspend fun inspectTar(
        archiveFile: File,
        format: ArchiveFormat,
        maxEntries: Int,
        onListing: (ArchiveListingProgress) -> Unit,
    ): ArchiveInspection {
        val totalBytes = archiveFile.length()
        val throttle = ProgressThrottle()
        val entries = ArrayList<ArchiveEntryInfo>()
        var uncompressed = 0L
        var truncated = false
        FileInputStream(archiveFile).use { raw ->
            val counting = CountingInputStream(raw)
            TarArchiveInputStream(decompressor(format, counting)).use { tar ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = tar.nextEntry ?: break
                    if (entries.size >= maxEntries) {
                        truncated = true
                        break
                    }
                    val clean = entry.name.replace('\\', '/').trimEnd('/')
                    val size = entry.size.coerceAtLeast(0L)
                    entries += ArchiveEntryInfo(
                        path = clean,
                        name = clean.substringAfterLast('/'),
                        isDirectory = entry.isDirectory,
                        uncompressedBytes = size,
                        compressedBytes = -1L,
                        isEncrypted = false,
                        lastModifiedEpochMs = entry.lastModifiedDate?.time ?: 0L,
                    )
                    uncompressed += size
                    if (throttle.shouldEmit()) {
                        onListing(ArchiveListingProgress(entries.toList(), counting.count, totalBytes))
                    }
                }
            }
        }
        return ArchiveInspection(
            file = archiveFile,
            format = format,
            entries = entries,
            isEncrypted = false,
            totalUncompressedBytes = uncompressed,
            isTruncated = truncated,
        )
    }

    private suspend fun extractTar(archiveFile: File, format: ArchiveFormat, guard: ExtractionGuard): Int {
        var processed = 0
        var fileCount = 0
        FileInputStream(archiveFile).use { raw ->
            TarArchiveInputStream(decompressor(format, raw)).use { tar ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val entry = tar.nextEntry ?: break
                    // Never create symlinks, hardlinks, FIFOs, or device nodes from untrusted archives.
                    if (entry.isSymbolicLink || entry.isLink || (!entry.isDirectory && !entry.isFile)) continue
                    guard.beginEntry(entry.name, processed, 0)
                    if (entry.isDirectory) {
                        guard.resolveDirectory(entry.name)
                    } else {
                        val target = guard.resolveFile(entry.name)
                        guard.copyBounded(tar, target)
                        fileCount++
                    }
                    processed++
                }
            }
        }
        return fileCount
    }

    private suspend fun extractSingleStream(archiveFile: File, format: ArchiveFormat, guard: ExtractionGuard): Int {
        val outputName = defaultExtractFolderName(archiveFile.name)
        guard.beginEntry(outputName, 0, 1)
        val target = guard.resolveFile(outputName)
        FileInputStream(archiveFile).use { raw ->
            decompressor(format, raw).use { input ->
                guard.copyBounded(input, target)
            }
        }
        return 1
    }

    private fun Throwable.isOutOfSpace(): Boolean =
        generateSequence(this) { it.cause }.take(8).any { t ->
            val msg = t.message.orEmpty()
            msg.contains("ENOSPC") || msg.contains("No space left", ignoreCase = true)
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

    private class ZipSource(
        val file: File,
        val entryPath: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val lastModifiedEpochMs: Long,
    ) {
        val zipEntryName: String get() = if (isDirectory) "${entryPath.trimEnd('/')}/" else entryPath
    }

    private class SevenZEntryStream(private val sz: SevenZFile) : InputStream() {
        override fun read(): Int = sz.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = sz.read(b, off, len)
    }

    private class CountingInputStream(input: InputStream) : FilterInputStream(input) {
        var count = 0L
            private set

        override fun read(): Int = super.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }

        override fun skip(n: Long): Long = super.skip(n).also { count += it }
    }

    /**
     * Enforces Zip Slip containment, entry count limit, max total bytes, and ratio cap; owns the
     * shared copy buffer, the verified-directory cache, and throttled progress for one extraction.
     */
    private class ExtractionGuard(
        private val canonicalDest: File,
        private val archiveSizeBytes: Long,
        private val limits: ArchiveSecurityLimits,
        private val onProgress: (ArchiveProgress) -> Unit,
    ) {
        private val destPrefix = canonicalDest.path.trimEnd(File.separatorChar) + File.separator
        private val buffer = ByteArray(COPY_BUFFER)
        private val verifiedDirs = HashMap<String, File>()
        private val throttle = ProgressThrottle()
        private var entriesSeen = 0
        private var currentEntry = ""
        private var processedEntries = 0
        private var totalEntries = 0
        private var totalBytesWritten = 0L
        private var effectiveDiskBytes = 0L
        private var bytesAtSpaceCheck = 0L

        fun beginEntry(rawName: String, processedBefore: Int, total: Int) {
            entriesSeen++
            if (entriesSeen > limits.maxEntries) {
                throw ArchiveException.SecurityViolation(
                    "Archive contains too many entries (limit ${limits.maxEntries}).",
                )
            }
            // Account for minimum 4 KB filesystem block overhead per entry against inode/small-file bombs.
            effectiveDiskBytes += BLOCK_OVERHEAD_BYTES
            if (entriesSeen % SPACE_CHECK_ENTRY_INTERVAL == 0 ||
                effectiveDiskBytes - bytesAtSpaceCheck >= SPACE_CHECK_INTERVAL_BYTES
            ) {
                checkFreeSpace()
            }
            currentEntry = rawName.replace('\\', '/').trimEnd('/').substringAfterLast('/')
            processedEntries = processedBefore + 1
            totalEntries = total
            reportProgress()
        }

        private fun checkFreeSpace() {
            bytesAtSpaceCheck = effectiveDiskBytes
            // 0 means the free space couldn't be read; the write itself then reports a full disk.
            val free = runCatching { canonicalDest.usableSpace }.getOrDefault(0L)
            if (free in 1 until limits.minFreeBytes) {
                throw ArchiveException.OutOfSpace("Stopped extracting: the storage is almost full.")
            }
        }

        fun reportProgress(force: Boolean = false) {
            if (!throttle.shouldEmit(force)) return
            onProgress(
                ArchiveProgress(
                    currentEntry = currentEntry,
                    processedEntries = processedEntries,
                    totalEntries = totalEntries,
                    bytesProcessed = totalBytesWritten,
                ),
            )
        }

        fun resolveDirectory(rawName: String): File {
            val segments = normalize(rawName)
            return directoryFor(segments, segments.size, rawName)
        }

        /** Returns a not-yet-existing file inside the destination; its parent folders already exist. */
        fun resolveFile(rawName: String): File {
            val segments = normalize(rawName)
            if (segments.isEmpty()) throw ArchiveException.SecurityViolation("Invalid archive entry path.")
            val parent = directoryFor(segments, segments.size - 1, rawName)
            return FileFormatters.uniqueSibling(parent, segments.last(), isDirectory = false)
        }

        private fun normalize(rawName: String): List<String> {
            val cleaned = rawName.replace('\\', '/')
            if (cleaned.contains('\u0000')) throw ArchiveException.SecurityViolation("Invalid archive entry path.")
            val segments = ArrayList<String>()
            for (segment in cleaned.split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (segments.isEmpty()) throw unsafePath(rawName) else segments.removeAt(segments.lastIndex)
                    else -> segments += segment
                }
            }
            return segments
        }

        /** Archive folder path (first [depth] segments) to the folder it was given on disk. */
        private fun directoryFor(segments: List<String>, depth: Int, rawName: String): File {
            var dir = canonicalDest
            for (i in 0 until depth) {
                val key = segments.subList(0, i + 1).joinToString("/")
                dir = verifiedDirs[key] ?: childDirectory(dir, segments[i], rawName).also { verifiedDirs[key] = it }
            }
            return dir
        }

        private fun childDirectory(parent: File, name: String, rawName: String): File {
            var dir = File(parent, name)
            // A file or broken symlink already has this name (in the destination, or earlier in this
            // archive): the folder goes beside it, and later entries of the same archive folder follow it there.
            val existsNoFollow = runCatching { Files.exists(dir.toPath(), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
            val isRealDir = dir.isDirectory && !runCatching { Files.isSymbolicLink(dir.toPath()) }.getOrDefault(false)
            if (existsNoFollow && !isRealDir) dir = FileFormatters.uniqueSibling(parent, name, isDirectory = true)
            if (!dir.isDirectory && !dir.mkdir() && !dir.isDirectory) {
                val safe = safeName(name)
                val alt = if (safe != name) FileFormatters.uniqueSibling(parent, safe, isDirectory = true) else null
                if (alt == null || (!alt.mkdir() && !alt.isDirectory)) throw ArchiveException("Couldn't create folder $name.")
                dir = alt
            }
            // Checked after creation: an existing folder link in the destination must not lead outside.
            val canonical = dir.canonicalFile
            if (canonical != canonicalDest && !canonical.path.startsWith(destPrefix)) throw unsafePath(rawName)
            return canonical
        }

        private fun unsafePath(rawName: String) =
            ArchiveException.SecurityViolation("Blocked unsafe path outside destination folder: $rawName")

        /** [expectedCrc], when known (not -1), must match what was read, or the file is removed as damaged. */
        suspend fun copyBounded(input: InputStream, target: File, expectedCrc: Long = -1L) {
            val job = currentCoroutineContext()[Job]
            writeBounded(target, expectedCrc) { write ->
                while (true) {
                    job?.ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    write(buffer, n)
                }
            }
        }

        /**
         * Writes one new file from chunks [produce] hands to its `write`, for readers that push their
         * data (RAR). Every chunk passes the same bomb, space and write checks as [copyBounded].
         */
        fun writeBounded(target: File, expectedCrc: Long = -1L, produce: (write: (ByteArray, Int) -> Unit) -> Unit) {
            val (output, file) = openNew(target)
            val crc = if (expectedCrc != -1L) java.util.zip.CRC32() else null
            var writing = false
            try {
                produce { chunk, n ->
                    crc?.update(chunk, 0, n)
                    totalBytesWritten += n
                    effectiveDiskBytes += n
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
                    if (effectiveDiskBytes - bytesAtSpaceCheck >= SPACE_CHECK_INTERVAL_BYTES) {
                        checkFreeSpace()
                    }
                    writing = true
                    output.write(chunk, 0, n)
                    writing = false
                    reportProgress()
                }
                if (crc != null && crc.value != expectedCrc) {
                    throw ArchiveException.Damaged()
                }
                writing = true
                output.close()
            } catch (t: Throwable) {
                runCatching { output.close() }
                file.delete()
                if (writing && t is IOException) throw ArchiveException.WriteFailed(file.name, t)
                throw t
            }
        }

        /**
         * Creates [target] without overwriting anything. A name the file system refuses (too long, or
         * characters a FAT card can't store) is stored under a cleaned-up name instead of failing the
         * whole extraction.
         */
        private fun openNew(target: File): Pair<OutputStream, File> {
            var file = target
            var renamed = false
            repeat(MAX_OPEN_ATTEMPTS) {
                try {
                    return Files.newOutputStream(file.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE) to file
                } catch (_: FileAlreadyExistsException) {
                    file = FileFormatters.uniqueSibling(file.parentFile ?: canonicalDest, file.name, isDirectory = false)
                } catch (e: IOException) {
                    val safe = safeName(file.name)
                    if (renamed || safe == file.name || file.exists()) throw ArchiveException.WriteFailed(file.name, e)
                    renamed = true
                    file = FileFormatters.uniqueSibling(file.parentFile ?: canonicalDest, safe, isDirectory = false)
                }
            }
            throw ArchiveException.WriteFailed(target.name, IOException("Another file kept taking its name."))
        }
    }

    companion object {
        /**
         * [name] with characters FAT cards refuse replaced, trailing dots and spaces dropped, and cut to
         * fit the 255-byte name limit (keeping a short extension and room for a " (n)" suffix).
         */
        private fun safeName(name: String): String {
            val cleaned = buildString(name.length) {
                name.forEach { c -> append(if (c < ' ' || c in FAT_FORBIDDEN) '_' else c) }
            }.trimEnd('.', ' ').ifEmpty { "_" }
            if (cleaned.utf8Size() <= FileFormatters.MAX_NAME_BYTES) return cleaned
            val dot = cleaned.lastIndexOf('.')
            val ext = if (dot > 0 && cleaned.length - dot <= MAX_KEPT_EXTENSION) cleaned.substring(dot) else ""
            var base = cleaned.dropLast(ext.length)
            val budget = FileFormatters.MAX_NAME_BYTES - SUFFIX_ROOM_BYTES - ext.utf8Size()
            while (base.isNotEmpty() && (base.utf8Size() > budget || base.last().isHighSurrogate())) base = base.dropLast(1)
            return base.ifEmpty { "_" } + ext
        }

        private fun String.utf8Size(): Int = toByteArray(Charsets.UTF_8).size

        private const val STREAM_BUFFER = 64 * 1024
        private const val COPY_BUFFER = 256 * 1024
        private const val ZIP32_LIMIT = 0xFFFFFFFFL
        private const val SPACE_CHECK_INTERVAL_BYTES = 32L * 1024 * 1024
        private const val SPACE_CHECK_ENTRY_INTERVAL = 1_000
        private const val BLOCK_OVERHEAD_BYTES = 4096L
        private const val MAX_OPEN_ATTEMPTS = 4
        private const val MAX_KEPT_EXTENSION = 16
        private const val SUFFIX_ROOM_BYTES = 12
        private const val FAT_FORBIDDEN = "\\:*?\"<>|"
        private const val DOS_EPOCH_MS = 315_532_800_000L

        private val PRECOMPRESSED_EXTENSIONS = setOf(
            "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif",
            "mp4", "m4v", "mkv", "webm", "mov", "3gp", "avi",
            "mp3", "m4a", "aac", "ogg", "opus", "flac",
            "zip", "7z", "rar", "gz", "tgz", "bz2", "xz", "zst", "jar",
            "apk", "apks", "xapk", "aab",
            "docx", "xlsx", "pptx", "odt", "ods", "odp", "epub", "pdf",
        )
    }
}
