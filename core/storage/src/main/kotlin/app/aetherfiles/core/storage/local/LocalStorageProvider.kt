package app.aetherfiles.core.storage.local

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.database.entity.IndexedSubfolder
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.DirectoryNotEmptyException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import javax.inject.Inject
import javax.inject.Singleton

data class LocalRootInfo(
    val id: String,
    val label: String,
    val subtitle: String,
    val directory: File,
    val isPrimary: Boolean,
    val isRemovable: Boolean,
)

fun interface LocalRootDiscoverer {
    fun discoverRoots(): List<LocalRootInfo>
}

@Singleton
class AndroidLocalRootDiscoverer @Inject constructor(
    @ApplicationContext private val context: Context,
) : LocalRootDiscoverer {
    override fun discoverRoots(): List<LocalRootInfo> {
        val roots = mutableListOf<LocalRootInfo>()
        val seenPaths = mutableSetOf<String>()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val storageManager = context.getSystemService(StorageManager::class.java)
            storageManager?.storageVolumes?.forEachIndexed { index, volume ->
                if (volume.state != Environment.MEDIA_MOUNTED && volume.state != Environment.MEDIA_MOUNTED_READ_ONLY) return@forEachIndexed
                val dir = volume.directory ?: return@forEachIndexed
                if (!dir.exists()) return@forEachIndexed
                val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                if (seenPaths.add(canonical)) {
                    val rawDesc = volume.getDescription(context).orEmpty().trim()
                    val label = when {
                        volume.isPrimary -> "Internal Storage"
                        rawDesc.isNotBlank() && !rawDesc.equals("Internal shared storage", ignoreCase = true) -> rawDesc
                        canonical.contains("usb", ignoreCase = true) -> "USB Drive"
                        volume.isRemovable -> "External Drive"
                        else -> "Storage ${index + 1}"
                    }
                    val subtitle = when {
                        volume.isPrimary -> "Device storage"
                        volume.isRemovable -> "External storage · ${dir.name}"
                        else -> dir.absolutePath
                    }
                    roots += LocalRootInfo(
                        id = if (volume.isPrimary) "local_internal" else "local_vol_${volume.uuid ?: index}",
                        label = label,
                        subtitle = subtitle,
                        directory = dir,
                        isPrimary = volume.isPrimary,
                        isRemovable = volume.isRemovable,
                    )
                }
            }
        } else {
            // StorageVolume.getDirectory() is Android 11+. Before that, each volume's app folder
            // (".../Android/data/<package>/files") is the public way to find where the volume is mounted.
            context.getExternalFilesDirs(null).drop(1).forEachIndexed { index, appDir ->
                val state = appDir?.let { Environment.getExternalStorageState(it) }
                if (appDir == null || (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY)) return@forEachIndexed
                val rootPath = appDir.absolutePath.substringBefore("/Android/data/", missingDelimiterValue = "")
                if (rootPath.isEmpty()) return@forEachIndexed
                val dir = File(rootPath)
                val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                if (!dir.isDirectory || !seenPaths.add(canonical)) return@forEachIndexed
                val removable = runCatching { Environment.isExternalStorageRemovable(appDir) }.getOrDefault(true)
                roots += LocalRootInfo(
                    id = "local_vol_${dir.name}",
                    label = if (removable) "External Drive" else "Storage ${index + 2}",
                    subtitle = "External storage · ${dir.name}",
                    directory = dir,
                    isPrimary = false,
                    isRemovable = removable,
                )
            }
        }

        val primary = Environment.getExternalStorageDirectory()
        val primaryState = Environment.getExternalStorageState()
        if (primary != null && primary.exists() &&
            (primaryState == Environment.MEDIA_MOUNTED || primaryState == Environment.MEDIA_MOUNTED_READ_ONLY)
        ) {
            val canonical = runCatching { primary.canonicalPath }.getOrDefault(primary.absolutePath)
            if (seenPaths.add(canonical)) {
                roots.add(
                    0,
                    LocalRootInfo(
                        id = "local_internal",
                        label = "Internal Storage",
                        subtitle = "Device storage",
                        directory = primary,
                        isPrimary = true,
                        isRemovable = false,
                    ),
                )
            }
        }

        return roots.sortedByDescending { it.isPrimary }
    }
}

/**
 * Local POSIX/Java NIO storage provider.
 * Uses NIO streams and capability checks; supports atomic same-FileStore moves and falls back
 * to streaming engine moves across volumes.
 */
