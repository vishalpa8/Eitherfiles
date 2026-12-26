package app.aetherfiles.core.indexing

import android.util.Log
import android.webkit.MimeTypeMap
import app.aetherfiles.core.database.AetherDatabase
import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.local.modifiedMs
import app.aetherfiles.core.storage.local.readAttributesOrNull
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

data class IndexState(
    val isReady: Boolean = false,
    val isIndexing: Boolean = false,
    val scannedCount: Int = 0,
    val indexedCount: Int = 0,
    val lastIndexedEpochMs: Long = 0L,
    /** Bumps whenever an incremental sync changes the index, so index-backed views can reload. */
    val revision: Long = 0L,
)

/**
 * Keeps a metadata index of every local file. A full scan runs in the background when the index
 * is missing or stale; folders the user opens are re-synced shallowly so changes show up quickly.
 * Both only write rows that differ from disk.
 */
@Singleton
class FileIndexer @Inject constructor(
    private val database: AetherDatabase,
    private val dao: FileIndexDao,
    private val rootDiscoverer: LocalRootDiscoverer,
    private val permissionCoordinator: PermissionCoordinator,
    changeNotifier: FileChangeNotifier,
) {
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, err ->
            Log.w(TAG, "Indexing failed", err)
            _state.update { it.copy(isIndexing = false) }
        },
    )

    /** Scans and folder syncs both rewrite folder totals, so they never interleave. */
    private val mutex = Mutex()
    private val _state = MutableStateFlow(IndexState())
    val state: StateFlow<IndexState> = _state.asStateFlow()

    private val restored: Deferred<Unit> = scope.async(start = CoroutineStart.LAZY) { restoreState() }
    private val refreshes = RefreshQueue()
    private val pendingRebuild = AtomicBoolean(false)
    private var fullScanJob: Job? = null

    init {
        scope.launch {
            changeNotifier.changes.collect { change ->
                change.directories
                    .filter { it.providerId == LocalStorageProvider.PROVIDER_ID }
                    .forEach { refreshes.offer(it.id, force = true) }
            }
        }
        scope.launch { syncRequestedFolders() }
    }

    /** Starts a background full scan if the index is empty or older than [maxAgeMs]. */
    fun ensureFresh(maxAgeMs: Long = DEFAULT_MAX_AGE_MS) {
        scope.launch {
            restored.await()
            val current = _state.value
            val stale = !current.isReady ||
                System.currentTimeMillis() - current.lastIndexedEpochMs > maxAgeMs
            if (stale) startFullScan()
        }
    }

    fun rebuild() {
        scope.launch {
            restored.await()
            pendingRebuild.set(true)
            startFullScan()
        }
    }

    /**
     * Re-syncs one folder's direct children; new subfolders are scanned fully. Skipped when the
     * folder's mtime shows nothing was added, removed or renamed since the index listed it. Requests
     * are merged per folder, and during a full scan they wait for it rather than being dropped.
     */
    fun refreshDirectory(path: String) {
        refreshes.offer(path, force = false)
    }

    /**
     * Drops rows whose file is gone. A folder whose listing the index still has vouches for all of
     * its rows with one stat; rows in folders that changed are checked one by one, and those folders
     * are queued for a sync.
     */
    internal suspend fun withoutVanished(rows: List<FileIndexEntity>): List<FileIndexEntity> {
        if (rows.isEmpty()) return rows
        val parents = rows.mapTo(HashSet()) { it.parentPath }
        val synced = HashMap<String, Long>(parents.size)
        parents.chunked(SQL_CHUNK).forEach { chunk ->
            dao.folders(chunk).forEach { synced[it.path] = it.syncedMtimeMs }
        }
        val current = parents.filterTo(HashSet()) { parent ->
            val mtime = File(parent).readAttributesOrNull()?.modifiedMs
            mtime != null && FileIndexEntity.isListingCurrent(synced[parent] ?: FileIndexEntity.UNSYNCED, mtime)
        }
        return rows.filter { row ->
            row.parentPath in current ||
                File(row.path).exists().also { exists -> if (!exists) refreshDirectory(row.parentPath) }
        }
    }

    private suspend fun syncRequestedFolders() {
        while (true) {
            val batch = refreshes.awaitBatch(REFRESH_SETTLE_MS)
            restored.await()
            if (batch.isEmpty()) continue
            mutex.withLock {
                // Check isReady inside the mutex so refreshes queued during initial fullScan wait
                // for fullScan to complete instead of being silently discarded.
                if (!_state.value.isReady) return@withLock
                batch.forEach { (path, force) ->
                    runSuspendCatching { refresh(path, force) }
                        .onFailure { Log.w(TAG, "Folder sync failed: $path", it) }
                }
            }
        }
    }

    /** A restored item may recreate missing parents; sync from the closest folder the index knows. */
    private suspend fun refresh(path: String, force: Boolean) {
        val chain = pathAndAncestors(path)
        if (chain.isEmpty()) return
        val folder = deepestFolderAmongChunked(chain) ?: return
        val attrs = File(folder.path).readAttributesOrNull(followLinks = folder.parentPath.isEmpty())
        val unchanged = attrs != null && attrs.isDirectory &&
            FileIndexEntity.isListingCurrent(folder.syncedMtimeMs, attrs.modifiedMs)
        if (!force && unchanged) return
        syncDirectory(folder, attrs)
        // If a directory was replaced by a regular file, also re-sync its parent so the new file is indexed.
        if (attrs != null && !attrs.isDirectory && folder.parentPath.isNotEmpty()) {
            val parent = dao.get(folder.parentPath)
            if (parent != null && parent.isDirectory) {
                val parentAttrs = File(parent.path).readAttributesOrNull(followLinks = parent.parentPath.isEmpty())
                syncDirectory(parent, parentAttrs)
            }
        }
    }

    private suspend fun deepestFolderAmongChunked(paths: List<String>): FileIndexEntity? {
        if (paths.size <= SQL_CHUNK) return dao.deepestFolderAmong(paths)
        return paths.chunked(SQL_CHUNK)
            .mapNotNull { dao.deepestFolderAmong(it) }
            .maxByOrNull { it.path.length }
    }

    private suspend fun restoreState() {
        val count = runSuspendCatching { dao.count() }.getOrDefault(0)
        val last = runSuspendCatching { dao.lastFullScanEpochMs() ?: 0L }.getOrDefault(0L)
        _state.update { it.copy(isReady = count > 0, indexedCount = count, lastIndexedEpochMs = last) }
    }

    @Synchronized
    private fun startFullScan() {
        if (fullScanJob?.isActive == true) return
        if (!permissionCoordinator.refresh().canBrowseLocalDirectly) {
            pendingRebuild.set(false)
            return
        }
        fullScanJob = scope.launch {
            do {
                pendingRebuild.set(false)
                mutex.withLock { fullScan() }
            } while (pendingRebuild.getAndSet(false) && permissionCoordinator.refresh().canBrowseLocalDirectly)
        }
    }

    private suspend fun fullScan() {
        _state.update { it.copy(isIndexing = true, scannedCount = 0) }
        try {
            val generation = System.currentTimeMillis()
            val roots = rootDiscoverer.discoverRoots().map { it.directory }.filter { it.canRead() }
            val walk = IndexWalk(generation, deep = true) { scanned -> _state.update { it.copy(scannedCount = scanned) } }
            roots.forEach { root ->
                val attrs = root.readAttributesOrNull()?.takeIf { it.isDirectory } ?: return@forEach
                val path = root.absolutePath
                walk.run(root, rootPath = path, parentPath = "", hidden = false, known = dao.get(path), attrs = attrs)
            }
            if (roots.isNotEmpty()) dao.deleteRootsNotIn(roots.map { it.absolutePath })
            val count = dao.count()
            _state.update {
                it.copy(
                    isReady = count > 0,
                    indexedCount = count,
                    // Do not stamp a 0-root scan as fresh; otherwise ensureFresh() stays silent for 6 hours.
                    lastIndexedEpochMs = if (roots.isNotEmpty() && count > 0) generation else it.lastIndexedEpochMs,
                )
            }
        } finally {
            _state.update { it.copy(isIndexing = false) }
        }
    }

    private suspend fun syncDirectory(folder: FileIndexEntity, attrs: BasicFileAttributes?) {
        if (attrs == null || !attrs.isDirectory) {
            val removed = database.runInTransaction {
                val count = dao.deleteSubtree(folder.path)
                addToAncestors(folder.parentPath, folder.rootPath, -folder.sizeBytes, -(folder.itemCount + 1))
                count
            }
            publishChange(-removed)
            return
        }
        val walk = IndexWalk(folder.generation, deep = false)
        database.runInTransaction {
            val row = walk.run(File(folder.path), folder.rootPath, folder.parentPath, folder.isHidden, folder, attrs)
            addToAncestors(folder.parentPath, folder.rootPath, row.sizeBytes - folder.sizeBytes, row.itemCount - folder.itemCount)
        }
        if (walk.childrenChanged) publishChange(walk.added - walk.removed)
    }

    private suspend fun addToAncestors(startPath: String, rootPath: String, sizeDelta: Long, itemDelta: Int) {
        if (sizeDelta == 0L && itemDelta == 0) return
        val chain = folderChain(startPath, rootPath)
        chain.chunked(SQL_CHUNK).forEach { chunk ->
            dao.addToTotals(chunk, sizeDelta, itemDelta)
        }
    }

    private fun publishChange(rowDelta: Int) {
        _state.update {
            it.copy(indexedCount = (it.indexedCount + rowDelta).coerceAtLeast(0), revision = it.revision + 1)
        }
    }

    /**
     * Brings one folder's subtree in line with disk in an iterative post-order walk, with one stat
     * per entry and writes only for rows that changed. A [deep] walk re-reads every folder below;
     * a shallow one lists only the top folder and subfolders the index doesn't have yet or whose
     * mtime changed, taking the totals of unchanged subfolders from their rows.
     */
    private inner class IndexWalk(
        private val generation: Long,
        private val deep: Boolean,
        private val onProgress: ((Int) -> Unit)? = null,
    ) {
        private val batch = ArrayList<FileIndexEntity>(BATCH_SIZE)
        private val seenFileKeys = HashSet<Any>()
        private var scanned = 0
        var added = 0
            private set
        var removed = 0
            private set
        var childrenChanged = false
            private set

        private inner class Frame(
            val dir: File,
            val path: String,
            val parentPath: String,
            val hidden: Boolean,
            val known: FileIndexEntity?,
            val mtimeMs: Long,
            val listedAtMs: Long,
            /** Null when the folder couldn't be read; its indexed contents are then left alone. */
            val names: List<String>?,
            val knownChildren: Map<String, FileIndexEntity>,
        ) {
            var index = 0
            var size = 0L
            var items = 0

            fun add(child: FileIndexEntity, countedSizeBytes: Long = child.sizeBytes) {
                size += countedSizeBytes
                items += if (child.isDirectory) child.itemCount + 1 else 1
            }
        }

        /** Syncs [dir]'s subtree and returns [dir]'s up-to-date row, which is always written. */
        suspend fun run(
            dir: File,
            rootPath: String,
            parentPath: String,
            hidden: Boolean,
            known: FileIndexEntity?,
            attrs: BasicFileAttributes,
        ): FileIndexEntity {
            val stack = ArrayDeque<Frame>()
            stack.addLast(open(dir, parentPath, hidden, known, attrs.modifiedMs))
            lateinit var result: FileIndexEntity
            while (stack.isNotEmpty()) {
                currentCoroutineContext().ensureActive()
                val frame = stack.last()
                val names = frame.names.orEmpty()
                if (frame.index < names.size) {
                    visit(frame, names[frame.index++], rootPath)?.let(stack::addLast)
                } else {
                    stack.removeLast()
                    val row = finish(frame, rootPath, isTop = stack.isEmpty())
                    val parent = stack.lastOrNull()
                    if (parent != null) parent.add(row) else result = row
                }
                if (batch.size >= BATCH_SIZE) flush()
            }
            flush()
            return result
        }

        private suspend fun open(
            dir: File,
            parentPath: String,
            hidden: Boolean,
            known: FileIndexEntity?,
            mtimeMs: Long,
        ): Frame {
            val path = dir.absolutePath
            val knownChildren = if (known == null) {
                emptyMap()
            } else {
                dao.childrenBySize(path, includeHidden = true).associateBy { it.name }
            }
            val listedAtMs = System.currentTimeMillis()
            val names = runCatching { dir.list() }.getOrNull()?.filter { it != RECYCLE_BIN_FOLDER_NAME }
            if (names != null) {
                val onDisk = names.toHashSet()
                knownChildren.values.forEach { if (it.name !in onDisk) remove(it) }
            }
            return Frame(dir, path, parentPath, hidden, known, mtimeMs, listedAtMs, names, knownChildren)
        }

        /** Indexes one child of [frame]; returns the frame to descend into when it is a folder to read. */
        private suspend fun visit(frame: Frame, name: String, rootPath: String): Frame? {
            val file = File(frame.dir, name)
            val attrs = file.readAttributesOrNull(followLinks = false)
            var known = frame.knownChildren[name]
            if (attrs == null || attrs.isSymbolicLink) {
                known?.let { remove(it) }
                return null
            }
            if (known != null && known.isDirectory != attrs.isDirectory) {
                remove(known)
                known = null
            }
            val hidden = frame.hidden || name.startsWith('.')
            if (attrs.isDirectory) {
                val needsSync = deep || known == null || !FileIndexEntity.isListingCurrent(known.syncedMtimeMs, attrs.modifiedMs)
                if (needsSync) return open(file, frame.path, hidden, known, attrs.modifiedMs)
                frame.add(known)
                return null
            }
            val fileSize = attrs.size().coerceAtLeast(0L)
            val fileKey = attrs.fileKey()
            // Avoid double-counting hard-linked files in recursive directory size totals.
            val countedSize = if (fileKey != null && !seenFileKeys.add(fileKey)) 0L else fileSize
            val row = indexRow(
                path = file.absolutePath,
                name = name,
                parentPath = frame.path,
                rootPath = rootPath,
                isDirectory = false,
                hidden = hidden,
                sizeBytes = fileSize,
                itemCount = 0,
                modifiedMs = attrs.modifiedMs,
                syncedMtimeMs = FileIndexEntity.UNSYNCED,
            )
            write(row, known, isTop = false)
            frame.add(row, countedSizeBytes = countedSize)
            return null
        }

        private fun finish(frame: Frame, rootPath: String, isTop: Boolean): FileIndexEntity {
            val unreadable = frame.names == null
            if (unreadable && frame.known != null) return frame.known
            val row = indexRow(
                path = frame.path,
                name = frame.dir.name.ifBlank { frame.path },
                parentPath = frame.parentPath,
                rootPath = rootPath,
                isDirectory = true,
                hidden = frame.hidden,
                sizeBytes = frame.size,
                itemCount = frame.items,
                modifiedMs = frame.mtimeMs,
                syncedMtimeMs = if (unreadable) {
                    FileIndexEntity.UNSYNCED
                } else {
                    FileIndexEntity.syncedMtime(frame.mtimeMs, frame.listedAtMs)
                },
            )
            write(row, frame.known, isTop)
            return row
        }

        private fun write(row: FileIndexEntity, known: FileIndexEntity?, isTop: Boolean) {
            if (known == null) added++
            if (isTop || known == null || row != known.copy(generation = row.generation)) {
                batch += row
                if (!isTop) childrenChanged = true
            }
            scanned++
            if (onProgress != null && scanned % PROGRESS_STEP == 0) onProgress(scanned)
        }

        private suspend fun remove(row: FileIndexEntity) {
            removed += dao.deleteSubtree(row.path)
            childrenChanged = true
        }

        private suspend fun flush() {
            if (batch.isEmpty()) return
            dao.upsertAll(batch)
            batch.clear()
        }

        private fun indexRow(
            path: String,
            name: String,
            parentPath: String,
            rootPath: String,
            isDirectory: Boolean,
            hidden: Boolean,
            sizeBytes: Long,
            itemCount: Int,
            modifiedMs: Long,
            syncedMtimeMs: Long,
        ): FileIndexEntity {
            val ext = FileFormatters.extractExtension(name, isDirectory)
            val mime = if (isDirectory || ext.isEmpty()) {
                null
            } else {
                runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }.getOrNull()
            }
            return FileIndexEntity(
                path = path,
                parentPath = parentPath,
                rootPath = rootPath,
                name = name,
                nameLower = name.lowercase(Locale.ROOT),
                extension = ext,
                category = FileFormatters.classifyCategory(isDirectory, ext, mime).name,
                isDirectory = isDirectory,
                isHidden = hidden,
                sizeBytes = sizeBytes,
                itemCount = itemCount,
                modifiedEpochMs = modifiedMs,
                generation = generation,
                syncedMtimeMs = syncedMtimeMs,
            )
        }
    }

    companion object {
        const val DEFAULT_MAX_AGE_MS = 6L * 60 * 60 * 1000
        private const val TAG = "FileIndexer"
        private const val BATCH_SIZE = 2000
        private const val PROGRESS_STEP = 250
        private const val REFRESH_SETTLE_MS = 150L
        private const val SQL_CHUNK = 500
    }
}
