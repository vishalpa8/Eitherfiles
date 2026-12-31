package app.aetherfiles.core.operations

import android.content.Context
import android.os.Environment
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.OperationItemFailure
import app.aetherfiles.core.model.OperationResult
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.mediastore.MediaStoreStorageProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

fun interface TrashRootProvider {
    /** Fallback bin for items that don't live on a local volume (SAF / MediaStore). */
    fun trashRootDirectory(): File

    /** Bin on the same volume as [source], so moving in and out is a rename rather than a full copy. */
    fun trashRootFor(source: File): File = trashRootDirectory()

    /** Every bin folder in use, for clearing leftovers. */
    fun allTrashRoots(): List<File> = listOf(trashRootDirectory())
}

@Singleton
class AndroidTrashRootProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rootDiscoverer: LocalRootDiscoverer,
) : TrashRootProvider {
    override fun trashRootDirectory(): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, ".aether_trash").apply { mkdirs() }
    }

    // Android blocks renames from shared storage into Android/data, which turned every delete of a big
    // folder into a byte-by-byte copy. A hidden bin at the volume root keeps moves instant.
    override fun trashRootFor(source: File): File {
        val path = runCatching { source.canonicalPath }.getOrDefault(source.absolutePath)
        val volume = runCatching { rootDiscoverer.discoverRoots() }.getOrDefault(emptyList())
            .map { it.directory }
            .mapNotNull { dir ->
                val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath).trimEnd('/')
                if (path == canon || path.startsWith("$canon/")) dir to canon.length else null
            }
            .maxByOrNull { it.second }
            ?.first
            ?: return trashRootDirectory()
        val bin = File(volume, RECYCLE_BIN_FOLDER_NAME)
        if (!bin.isDirectory && !bin.mkdirs()) return trashRootDirectory()
        if (!bin.canWrite()) return trashRootDirectory()
        val noMedia = File(bin, ".nomedia")
        if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        return bin
    }

    override fun allTrashRoots(): List<File> {
        val volumeBins = runCatching { rootDiscoverer.discoverRoots() }.getOrDefault(emptyList())
            .map { File(it.directory, RECYCLE_BIN_FOLDER_NAME) }
            .filter { it.isDirectory }
        return volumeBins + trashRootDirectory()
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
    private val changeNotifier: FileChangeNotifier = FileChangeNotifier(),
) {
    @Inject
    constructor(
        trashRootProvider: TrashRootProvider,
        trashStore: TrashStore,
        providerLookup: ProviderLookup,
        changeNotifier: FileChangeNotifier,
    ) : this(
        trashRootProvider = trashRootProvider,
        trashStore = trashStore,
        providerLookup = providerLookup,
        retentionDaysProvider = { DEFAULT_RETENTION_DAYS },
        ioDispatcher = Dispatchers.IO,
        changeNotifier = changeNotifier,
    )

    private val copier = BufferedStreamCopier()

    // Unlinking on shared storage goes through FUSE, so several in flight finish far sooner than one at a time.
    private val deleteDispatcher = ioDispatcher.limitedParallelism(DELETE_WORKERS)

    private val stagingIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val restoringIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Held while a bin folder is created/registered/restored, and while emptying/purging picks folders to delete. */
    private val binLayoutMutex = Mutex()
    private val restoreMutex = Mutex()

    /** Sources being binned right now; a second request for one of them (a double tap) is refused. */
    private val sourcesInFlight: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val _progress = MutableStateFlow<Map<String, RecycleProgress>>(emptyMap())

    /** Running Recycle Bin jobs keyed by job id; a job disappears once it finishes or fails. */
    val progress: StateFlow<Map<String, RecycleProgress>> = _progress.asStateFlow()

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
        val retentionDays = runSuspendCatching { retentionDaysProvider() }.getOrDefault(30).coerceIn(1, 90)
        val expiresAt = now + retentionDays * MILLIS_PER_DAY

        val fallbackRoot = trashRootProvider.trashRootDirectory().apply { mkdirs() }
        var succeeded = 0
        val failures = mutableListOf<OperationItemFailure>()
        val title = if (targets.size == 1) {
            "Moving \"${targets.first().name}\" to Recycle Bin"
        } else {
            "Moving ${targets.size} items to Recycle Bin"
        }

        withProgress(operationId, RecycleProgress.Kind.TRASH, title) { tracker ->
            for (listed in targets) {
                val entry = asFileOnDisk(listed)
                currentCoroutineContext().ensureActive()
                val sourceKey = "${entry.reference.providerId}:${entry.reference.id}"
                if (!sourcesInFlight.add(sourceKey)) {
                    failures += OperationItemFailure(entry.reference, entry.name, "'${entry.name}' is already being moved to the Recycle Bin.")
                    continue
                }
                try {
                    if (trashOne(entry, now, expiresAt, fallbackRoot, tracker, failures)) succeeded++
                } finally {
                    sourcesInFlight.remove(sourceKey)
                }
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

    /**
     * A media library entry (Images, Videos, ...) is binned as the file it stands for: its category
     * is not a folder anything can be restored into, and the file's own folder is.
     */
    private suspend fun asFileOnDisk(entry: FileEntry): FileEntry {
        if (entry.reference.providerId != MediaStoreStorageProvider.PROVIDER_ID || entry.isDirectory) return entry
        return runSuspendCatching {
            val media = providerLookup.providerFor(MediaStoreStorageProvider.PROVIDER_ID) as? MediaStoreStorageProvider
            val path = media?.filePath(entry.reference)
            if (path == null) {
                null
            } else {
                providerLookup.providerFor(LocalStorageProvider.PROVIDER_ID)
                    .stat(StorageReference(LocalStorageProvider.PROVIDER_ID, path, path))
                    .getOrNull()?.entry
            }
        }.getOrNull() ?: entry
    }

    /** Bins one item; returns false and records the failure when it stays where it was. */
    private suspend fun trashOne(
        entry: FileEntry,
        now: Long,
        expiresAt: Long,
        fallbackRoot: File,
        tracker: ProgressTracker,
        failures: MutableList<OperationItemFailure>,
    ): Boolean {
        val itemId = UUID.randomUUID().toString()
        val isLocal = entry.reference.providerId == LocalStorageProvider.PROVIDER_ID
        val binRoot = if (isLocal) trashRootProvider.trashRootFor(File(entry.reference.id)) else fallbackRoot
        val stagingContainer = File(binRoot, itemId)
        val payloadTarget = File(stagingContainer, "payload")
        val item = TrashItem(
            id = itemId,
            originalReference = entry.reference,
            originalParentReference = entry.parentReference,
            originalName = entry.name,
            trashedLocalPath = payloadTarget.absolutePath,
            isDirectory = entry.isDirectory,
            sizeBytes = entry.sizeBytes.coerceAtLeast(0L),
            mimeType = entry.mimeType,
            deletedAtEpochMs = now,
            expiresAtEpochMs = expiresAt,
        )
        var registered = false
        var binned = false

        try {
            if (isRecycleBinEntry(entry) || (isLocal && isInsideBin(File(entry.reference.id)))) {
                throw IOException("'${entry.name}' is part of the Recycle Bin.")
            }
            // Recorded before anything moves: a crash mid-move then leaves an entry that owns the
            // payload, never an unclaimed bin folder that emptying the bin would delete.
            binLayoutMutex.withLock {
                if (!stagingContainer.mkdirs()) throw IOException("Unable to prepare the Recycle Bin for '${entry.name}'.")
                stagingIds += itemId
                trashStore.upsert(item)
                registered = true
            }
            val staged = stageIntoTrash(entry, payloadTarget, binRoot, tracker)
            binned = true
            changeNotifier.notifyChanged(listOf(entry.parentReference))
            staged.leftover?.let { reason -> failures += OperationItemFailure(entry.reference, entry.name, reason) }
            // Past this point the item is safely binned (its original may be gone); neither a sizing
            // hiccup nor a cancel may undo that.
            withContext(NonCancellable) {
                runSuspendCatching {
                    val bytes = staged.copiedBytes ?: measureLocal(payloadTarget).also {
                        tracker.addTotals(it, completed = true)
                    }.bytes
                    if (bytes != item.sizeBytes) trashStore.upsert(item.copy(sizeBytes = bytes))
                }
            }
            return true
        } catch (err: Throwable) {
            if (binned) {
                if (err is CancellationException) throw err
                return true
            }
            // Staging only throws while the original is still complete, so the bin copy can go.
            withContext(NonCancellable) {
                runCatching { deleteRecursively(stagingContainer) }
                if (registered) runCatching { trashStore.deleteById(itemId) }
            }
            if (err is CancellationException) throw err
            failures += OperationItemFailure(
                sourceReference = entry.reference,
                itemName = entry.name,
                reason = err.message ?: "Unable to move '${entry.name}' to Recycle Bin.",
            )
            return false
        } finally {
            stagingIds -= itemId
        }
    }

    /**
     * Restores [item] under its original name. Restore never creates a renamed copy: when an item with
     * the same name already exists at the destination it fails with [RestoreConflictException], unless
     * [replaceExisting] is set, in which case the existing item is first moved to the Recycle Bin.
     */
    suspend fun restore(
        item: TrashItem,
        alternativeDestination: StorageReference? = null,
        replaceExisting: Boolean = false,
    ): Result<StorageReference> = withContext(ioDispatcher) {
        runSuspendCatching {
            // One at a time: a double tap, or two binned items with the same name, would otherwise both
            // pass the "name is free" check and the second would replace or delete the first.
            restoreMutex.withLock { restoreLocked(item, alternativeDestination, replaceExisting) }
        }
    }

    private suspend fun restoreLocked(
        item: TrashItem,
        alternativeDestination: StorageReference?,
        replaceExisting: Boolean,
    ): StorageReference {
        val safeName = FileFormatters.checkFileName(item.originalName).getOrElse {
            throw IOException("Cannot restore item with unsafe name: '${item.originalName}'")
        }
        val staged = File(item.trashedLocalPath)
        binLayoutMutex.withLock {
            if (trashStore.getById(item.id) == null) throw IOException("\"${item.originalName}\" was already restored.")
            if (!existsNoFollow(staged)) {
                // An ejected card or drive takes the payload with it; the entry must survive until it is back.
                if (!isContainerMounted(containerOf(item))) {
                    throw IOException("The storage holding '${item.originalName}' isn't connected. Reconnect it and try again.")
                }
                trashStore.deleteById(item.id)
                throw IOException("Trashed payload for '${item.originalName}' is missing.")
            }
            restoringIds += item.id
        }
        try {
            val destParent = alternativeDestination
                ?: item.originalParentReference?.let { parent ->
                    if (parent.providerId == MediaStoreStorageProvider.PROVIDER_ID) mediaRestoreFolder(item) else parent
                }
                ?: throw IOException("The original folder for '${item.originalName}' is unknown.")

            val dstProvider = providerLookup.providerFor(destParent.providerId)

            // Recreate missing original local parent directory automatically when restoring.
            if (destParent.providerId == LocalStorageProvider.PROVIDER_ID) {
                val parentDir = File(destParent.id)
                if (!parentDir.isDirectory) {
                    if (existsNoFollow(parentDir) || !parentDir.mkdirs()) {
                        throw IOException("Cannot recreate destination directory: ${parentDir.path}")
                    }
                }
            }

            findExisting(dstProvider, destParent, safeName)?.let { existing ->
                if (!replaceExisting) {
                    throw RestoreConflictException(existing.name, folderLabel(destParent))
                }
                if (destParent.providerId == LocalStorageProvider.PROVIDER_ID) {
                    val parentDir = File(destParent.id)
                    val stagedMeasure = measureLocal(staged)
                    ensureFreeSpace(parentDir, stagedMeasure.bytes, "restore '$safeName'")
                }
                val moved = moveToTrash(listOf(existing))
                if (moved.status != OperationStatus.COMPLETED) {
                    throw IOException(moved.message ?: "Couldn't move the existing '${existing.name}' to Recycle Bin.")
                }
            }

            return withProgress(UUID.randomUUID().toString(), RecycleProgress.Kind.RESTORE, "Restoring \"$safeName\"") { tracker ->
                val restoredRef = if (destParent.providerId == LocalStorageProvider.PROVIDER_ID) {
                    val destFile = File(File(destParent.id), safeName)
                    if (existsNoFollow(destFile)) throw RestoreConflictException(destFile.name, folderLabel(destParent))
                    if (!tryFastMoveNoOverwrite(staged, destFile)) {
                        val measure = measureLocal(staged)
                        ensureFreeSpace(File(destParent.id), measure.bytes, "restore '$safeName'")
                        tracker.addTotals(measure)
                        // Copied under a name only this restore uses, so a failure never deletes another app's item.
                        val part = File(destFile.parentFile, ".aetherpart-restore-${UUID.randomUUID()}")
                        try {
                            copyLocalRecursive(staged, part, tracker)
                            // No options: refuses to replace an item that took the name during the copy.
                            Files.move(part.toPath(), destFile.toPath())
                        } catch (err: Throwable) {
                            // The bin copy is untouched; don't leave a half-restored item behind.
                            withContext(NonCancellable) { runCatching { deleteRecursively(part) } }
                            if (err is java.nio.file.FileAlreadyExistsException) {
                                throw RestoreConflictException(destFile.name, folderLabel(destParent))
                            }
                            throw err
                        }
                        runCatching { deleteRecursively(staged) }
                    }
                    StorageReference(LocalStorageProvider.PROVIDER_ID, destFile.absolutePath, destFile.absolutePath)
                } else {
                    tracker.addTotals(measureLocal(staged))
                    var createdRoot: StorageReference? = null
                    try {
                        copyLocalTreeToProvider(
                            localSource = staged,
                            dstProvider = dstProvider,
                            dstParent = destParent,
                            targetName = safeName,
                            mimeType = item.mimeType,
                            tracker = tracker,
                            onRootCreated = { createdRoot = it },
                        )
                    } catch (err: Throwable) {
                        withContext(NonCancellable) {
                            createdRoot?.let { runCatching { dstProvider.delete(it) } }
                        }
                        throw err
                    }
                }

                // Cleanup trash container and DB entry only after successful restore.
                withContext(NonCancellable) {
                    runCatching { deleteRecursively(staged.parentFile ?: staged) }
                    trashStore.deleteById(item.id)
                }
                changeNotifier.notifyChanged(listOf(destParent))
                restoredRef
            }
        } finally {
            restoringIds -= item.id
        }
    }

    /** Real, unrecoverable delete: the entry leaves the bin at once and the files are removed in parallel. */
    suspend fun permanentlyDelete(item: TrashItem): Result<Unit> = withContext(ioDispatcher) {
        runSuspendCatching {
            val container = containerOf(item)
            val aside = binLayoutMutex.withLock {
                if (item.id in stagingIds || item.id in restoringIds) {
                    throw IOException("'${item.originalName}' is currently busy.")
                }
                if (!isContainerMounted(container)) {
                    throw IOException("Storage volume for '${item.originalName}' is currently unavailable.")
                }
                trashStore.deleteById(item.id)
                setAside(listOf(container))
            }
            withProgress(UUID.randomUUID().toString(), RecycleProgress.Kind.DELETE, "Deleting \"${item.originalName}\" permanently") { tracker ->
                tracker.addTotals(LocalMeasure(item.sizeBytes.coerceAtLeast(0L), 0))
                val left = deleteAside(aside, tracker)
                if (left > 0) throw IOException("${FileFormatters.count(left, "file")} of '${item.originalName}' couldn't be deleted.")
            }
        }
    }

    suspend fun emptyTrash(): Int = withContext(ioDispatcher) {
        val (removable, aside) = binLayoutMutex.withLock {
            // Items still being moved in or restored, or on an unmounted volume, keep their DB entry & files.
            val busyIds = stagingIds + restoringIds
            val candidates = trashStore.getAll().filter { item ->
                item.id !in busyIds && isContainerMounted(containerOf(item))
            }
            // By id, never "delete all": an item binned after this lock keeps its entry and files.
            trashStore.deleteByIds(candidates.map { it.id })
            candidates to setAside(candidates.map(::containerOf) + leftoverContainers())
        }
        withProgress(UUID.randomUUID().toString(), RecycleProgress.Kind.DELETE, "Emptying Recycle Bin") { tracker ->
            tracker.addTotals(LocalMeasure(removable.sumOf { it.sizeBytes.coerceAtLeast(0L) }, 0))
            deleteAside(aside, tracker)
        }
        removable.size
    }

    private fun isContainerMounted(container: File): Boolean {
        if (existsNoFollow(container)) return true
        val parent = container.parentFile ?: return false
        return parent.isDirectory
    }

    private fun containerOf(item: TrashItem): File = File(item.trashedLocalPath).let { it.parentFile ?: it }

    /**
     * Bin folders no entry points to: interrupted purges, or bins from a previous install. Skipped while
     * anything is moving in or out, since a move in progress owns a folder that has no entry yet.
     */
    private suspend fun leftoverContainers(): List<File> {
        val busy = stagingIds.isNotEmpty() || restoringIds.isNotEmpty() ||
            _progress.value.values.any { it.kind != RecycleProgress.Kind.DELETE }
        val owned = trashStore.getAll().mapTo(HashSet()) { containerOf(it).absolutePath }
        return trashRootProvider.allTrashRoots().flatMap { root ->
            root.listFiles().orEmpty().filter { child ->
                child.name != ".nomedia" && child.absolutePath !in owned &&
                    (!busy || child.name.startsWith(PURGE_PREFIX))
            }
        }
    }

    /**
     * Renames each container aside first (instant, so nothing half-deleted is ever shown) and then
     * deletes the trees with several workers in parallel. Returns how many files were left behind.
     */
    private suspend fun purgeContainers(containers: List<File>, tracker: ProgressTracker?): Int =
        deleteAside(setAside(containers), tracker)

    private fun setAside(containers: List<File>): List<File> =
        containers.distinct().filter { existsNoFollow(it) }.map { container ->
            if (container.name.startsWith(PURGE_PREFIX)) return@map container
            val target = File(container.parentFile, PURGE_PREFIX + container.name)
            if (container.renameTo(target)) target else container
        }

    private suspend fun deleteAside(aside: List<File>, tracker: ProgressTracker?): Int {
        val failed = AtomicInteger(0)
        coroutineScope {
            aside.forEach { launch(deleteDispatcher) { deleteTreeParallel(it, tracker, failed) } }
        }
        return failed.get()
    }

    private suspend fun deleteTreeParallel(target: File, tracker: ProgressTracker?, failed: AtomicInteger) {
        if (target.isDirectory && !isSymlink(target)) {
            val (dirs, files) = target.listFiles().orEmpty().partition { it.isDirectory && !isSymlink(it) }
            coroutineScope {
                files.chunked(DELETE_BATCH).forEach { batch ->
                    launch(deleteDispatcher) { batch.forEach { deleteFile(it, tracker, failed) } }
                }
                dirs.forEach { dir -> launch(deleteDispatcher) { deleteTreeParallel(dir, tracker, failed) } }
            }
            if (!runCatching { Files.deleteIfExists(target.toPath()) }.getOrDefault(false) && existsNoFollow(target)) {
                failed.incrementAndGet()
            }
        } else {
            deleteFile(target, tracker, failed)
        }
    }

    private fun deleteFile(file: File, tracker: ProgressTracker?, failed: AtomicInteger) {
        val length = file.length()
        if (runCatching { Files.deleteIfExists(file.toPath()) }.getOrDefault(false)) {
            tracker?.addBytes(length)
        } else if (existsNoFollow(file)) {
            failed.incrementAndGet()
        }
    }

    private fun isRecycleBinEntry(entry: FileEntry): Boolean {
        if (entry.name == RECYCLE_BIN_FOLDER_NAME) return true
        return entry.reference.displayPath.split('/').any { it == RECYCLE_BIN_FOLDER_NAME }
    }

    private fun isInsideBin(file: File): Boolean {
        val path = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return trashRootProvider.allTrashRoots().any { root ->
            val rootPath = runCatching { root.canonicalPath }.getOrDefault(root.absolutePath).trimEnd('/')
            path == rootPath || path.startsWith("$rootPath/")
        }
    }

    suspend fun purgeExpired(nowEpochMs: Long = System.currentTimeMillis()): Int = withContext(ioDispatcher) {
        val (expired, aside) = binLayoutMutex.withLock {
            val busyIds = stagingIds + restoringIds
            val items = trashStore.getExpired(nowEpochMs).filter { item ->
                item.id !in busyIds && isContainerMounted(containerOf(item))
            }
            trashStore.deleteByIds(items.map { it.id })
            val interrupted = trashRootProvider.allTrashRoots().flatMap { root ->
                root.listFiles().orEmpty().filter { it.name.startsWith(PURGE_PREFIX) }
            }
            items to setAside(items.map(::containerOf) + interrupted)
        }
        deleteAside(aside, tracker = null)
        expired.size
    }

    private suspend fun findExisting(
        provider: app.aetherfiles.core.model.StorageProvider,
        parent: StorageReference,
        name: String,
    ): FileEntry? {
        if (parent.providerId == LocalStorageProvider.PROVIDER_ID) {
            val candidate = File(File(parent.id), name)
            if (!existsNoFollow(candidate)) return null
            val ref = StorageReference(LocalStorageProvider.PROVIDER_ID, candidate.absolutePath, candidate.absolutePath)
            return provider.stat(ref).getOrNull()?.entry
                ?: throw RestoreConflictException(candidate.name, folderLabel(parent))
        }
        return provider.listChildren(parent, showHidden = true)
            .getOrDefault(emptyList())
            .firstOrNull { it.name.equals(name, ignoreCase = true) }
    }

    /**
     * Items binned from a media category by earlier versions only know the category, which nothing
     * can be put back into; they go to the matching public folder instead of staying stuck.
     */
    @Suppress("DEPRECATION")
    private fun mediaRestoreFolder(item: TrashItem): StorageReference {
        val type = when (item.mimeType?.substringBefore('/')) {
            "image" -> Environment.DIRECTORY_PICTURES
            "video" -> Environment.DIRECTORY_MOVIES
            "audio" -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_DOWNLOADS
        }
        val dir = Environment.getExternalStoragePublicDirectory(type)
        return StorageReference(LocalStorageProvider.PROVIDER_ID, dir.absolutePath, dir.absolutePath)
    }

    private fun folderLabel(parent: StorageReference): String =
        parent.displayPath.trimEnd('/').substringAfterLast('/').ifBlank { parent.displayPath }

    /**
     * Hides the item from its folder: a rename into the bin on the same volume, so it is gone at once
     * whatever its size, and null is returned because nothing was measured. Copying is the fallback
     * (other volumes, SAF / MediaStore) and returns the bytes copied.
     */
    private suspend fun stageIntoTrash(
        entry: FileEntry,
        payloadTarget: File,
        binRoot: File,
        tracker: ProgressTracker,
    ): StagingOutcome {
        if (entry.reference.providerId == LocalStorageProvider.PROVIDER_ID) {
            val src = File(entry.reference.id)
            if (!existsNoFollow(src)) throw IOException("Source no longer exists: ${entry.name}")
            if (tryFastMove(src, payloadTarget)) return StagingOutcome(copiedBytes = null, leftover = null)
            val measure = measureLocal(src)
            ensureFreeSpace(binRoot, measure.bytes, "keep '${entry.name}' in the Recycle Bin")
            tracker.addTotals(measure)
            copyLocalRecursive(src, payloadTarget, tracker)
            val removal = withContext(NonCancellable) { Removal().also { removeCopiedLocal(src, payloadTarget, it) } }
            return StagingOutcome(measure.bytes, leftoverReason(entry, removal))
        }

        // Cross-provider (SAF / MediaStore): stream into trash staging first, verify, then delete source.
        val provider = providerLookup.providerFor(entry.reference.providerId)
        ensureFreeSpace(binRoot, entry.sizeBytes, "keep '${entry.name}' in the Recycle Bin")
        tracker.addTotals(LocalMeasure(entry.sizeBytes.coerceAtLeast(0L), 1))
        val stagedBytes = copyProviderTreeToLocal(provider, entry, payloadTarget, tracker)
        val removal = withContext(NonCancellable) { Removal().also { removeCopiedFromProvider(provider, entry, payloadTarget, it) } }
        return StagingOutcome(stagedBytes, leftoverReason(entry, removal))
    }

    /**
     * Nothing removed means the original is whole, so the move simply failed (the bin copy is undone).
     * Once part of it is gone, the bin copy is the only copy of that part and is kept.
     */
    private fun leftoverReason(entry: FileEntry, removal: Removal): String? = when {
        removal.left == 0 -> null
        removal.removed == 0 -> throw IOException("Couldn't remove '${entry.name}' from its folder, so it wasn't moved to the Recycle Bin.")
        else -> "Moved '${entry.name}' to Recycle Bin, but ${FileFormatters.count(removal.left, "item")} stayed in the original folder " +
            "(added or changed during the move, or protected)."
    }

    /**
     * Deletes the originals the bin copy holds, file by file. Files added or changed while copying
     * aren't in the copy (or differ in size) and stay where they are; folders go only once empty.
     */
    private fun removeCopiedLocal(source: File, copy: File, removal: Removal) {
        if (source.isDirectory && !isSymlink(source)) {
            source.listFiles()?.forEach { child -> removeCopiedLocal(child, File(copy, child.name), removal) }
            if (runCatching { Files.delete(source.toPath()) }.isSuccess) removal.removed++ else if (source.exists()) removal.left++
            return
        }
        // Newer than the copy's stamped time means it was written during the copy. (Where the stamp
        // couldn't be set, the copy's own time is later still, so an unchanged file still goes.)
        val changed = copy.isFile && !isSymlink(source) &&
            (copy.length() != source.length() || source.lastModified() > copy.lastModified() + MTIME_TOLERANCE_MS)
        if (!copy.exists() && !isSymlink(copy) || changed) {
            removal.left++
            return
        }
        if (runCatching { Files.deleteIfExists(source.toPath()) }.isSuccess) removal.removed++ else removal.left++
    }

    private suspend fun removeCopiedFromProvider(
        provider: app.aetherfiles.core.model.StorageProvider,
        entry: FileEntry,
        copy: File,
        removal: Removal,
    ) {
        if (entry.isDirectory) {
            val children = provider.listChildren(entry.reference, showHidden = true).getOrElse {
                removal.left++
                return
            }
            val leftBefore = removal.left
            for (child in children) {
                val name = safeChildName(child.name)
                if (name == null) {
                    removal.left++
                    continue
                }
                removeCopiedFromProvider(provider, child, File(copy, name), removal)
            }
            if (removal.left == leftBefore && provider.deleteEmptyDirectory(entry.reference).isSuccess) removal.removed++ else removal.left++
            return
        }
        if (!copy.isFile || (entry.sizeBytes > 0L && copy.length() != entry.sizeBytes)) {
            removal.left++
            return
        }
        if (provider.delete(entry.reference).isSuccess) removal.removed++ else removal.left++
    }

    /**
     * Two items that share a name once case is ignored (the bin's storage ignores case) can't both be
     * kept; staging stops before any original is removed.
     */
    private fun nameClash(name: String) = IOException(
        "\"$name\" is next to another item with the same name apart from letter case, so this folder " +
            "can't be moved to the Recycle Bin. Rename one of them and try again.",
    )

    /** A provider-supplied name used as a local file name; anything that could leave the folder is refused. */
    private fun safeChildName(name: String): String? =
        FileFormatters.checkFileName(name).getOrNull()

    private fun ensureFreeSpace(dir: File, neededBytes: Long, purpose: String) {
        if (neededBytes <= 0L) return
        val usable = runCatching { dir.usableSpace }.getOrDefault(0L)
        if (usable in 1 until neededBytes) {
            throw IOException(
                "Not enough free space to $purpose: needs ${FileFormatters.formatBytes(neededBytes)}, " +
                    "${FileFormatters.formatBytes(usable)} free.",
            )
        }
    }

    // A bare rename only: it fails across volumes instead of silently copying, and the caller then
    // copies with progress. (Files.getFileStore can't be used to check first; it fails on shared storage.)
    private fun tryFastMove(source: File, destination: File): Boolean = try {
        Files.move(source.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
        true
    } catch (_: IOException) {
        source.renameTo(destination)
    }

    /**
     * Same-volume non-overwriting move for restore: never overwrites an existing target created
     * concurrently by another app or process. Throws [RestoreConflictException] on collision; returns
     * false when a cross-volume copy is required.
     */
    private fun tryFastMoveNoOverwrite(source: File, destination: File): Boolean {
        val parent = destination.parentFile ?: return false
        return try {
            val srcParent = source.parentFile?.toPath() ?: source.toPath()
            val sameStore = runCatching {
                Files.getFileStore(srcParent) == Files.getFileStore(parent.toPath())
            }.getOrNull()
            if (sameStore == false) return false
            if (sameStore == null) {
                // On Android shared storage getFileStore may fail; compare st_dev via Os.stat when available.
                val sameDev = runCatching {
                    android.system.Os.stat(srcParent.toString()).st_dev == android.system.Os.stat(parent.path).st_dev
                }.getOrNull()
                if (sameDev == false) return false
            }
            Files.move(source.toPath(), destination.toPath())
            true
        } catch (_: java.nio.file.FileAlreadyExistsException) {
            throw RestoreConflictException(destination.name, parent.name.ifBlank { parent.path })
        } catch (_: IOException) {
            false
        }
    }

    private suspend fun copyLocalRecursive(source: File, destination: File, tracker: ProgressTracker) {
        currentCoroutineContext().ensureActive()
        if (isSymlink(source)) {
            // The link itself, not what it points to: a folder link back up the tree would never end.
            Files.copy(source.toPath(), destination.toPath(), LinkOption.NOFOLLOW_LINKS)
            tracker.addItems(1)
        } else if (source.isDirectory) {
            if (existsNoFollow(destination)) throw nameClash(source.name)
            if (!destination.mkdirs()) {
                throw IOException("Unable to create staging directory: ${destination.path}")
            }
            source.listFiles()?.forEach { child ->
                copyLocalRecursive(child, File(destination, child.name), tracker)
            }
        } else {
            if (existsNoFollow(destination)) throw nameClash(source.name)
            val modifiedBefore = source.lastModified()
            // Synced: the original is deleted as soon as the tree is copied.
            val copied = copier.copyLocalResumable(source, destination, startOffset = 0L, onBytesDelta = tracker::addBytes)
            if (copied != source.length()) {
                throw IOException("Incomplete copy while staging '${source.name}'.")
            }
            // Kept on the copy, so removing the original can tell whether it changed during the copy.
            if (modifiedBefore > 0L) destination.setLastModified(modifiedBefore)
            tracker.addItems(1)
        }
    }

    private suspend fun copyProviderTreeToLocal(
        provider: app.aetherfiles.core.model.StorageProvider,
        entry: FileEntry,
        destination: File,
        tracker: ProgressTracker,
    ): Long {
        currentCoroutineContext().ensureActive()
        if (entry.isDirectory) {
            if (existsNoFollow(destination)) throw nameClash(entry.name)
            if (!destination.mkdirs()) {
                throw IOException("Unable to create staging directory: ${destination.path}")
            }
            var total = 0L
            val children = provider.listChildren(entry.reference, showHidden = true).getOrThrow()
            for (child in children) {
                val name = safeChildName(child.name)
                    ?: throw IOException("'${entry.name}' contains an item with an unsafe name (${child.name}).")
                total += copyProviderTreeToLocal(provider, child, File(destination, name), tracker)
            }
            return total
        }
        val copied = provider.openInputStream(entry.reference).getOrThrow().use { input ->
            val channel = try {
                FileChannel.open(destination.toPath(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            } catch (_: java.nio.file.FileAlreadyExistsException) {
                throw nameClash(entry.name)
            }
            channel.use {
                val bytes = copier.copy(input, Channels.newOutputStream(channel), onBytesDelta = tracker::addBytes)
                // The original is deleted next, so the bin copy must be on disk first.
                channel.force(true)
                bytes
            }
        }
        // Providers that list no size (common for cloud ones) are asked again before the original goes.
        val expected = entry.sizeBytes.takeIf { it > 0L }
            ?: provider.stat(entry.reference).getOrNull()?.entry?.sizeBytes?.takeIf { it > 0L }
        if (expected != null && copied != expected) {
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
        tracker: ProgressTracker,
        onRootCreated: ((StorageReference) -> Unit)? = null,
    ): StorageReference {
        currentCoroutineContext().ensureActive()
        if (isSymlink(localSource) && localSource.isDirectory) {
            throw IOException("'${localSource.name}' is a link to a folder, which can't be restored to this location.")
        }
        if (localSource.isDirectory) {
            val createdDir = dstProvider.createDirectory(dstParent, targetName).getOrThrow()
            onRootCreated?.invoke(createdDir.reference)
            localSource.listFiles()?.forEach { child ->
                copyLocalTreeToProvider(child, dstProvider, createdDir.reference, child.name, null, tracker)
            }
            return createdDir.reference
        }
        val createdFile = dstProvider.createFile(dstParent, targetName, mimeType ?: "application/octet-stream").getOrThrow()
        onRootCreated?.invoke(createdFile.reference)
        val written = Files.newInputStream(localSource.toPath()).use { input ->
            dstProvider.openOutputStream(createdFile.reference, append = false).getOrThrow().use { output ->
                copier.copy(input, output, onBytesDelta = tracker::addBytes).also {
                    // The bin copy is deleted next; pipe-backed providers can't sync, which is harmless.
                    (output as? java.io.FileOutputStream)?.let { runCatching { it.fd.sync() } }
                }
            }
        }
        if (written != localSource.length()) {
            throw IOException("Incomplete restore of '${localSource.name}' ($written of ${localSource.length()} bytes).")
        }
        tracker.addItems(1)
        return createdFile.reference
    }

    private fun measureLocal(file: File): LocalMeasure {
        if (!existsNoFollow(file)) return LocalMeasure(0L, 0)
        if (!file.isDirectory || isSymlink(file)) return LocalMeasure(file.length().coerceAtLeast(0L), 1)
        var bytes = 0L
        var files = 0
        file.listFiles()?.forEach { child ->
            val m = measureLocal(child)
            bytes += m.bytes
            files += m.files
        }
        return LocalMeasure(bytes, files)
    }

    private fun deleteRecursively(file: File, tracker: ProgressTracker? = null) {
        if (!existsNoFollow(file)) return
        val isDir = file.isDirectory && !isSymlink(file)
        if (isDir) {
            file.listFiles()?.forEach { deleteRecursively(it, tracker) }
        }
        Files.deleteIfExists(file.toPath())
        if (!isDir) tracker?.addItems(1)
    }

    private fun existsNoFollow(file: File): Boolean =
        runCatching { Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)

    private fun isSymlink(file: File): Boolean =
        runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)

    private suspend fun <T> withProgress(
        id: String,
        kind: RecycleProgress.Kind,
        title: String,
        block: suspend (ProgressTracker) -> T,
    ): T {
        val tracker = ProgressTracker(RecycleProgress(id = id, kind = kind, title = title))
        tracker.publish(force = true)
        return try {
            block(tracker)
        } finally {
            _progress.update { it - id }
        }
    }

    private data class LocalMeasure(val bytes: Long, val files: Int)

    /** [copiedBytes] is null after a same-volume rename, which measures nothing. */
    private data class StagingOutcome(val copiedBytes: Long?, val leftover: String?)

    private class Removal(var removed: Int = 0, var left: Int = 0)

    private inner class ProgressTracker(@Volatile private var state: RecycleProgress) {
        private var lastPublishMs = 0L

        @Synchronized
        fun set(force: Boolean = false, change: (RecycleProgress) -> RecycleProgress) {
            state = change(state)
            publish(force)
        }

        fun addBytes(delta: Long) = set { it.copy(completedBytes = it.completedBytes + delta) }

        fun addItems(count: Int) = set { it.copy(completedItems = it.completedItems + count) }

        fun addTotals(measure: LocalMeasure, completed: Boolean = false) = set(force = true) {
            it.copy(
                totalBytes = it.totalBytes + measure.bytes,
                totalItems = it.totalItems + measure.files,
                completedBytes = if (completed) it.completedBytes + measure.bytes else it.completedBytes,
                completedItems = if (completed) it.completedItems + measure.files else it.completedItems,
            )
        }

        fun publish(force: Boolean = false) {
            val now = System.currentTimeMillis()
            if (!force && now - lastPublishMs < PUBLISH_INTERVAL_MS) return
            lastPublishMs = now
            val snapshot = state
            _progress.update { it + (snapshot.id to snapshot) }
        }
    }

    private companion object {
        const val MILLIS_PER_DAY = 86_400_000L
        const val DEFAULT_RETENTION_DAYS = 30
        const val PUBLISH_INTERVAL_MS = 120L
        const val PURGE_PREFIX = ".purge-"
        const val DELETE_BATCH = 64
        const val DELETE_WORKERS = 8

        /** FAT-formatted cards store modified times in 2-second steps. */
        const val MTIME_TOLERANCE_MS = 2_000L
    }
}