@Singleton
class LocalStorageProvider @Inject constructor(
    private val rootDiscoverer: LocalRootDiscoverer,
    private val index: FileIndexDao? = null,
) : StorageProvider {

    override val providerId: String = PROVIDER_ID
    override val providerType: StorageProviderType = StorageProviderType.LOCAL

    override suspend fun listLocations(): List<StorageLocation> = withContext(Dispatchers.IO) {
        rootDiscoverer.discoverRoots().map { root ->
            val (total, available) = readSpaceStats(root.directory)
            val writable = root.directory.canWrite()
            val caps = if (writable) FileCapabilities.FULL_LOCAL else FileCapabilities.READ_ONLY
            StorageLocation(
                id = root.id,
                providerId = providerId,
                providerType = if (root.isRemovable) StorageProviderType.REMOVABLE else StorageProviderType.LOCAL,
                label = root.label,
                subtitle = root.subtitle,
                rootReference = referenceFor(root.directory),
                totalBytes = total,
                availableBytes = available,
                isRemovable = root.isRemovable,
                isPrimary = root.isPrimary,
                capabilities = caps,
            )
        }
    }

    override suspend fun listChildren(
        directory: StorageReference,
        showHidden: Boolean,
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val dir = File(directory.id)
            if (!dir.exists()) throw IOException("Directory does not exist: ${dir.path}")
            if (!dir.isDirectory) throw IOException("Not a directory: ${dir.path}")
            if (!dir.canRead()) throw SecurityException("Permission denied reading ${dir.path}")

            val names = dir.list()
                ?: throw SecurityException("Cannot enumerate directory: ${dir.path}")

            val visible = names.filter { isListable(it, showHidden) }
            val parentWritable = dir.canWrite()
            val parentRef = referenceFor(dir)
            val entries = visible.mapBounded { toFileEntry(File(dir, it), parentWritable, parentRef) }
            withChildCounts(dir, entries, showHidden)
        }
    }

    /**
     * Fills in folder item counts. The index answers for every subfolder whose listing it still has;
     * the rest are read live only when there are few of them, so opening a folder never costs a
     * directory read per subfolder.
     */
    private suspend fun withChildCounts(dir: File, entries: List<FileEntry>, showHidden: Boolean): List<FileEntry> {
        if (entries.none { it.isDirectory }) return entries
        val indexed = indexedSubfolders(dir, showHidden)
        val counts = HashMap<String, Int>()
        val unknown = ArrayList<String>()
        for (entry in entries) {
            if (!entry.isDirectory) continue
            val path = entry.reference.id
            val row = indexed[path]
            if (row != null && FileIndexEntity.isListingCurrent(row.syncedMtimeMs, entry.lastModifiedEpochMs)) {
                counts[path] = row.childCount
            } else {
                unknown += path
            }
        }
        if (unknown.size <= LIVE_COUNT_LIMIT) {
            unknown.mapBounded { it to countChildren(File(it), showHidden) }
                .forEach { (path, count) -> if (count != null) counts[path] = count }
        }
        return entries.map { entry -> counts[entry.reference.id]?.let { entry.copy(childCount = it) } ?: entry }
    }

    private suspend fun indexedSubfolders(dir: File, showHidden: Boolean): Map<String, IndexedSubfolder> {
        val dao = index ?: return emptyMap()
        // Everything below a hidden folder is indexed as hidden, so there the index can't count what a listing shows.
        if (!showHidden && dir.absolutePath.split(File.separatorChar).any { it.startsWith('.') }) return emptyMap()
        return runSuspendCatching { dao.subfolders(dir.absolutePath, showHidden) }
            .getOrDefault(emptyList())
            .associateBy { it.path }
    }

    private fun countChildren(dir: File, showHidden: Boolean): Int? =
        runCatching { dir.list()?.count { isListable(it, showHidden) } }.getOrNull()

    /** The Recycle Bin folder is only ever reached through the Recycle Bin, even with hidden files shown. */
    private fun isListable(name: String, showHidden: Boolean): Boolean =
        name != RECYCLE_BIN_FOLDER_NAME && (showHidden || !name.startsWith('.'))

    /** Maps on a few IO threads when the list is long enough to benefit, stopping promptly on cancellation. */
    private suspend fun <T, R> List<T>.mapBounded(transform: (T) -> R): List<R> {
        if (size < PARALLEL_LISTING_THRESHOLD) return map(transform)
        val chunkSize = (size + LISTING_PARALLELISM - 1) / LISTING_PARALLELISM
        return coroutineScope {
            chunked(chunkSize)
                .map { chunk -> async(listingDispatcher) { chunk.map { ensureActive(); transform(it) } } }
                .awaitAll()
                .flatten()
        }
    }

    override suspend fun stat(reference: StorageReference): Result<FileMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(reference.id)
            val path = file.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) throw IOException("File does not exist: ${file.path}")
            val attrs = runCatching {
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull()
            FileMetadata(
                entry = toFileEntry(file),
                createdEpochMs = attrs?.creationTime()?.toMillis()?.takeIf { it > 0L },
                isReadable = file.canRead(),
                isWritable = file.canWrite(),
                isSymbolicLink = attrs?.isSymbolicLink ?: runCatching { Files.isSymbolicLink(path) }.getOrDefault(false),
                canonicalPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
            )
        }
    }

    override suspend fun exists(reference: StorageReference): Boolean = withContext(Dispatchers.IO) {
        val path = File(reference.id).toPath()
        runCatching { Files.exists(path, LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)
    }

    override suspend fun resolveChild(parent: StorageReference, name: String): StorageReference? =
        withContext(Dispatchers.IO) {
            val validated = FileFormatters.checkFileName(name).getOrNull() ?: return@withContext null
            val child = File(File(parent.id), validated)
            referenceFor(child)
        }

    override suspend fun createDirectory(parent: StorageReference, name: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.checkFileName(name).getOrThrow()
                val parentDir = File(parent.id)
                if (!parentDir.exists() || !parentDir.isDirectory) {
                    throw IOException("Parent directory does not exist: ${parentDir.path}")
                }
                val target = File(parentDir, validated)
                if (target.exists()) throw IOException("A file or folder named '$validated' already exists.")
                Files.createDirectory(target.toPath())
                toFileEntry(target)
            }
        }

    override suspend fun createFile(
        parent: StorageReference,
        name: String,
        mimeType: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val validated = FileFormatters.checkFileName(name).getOrThrow()
            val parentDir = File(parent.id)
            if (!parentDir.exists() || !parentDir.isDirectory) {
                throw IOException("Parent directory does not exist: ${parentDir.path}")
            }
            val target = File(parentDir, validated)
            if (target.exists()) throw IOException("A file named '$validated' already exists.")
            Files.createFile(target.toPath())
            toFileEntry(target)
        }
    }

    override suspend fun rename(reference: StorageReference, newName: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.checkFileName(newName).getOrThrow()
                val source = File(reference.id)
                if (!source.exists()) throw IOException("Source does not exist: ${source.path}")
                val parent = source.parentFile ?: throw IOException("Cannot rename root directory.")
                val target = File(parent, validated)
                if (source.name == validated) return@runCatching toFileEntry(source)
                // Shared storage and SD cards ignore case, so "photo.JPG" and "photo.jpg" are one entry there.
                val sameEntry = target.exists() &&
                    runCatching { Files.isSameFile(source.toPath(), target.toPath()) }.getOrDefault(false)
                if (target.exists() && !sameEntry) {
                    throw IOException("An item named '$validated' already exists.")
                }
                val movedPath = if (sameEntry) {
                    // A case-only change: Files.move treats both names as the same file and does nothing.
                    val step = FileFormatters.uniqueSibling(parent, ".aether-renaming", source.isDirectory)
                    Files.move(source.toPath(), step.toPath())
                    try {
                        Files.move(step.toPath(), target.toPath())
                    } catch (e: Throwable) {
                        runCatching { Files.move(step.toPath(), source.toPath()) }
                        throw e
                    }
                } else {
                    // Without REPLACE_EXISTING this refuses to overwrite an item that appeared meanwhile.
                    Files.move(source.toPath(), target.toPath())
                }
                toFileEntry(movedPath.toFile())
            }
        }

    override suspend fun delete(reference: StorageReference): Result<Unit> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val target = File(reference.id)
            if (!Files.exists(target.toPath(), LinkOption.NOFOLLOW_LINKS)) return@runSuspendCatching
            deleteRecursivelySafe(target)
        }
    }

    override suspend fun deleteEmptyDirectory(reference: StorageReference): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(reference.id)
            val path = dir.toPath()
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return@runCatching
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                throw IOException("Not a directory: ${dir.name}")
            }
            try {
                // rmdir refuses a folder that has anything in it, even an entry created a moment ago.
                Files.deleteIfExists(path)
                Unit
            } catch (_: DirectoryNotEmptyException) {
                throw IOException("The folder isn't empty (${dir.list()?.size ?: 0} items).")
            }
        }
    }

    override suspend fun openInputStream(reference: StorageReference): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(reference.id)
                if (!file.exists() || file.isDirectory) {
                    throw IOException("Cannot open input stream for ${file.path}")
                }
                Files.newInputStream(file.toPath(), StandardOpenOption.READ)
            }
        }

    override suspend fun openOutputStream(
        reference: StorageReference,
        append: Boolean,
    ): Result<OutputStream> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(reference.id)
            val parent = file.parentFile
            if (parent != null && !parent.exists()) {
                throw IOException("Destination parent does not exist: ${parent.path}")
            }
            val options = if (append) {
                arrayOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)
            } else {
                arrayOf(
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                )
            }
            Files.newOutputStream(file.toPath(), *options)
        }
    }

    override suspend fun moveNative(
        source: StorageReference,
        targetParent: StorageReference,
        targetName: String,
        replace: Boolean,
    ): Result<FileEntry>? = withContext(Dispatchers.IO) {
        if (source.providerId != providerId || targetParent.providerId != providerId) return@withContext null
        val validated = FileFormatters.checkFileName(targetName).getOrNull() ?: return@withContext null
        val srcFile = File(source.id)
        val dstParent = File(targetParent.id)
        val dstFile = File(dstParent, validated)

        if (Files.exists(dstFile.toPath(), LinkOption.NOFOLLOW_LINKS) && !replace) {
            return@withContext Result.failure(IOException("Target already exists: ${dstFile.name}"))
        }
        // Only a same-volume rename counts as native. Across volumes return null so the engine uses
        // its verified, resumable copy. When !replace, avoid ATOMIC_MOVE because POSIX rename(2)
        // silently overwrites an existing target file created concurrently.
        try {
            val moved = if (replace) {
                Files.move(
                    srcFile.toPath(),
                    dstFile.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } else {
                val srcParent = srcFile.parentFile?.toPath() ?: srcFile.toPath()
                val sameStore = runCatching {
                    Files.getFileStore(srcParent) == Files.getFileStore(dstParent.toPath())
                }.getOrNull()
                if (sameStore == false) return@withContext null
                if (sameStore == null) {
                    val sameDev = runCatching {
                        android.system.Os.stat(srcParent.toString()).st_dev == android.system.Os.stat(dstParent.path).st_dev
                    }.getOrNull()
                    if (sameDev == false) return@withContext null
                }
                Files.move(srcFile.toPath(), dstFile.toPath())
            }
            Result.success(toFileEntry(moved.toFile()))
        } catch (_: AtomicMoveNotSupportedException) {
            null
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            Result.failure(IOException("Target already exists: ${dstFile.name}"))
        } catch (e: IOException) {
            Result.failure(e)
        }
    }

    override suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities =
        withContext(Dispatchers.IO) {
            val file = File(reference.id)
            val parentWritable = file.parentFile?.canWrite() == true
            val canWriteSelf = file.canWrite()
            FileCapabilities(
                canRead = file.canRead(),
                canWrite = canWriteSelf,
                canCreateChild = file.isDirectory && canWriteSelf,
                canDelete = parentWritable,
                canRename = parentWritable,
                canCopyNative = false,
                canMoveNative = parentWritable,
                supportsAtomicMove = parentWritable,
                supportsByteResume = canWriteSelf || parentWritable,
                supportsTrash = false,
                supportsShare = !file.isDirectory,
            )
        }

    override suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment> =
        withContext(Dispatchers.IO) {
            val target = File(reference.id)
            val targetPath = runCatching { target.canonicalPath }.getOrDefault(target.absolutePath)
            val roots = rootDiscoverer.discoverRoots()
            val matchingRoot = roots.firstOrNull { root ->
                val rootPath = runCatching { root.directory.canonicalPath }.getOrDefault(root.directory.absolutePath)
                targetPath == rootPath || targetPath.startsWith("$rootPath${File.separator}")
            }

            if (matchingRoot == null) {
                return@withContext listOf(
                    BreadcrumbSegment(
                        label = target.name.ifBlank { target.path },
                        reference = reference,
                    ),
                )
            }

            val rootPath = runCatching { matchingRoot.directory.canonicalPath }
                .getOrDefault(matchingRoot.directory.absolutePath)
            val segments = mutableListOf(
                BreadcrumbSegment(
                    label = matchingRoot.label,
                    reference = referenceFor(matchingRoot.directory),
                ),
            )
            if (targetPath != rootPath) {
                val relative = targetPath.removePrefix(rootPath).trimStart(File.separatorChar)
                var cursor = matchingRoot.directory
                relative.split(File.separatorChar).filter { it.isNotBlank() }.forEach { part ->
                    cursor = File(cursor, part)
                    segments += BreadcrumbSegment(label = part, reference = referenceFor(cursor))
                }
            }
            segments
        }

    fun isSameOrDescendant(source: StorageReference, candidateDirectory: StorageReference): Boolean {
        if (source.providerId != providerId || candidateDirectory.providerId != providerId) return false
        val srcPath = runCatching { File(source.id).canonicalFile.toPath() }.getOrElse { File(source.id).toPath() }
        val dstPath = runCatching { File(candidateDirectory.id).canonicalFile.toPath() }
            .getOrElse { File(candidateDirectory.id).toPath() }
        if (dstPath == srcPath || dstPath.startsWith(srcPath)) return true
        // Shared storage and SD cards ignore case, so `/sdcard/a/sub` is inside `/sdcard/A`; the
        // file system's own identity check sees that where comparing path strings can't.
        var ancestor: java.nio.file.Path? = dstPath
        while (ancestor != null) {
            if (runCatching { Files.isSameFile(ancestor, srcPath) }.getOrDefault(false)) return true
            ancestor = ancestor.parent
        }
        return false
    }

    /** Iterative post-order delete checking cancellation per item; safe for arbitrarily deep trees. */
    private suspend fun deleteRecursivelySafe(root: File) {
        val stack = ArrayDeque<Pair<File, Boolean>>()
        stack.addLast(root to false)
        while (stack.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (file, visited) = stack.removeLast()
            val path = file.toPath()
            if (!visited && file.isDirectory && !runCatching { Files.isSymbolicLink(path) }.getOrDefault(false)) {
                stack.addLast(file to true)
                file.listFiles()?.forEach { child -> stack.addLast(child to false) }
            } else {
                Files.deleteIfExists(path)
            }
        }
    }

    /** A single item, with its live child count when it is a folder. */
    private fun toFileEntry(file: File): FileEntry {
        val writable = file.canWrite() || (file.parentFile?.canWrite() == true)
        val entry = toFileEntry(file, writable, file.parentFile?.let(::referenceFor))
        return if (entry.isDirectory) entry.copy(childCount = runCatching { file.list()?.size }.getOrNull()) else entry
    }

    private fun toFileEntry(file: File, writable: Boolean, parentRef: StorageReference?): FileEntry {
        val attrs = file.readAttributesOrNull()
        val isDir = attrs?.isDirectory == true
        val ext = FileFormatters.extractExtension(file.name, isDir)
        val mime = if (isDir) {
            null
        } else {
            runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }.getOrNull()
        }
        return FileEntry(
            reference = referenceFor(file),
            name = file.name.ifBlank { file.path },
            parentReference = parentRef,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else (attrs?.size() ?: 0L).coerceAtLeast(0L),
            lastModifiedEpochMs = attrs?.modifiedMs ?: 0L,
            mimeType = mime,
            extension = ext,
            category = FileFormatters.classifyCategory(isDir, ext, mime),
            isHidden = file.name.startsWith('.'),
            capabilities = if (writable) FileCapabilities.FULL_LOCAL else FileCapabilities.READ_ONLY,
        )
    }

    private fun referenceFor(file: File): StorageReference = StorageReference(
        providerId = providerId,
        id = file.absolutePath,
        displayPath = file.absolutePath,
    )

    private fun readSpaceStats(dir: File): Pair<Long?, Long?> = runCatching {
        val stat = StatFs(dir.absolutePath)
        stat.totalBytes to stat.availableBytes
    }.getOrElse {
        runCatching {
            val total = dir.totalSpace.takeIf { it > 0L }
            val usable = dir.usableSpace.takeIf { it >= 0L }
            total to usable
        }.getOrDefault(null to null)
    }

    companion object {
        const val PROVIDER_ID = "local"
        private const val PARALLEL_LISTING_THRESHOLD = 256
        private const val LISTING_PARALLELISM = 4
        private const val LIVE_COUNT_LIMIT = 128
        private val listingDispatcher = Dispatchers.IO.limitedParallelism(LISTING_PARALLELISM)
    }
}
