package app.aetherfiles.core.operations

import android.content.Context
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.OperationItemFailure
import app.aetherfiles.core.model.OperationResult
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

fun interface TrashRootProvider {
    fun trashRootDirectory(): File
}

@Singleton
class AndroidTrashRootProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : TrashRootProvider {
    override fun trashRootDirectory(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, ".aether_trash").apply { mkdirs() }
    }
}

/**
 * App-managed Recycle Bin subsystem.
 * Safely moves deleted local/SAF/MediaStore items into an isolated trash staging directory
 * with Room-backed metadata, retention expiry, restore to original or alternative location,
 * and explicit permanent deletion.
 */
@Singleton
class RecycleBinManager(
    private val trashRootProvider: TrashRootProvider,
    private val trashStore: TrashStore,
    private val providerLookup: ProviderLookup,
    private val retentionDaysProvider: suspend () -> Int,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    @Inject
    constructor(
        trashRootProvider: TrashRootProvider,
        trashStore: TrashStore,
        providerLookup: ProviderLookup,
        preferencesRepository: AppPreferencesRepository,
    ) : this(
        trashRootProvider = trashRootProvider,
        trashStore = trashStore,
        providerLookup = providerLookup,
        retentionDaysProvider = { preferencesRepository.preferences.first().trashRetentionDays },
        ioDispatcher = Dispatchers.IO,
    )

    private val copier = BufferedStreamCopier()

    fun observeTrashItems(): Flow<List<TrashItem>> = trashStore.observeAll()

    fun observeTrashCount(): Flow<Int> = trashStore.observeCount()

    fun observeTrashPage(limit: Int): Flow<List<TrashItem>> = trashStore.observePage(limit)

    fun observeTrashTotalBytes(): Flow<Long> = trashStore.observeTotalBytes()

    /** Recycle Bin moves never enter the transfer queue or journal; the caller reports the result directly. */
    suspend fun moveToTrash(
        targets: List<FileEntry>,
        operationId: String = UUID.randomUUID().toString(),
    ): OperationResult = withContext(ioDispatcher) {
        val now = System.currentTimeMillis()
        val retentionDays = runCatching { retentionDaysProvider() }.getOrDefault(30).coerceIn(1, 90)
        val expiresAt = now + retentionDays * MILLIS_PER_DAY

        val trashRoot = trashRootProvider.trashRootDirectory().apply { mkdirs() }
        var succeeded = 0
        val failures = mutableListOf<OperationItemFailure>()

        for (entry in targets) {
            val itemId = UUID.randomUUID().toString()
            val stagingContainer = File(trashRoot, itemId).apply { mkdirs() }
            val payloadTarget = File(stagingContainer, "payload")

            try {
                val movedSize = stageIntoTrash(entry, payloadTarget)
                trashStore.upsert(
                    TrashItem(
                        id = itemId,
                        originalReference = entry.reference,
                        originalParentReference = entry.parentReference,
                        originalName = entry.name,
                        trashedLocalPath = payloadTarget.absolutePath,
                        isDirectory = entry.isDirectory,
                        sizeBytes = movedSize,
                        mimeType = entry.mimeType,
                        deletedAtEpochMs = now,
                        expiresAtEpochMs = expiresAt,
                    ),
                )
                succeeded++
            } catch (err: Throwable) {
                runCatching { deleteRecursively(stagingContainer) }
                failures += OperationItemFailure(
                    sourceReference = entry.reference,
                    itemName = entry.name,
                    reason = err.message ?: "Unable to move '${entry.name}' to Recycle Bin.",
                )
            }
        }

        val status = when {
            failures.isEmpty() -> OperationStatus.COMPLETED
            succeeded > 0 -> OperationStatus.PARTIAL_FAILURE
            else -> OperationStatus.FAILED
        }
        val errMsg = failures.firstOrNull()?.reason
        OperationResult(
            operationId = operationId,
            status = status,
            succeededCount = succeeded,
            skippedCount = 0,
            failedItems = failures,
            message = errMsg,
        )
    }

    suspend fun restore(
        item: TrashItem,
        alternativeDestination: StorageReference? = null,
    ): Result<StorageReference> = withContext(ioDispatcher) {
        runCatching {
            val staged = File(item.trashedLocalPath)
            if (!staged.exists()) {
                trashStore.deleteById(item.id)
                throw IOException("Trashed payload for '${item.originalName}' is missing.")
            }

            val destParent = alternativeDestination
                ?: item.originalParentReference
                ?: throw IOException("The original folder for '${item.originalName}' is unknown.")

            val dstProvider = providerLookup.providerFor(destParent.providerId)

            // Recreate missing original local parent directory automatically when restoring.
            if (destParent.providerId == LocalStorageProvider.PROVIDER_ID) {
                val parentDir = File(destParent.id)
                if (!parentDir.exists() && !parentDir.mkdirs()) {
                    throw IOException("Cannot recreate destination directory: ${parentDir.path}")
                }
            }

            val existingNames = dstProvider.listChildren(destParent, showHidden = true)
                .getOrDefault(emptyList())
                .map { it.name }
                .toSet()
            val safeName = FileFormatters.generateUniqueName(item.originalName, item.isDirectory, existingNames)

            val restoredRef = if (destParent.providerId == LocalStorageProvider.PROVIDER_ID) {
                val destFile = File(File(destParent.id), safeName)
                moveOrCopyLocal(staged, destFile)
                StorageReference(LocalStorageProvider.PROVIDER_ID, destFile.absolutePath, destFile.absolutePath)
            } else {
                copyLocalTreeToProvider(staged, dstProvider, destParent, safeName, item.mimeType)
            }

            // Cleanup trash container and DB entry only after successful restore.
            runCatching { deleteRecursively(staged.parentFile ?: staged) }
            trashStore.deleteById(item.id)
            restoredRef
        }
    }

    suspend fun permanentlyDelete(item: TrashItem): Result<Unit> = withContext(ioDispatcher) {
        runCatching {
            val staged = File(item.trashedLocalPath)
            deleteRecursively(staged.parentFile ?: staged)
            trashStore.deleteById(item.id)
        }
    }

    suspend fun emptyTrash(): Int = withContext(ioDispatcher) {
        val all = trashStore.getAll()
        var deleted = 0
        for (item in all) {
            runCatching {
                val staged = File(item.trashedLocalPath)
                deleteRecursively(staged.parentFile ?: staged)
                deleted++
            }
        }
        trashStore.deleteAll()
        deleted
    }

    suspend fun purgeExpired(nowEpochMs: Long = System.currentTimeMillis()): Int = withContext(ioDispatcher) {
        val expired = trashStore.getExpired(nowEpochMs)
        var purged = 0
        for (item in expired) {
            permanentlyDelete(item).onSuccess { purged++ }
        }
        purged
    }

    private suspend fun stageIntoTrash(entry: FileEntry, payloadTarget: File): Long {
        if (entry.reference.providerId == LocalStorageProvider.PROVIDER_ID) {
            val src = File(entry.reference.id)
            if (!src.exists()) throw IOException("Source no longer exists: ${entry.name}")
            val size = computeLocalSize(src)
            moveOrCopyLocal(src, payloadTarget)
            return size
        }

        // Cross-provider (SAF / MediaStore): stream into trash staging first, verify, then delete source.
        val provider = providerLookup.providerFor(entry.reference.providerId)
        val stagedBytes = copyProviderTreeToLocal(provider, entry, payloadTarget)
        provider.delete(entry.reference).getOrThrow()
        return stagedBytes
    }

    private suspend fun moveOrCopyLocal(source: File, destination: File) {
        val sameStore = runCatching {
            Files.getFileStore(source.toPath()) == Files.getFileStore(destination.parentFile!!.toPath())
        }.getOrDefault(false)

        if (sameStore) {
            try {
                Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                return
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(source.toPath(), destination.toPath())
                return
            } catch (_: IOException) {
                // Fall back to verified recursive copy + delete
            }
        }

        copyLocalRecursive(source, destination)
        deleteRecursively(source)
    }

    private suspend fun copyLocalRecursive(source: File, destination: File) {
        if (source.isDirectory) {
            if (!destination.exists() && !destination.mkdirs()) {
                throw IOException("Unable to create staging directory: ${destination.path}")
            }
            source.listFiles()?.forEach { child ->
                copyLocalRecursive(child, File(destination, child.name))
            }
        } else {
            val copied = Files.newInputStream(source.toPath()).use { input ->
                Files.newOutputStream(destination.toPath()).use { output ->
                    copier.copy(input, output)
                }
            }
            if (copied != source.length()) {
                throw IOException("Incomplete copy while staging '${source.name}'.")
            }
        }
    }

    private suspend fun copyProviderTreeToLocal(
        provider: app.aetherfiles.core.model.StorageProvider,
        entry: FileEntry,
        destination: File,
    ): Long {
        if (entry.isDirectory) {
            destination.mkdirs()
            var total = 0L
            val children = provider.listChildren(entry.reference, showHidden = true).getOrThrow()
            for (child in children) {
                total += copyProviderTreeToLocal(provider, child, File(destination, child.name))
            }
            return total
        }
        val copied = provider.openInputStream(entry.reference).getOrThrow().use { input ->
            Files.newOutputStream(destination.toPath()).use { output ->
                copier.copy(input, output)
            }
        }
        if (entry.sizeBytes > 0L && copied != entry.sizeBytes) {
            throw IOException("Incomplete read while moving '${entry.name}' to Recycle Bin.")
        }
        return copied
    }

    private suspend fun copyLocalTreeToProvider(
        localSource: File,
        dstProvider: app.aetherfiles.core.model.StorageProvider,
        dstParent: StorageReference,
        targetName: String,
        mimeType: String?,
    ): StorageReference {
        if (localSource.isDirectory) {
            val createdDir = dstProvider.createDirectory(dstParent, targetName).getOrThrow()
            localSource.listFiles()?.forEach { child ->
                copyLocalTreeToProvider(child, dstProvider, createdDir.reference, child.name, null)
            }
            return createdDir.reference
        }
        val createdFile = dstProvider.createFile(dstParent, targetName, mimeType ?: "application/octet-stream").getOrThrow()
        Files.newInputStream(localSource.toPath()).use { input ->
            dstProvider.openOutputStream(createdFile.reference, append = false).getOrThrow().use { output ->
                copier.copy(input, output)
            }
        }
        return createdFile.reference
    }

    private fun computeLocalSize(file: File): Long {
        if (!file.isDirectory) return file.length().coerceAtLeast(0L)
        return file.listFiles()?.sumOf { computeLocalSize(it) } ?: 0L
    }

    private fun deleteRecursively(file: File) {
        if (!file.exists()) return
        if (file.isDirectory && !runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)) {
            file.listFiles()?.forEach { deleteRecursively(it) }
        }
        Files.deleteIfExists(file.toPath())
    }

    private companion object {
        const val MILLIS_PER_DAY = 86_400_000L
    }
}
