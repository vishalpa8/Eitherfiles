package app.aetherfiles.core.storage.local

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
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
                if (volume.state != Environment.MEDIA_MOUNTED) return@forEachIndexed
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
        }

        val primary = Environment.getExternalStorageDirectory()
        if (primary != null && primary.exists() && Environment.getExternalStorageState() == Environment.MEDIA_MOUNTED) {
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
        runCatching {
            val dir = File(directory.id)
            if (!dir.exists()) throw IOException("Directory does not exist: ${dir.path}")
            if (!dir.isDirectory) throw IOException("Not a directory: ${dir.path}")
            if (!dir.canRead()) throw SecurityException("Permission denied reading ${dir.path}")

            val children = dir.listFiles()
                ?: throw SecurityException("Cannot enumerate directory: ${dir.path}")

            val visible = children.filter { showHidden || !it.name.startsWith('.') }
            val parentWritable = dir.canWrite()
            val parentRef = referenceFor(dir)
            if (visible.size < PARALLEL_LISTING_THRESHOLD) {
                visible.map { toFileEntry(it, parentWritable, parentRef) }
            } else {
                coroutineScope {
                    visible.chunked(LISTING_CHUNK)
                        .map { chunk -> async { chunk.map { toFileEntry(it, parentWritable, parentRef) } } }
                        .awaitAll()
                        .flatten()
                }
            }
        }
    }

    override suspend fun stat(reference: StorageReference): Result<FileMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(reference.id)
            if (!file.exists()) throw IOException("File does not exist: ${file.path}")
            val path = file.toPath()
            val attrs = runCatching {
                Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            }.getOrNull()
            FileMetadata(
                entry = toFileEntry(file),
                createdEpochMs = attrs?.creationTime()?.toMillis()?.takeIf { it > 0L },
                isReadable = file.canRead(),
                isWritable = file.canWrite(),
                isSymbolicLink = runCatching { Files.isSymbolicLink(path) }.getOrDefault(false),
                canonicalPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath),
            )
        }
    }

    override suspend fun exists(reference: StorageReference): Boolean = withContext(Dispatchers.IO) {
        File(reference.id).exists()
    }

    override suspend fun resolveChild(parent: StorageReference, name: String): StorageReference? =
        withContext(Dispatchers.IO) {
            val validated = FileFormatters.validateFileName(name).getOrNull() ?: return@withContext null
            val child = File(File(parent.id), validated)
            referenceFor(child)
        }

    override suspend fun createDirectory(parent: StorageReference, name: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.validateFileName(name).getOrThrow()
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
            val validated = FileFormatters.validateFileName(name).getOrThrow()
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
                val validated = FileFormatters.validateFileName(newName).getOrThrow()
                val source = File(reference.id)
                if (!source.exists()) throw IOException("Source does not exist: ${source.path}")
                val parent = source.parentFile ?: throw IOException("Cannot rename root directory.")
                val target = File(parent, validated)
                if (target.exists() && source.canonicalPath != target.canonicalPath) {
                    throw IOException("An item named '$validated' already exists.")
                }
                val movedPath = try {
                    Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(source.toPath(), target.toPath())
                }
                toFileEntry(movedPath.toFile())
            }
        }

    override suspend fun delete(reference: StorageReference): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val target = File(reference.id)
            if (!target.exists()) return@runCatching
            deleteRecursivelySafe(target)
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
        val validated = FileFormatters.validateFileName(targetName).getOrNull() ?: return@withContext null
        val srcFile = File(source.id)
        val dstParent = File(targetParent.id)
        val dstFile = File(dstParent, validated)

        val sameStore = runCatching {
            Files.getFileStore(srcFile.toPath()) == Files.getFileStore(dstParent.toPath())
        }.getOrDefault(false)
        if (!sameStore) return@withContext null

        runCatching {
            if (dstFile.exists() && !replace) {
                throw IOException("Target already exists: ${dstFile.name}")
            }
            val moved = try {
                if (replace) {
                    Files.move(
                        srcFile.toPath(),
                        dstFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } else {
                    Files.move(srcFile.toPath(), dstFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
                }
            } catch (_: AtomicMoveNotSupportedException) {
                if (replace) {
                    Files.move(srcFile.toPath(), dstFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                } else {
                    Files.move(srcFile.toPath(), dstFile.toPath())
                }
            }
            toFileEntry(moved.toFile())
        }
    }

    override suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities =
        withContext(Dispatchers.IO) {
            val file = File(reference.id)
            val writable = file.canWrite() || (file.parentFile?.canWrite() == true)
            FileCapabilities(
                canRead = file.canRead(),
                canWrite = writable,
                canCreateChild = file.isDirectory && file.canWrite(),
                canDelete = file.parentFile?.canWrite() == true,
                canRename = file.parentFile?.canWrite() == true,
                canCopyNative = false,
                canMoveNative = writable,
                supportsAtomicMove = writable,
                supportsByteResume = writable,
                supportsTrash = false,
                supportsShare = true,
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
        return dstPath == srcPath || dstPath.startsWith(srcPath)
    }

    private fun deleteRecursivelySafe(file: File) {
        val path = file.toPath()
        // Never traverse through symlinks when deleting directories.
        if (file.isDirectory && !runCatching { Files.isSymbolicLink(path) }.getOrDefault(false)) {
            file.listFiles()?.forEach { child ->
                deleteRecursivelySafe(child)
            }
        }
        Files.deleteIfExists(path)
    }

    private fun toFileEntry(
        file: File,
        parentWritable: Boolean? = null,
        parentRef: StorageReference? = null,
    ): FileEntry {
        val attrs = runCatching { Files.readAttributes(file.toPath(), BasicFileAttributes::class.java) }.getOrNull()
        val isDir = attrs?.isDirectory ?: file.isDirectory
        val ext = FileFormatters.extractExtension(file.name, isDir)
        val mime = if (isDir) {
            null
        } else {
            runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }.getOrNull()
        }
        val childCount = if (isDir) runCatching { file.list()?.size }.getOrNull() else null
        val writable = parentWritable ?: (file.canWrite() || (file.parentFile?.canWrite() == true))
        return FileEntry(
            reference = referenceFor(file),
            name = file.name.ifBlank { file.path },
            parentReference = parentRef ?: file.parentFile?.let(::referenceFor),
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else (attrs?.size() ?: file.length()).coerceAtLeast(0L),
            lastModifiedEpochMs = attrs?.lastModifiedTime()?.toMillis() ?: file.lastModified(),
            mimeType = mime,
            extension = ext,
            category = FileFormatters.classifyCategory(isDir, ext, mime),
            isHidden = file.name.startsWith('.'),
            childCount = childCount,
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
        private const val PARALLEL_LISTING_THRESHOLD = 64
        private const val LISTING_CHUNK = 48
    }
}
