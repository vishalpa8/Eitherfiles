package app.aetherfiles.core.indexing

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
import java.nio.file.Files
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
 */
@Singleton
class FileIndexer @Inject constructor(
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
    private val mutex = Mutex()
    private val _state = MutableStateFlow(IndexState())
    val state: StateFlow<IndexState> = _state.asStateFlow()

    private var fullScanJob: Job? = null
    private var restored = false
    private var scannedSinceStart = 0

    init {
        scope.launch {
            changeNotifier.changes.collect { change ->
                change.directories
                    .filter { it.providerId == LocalStorageProvider.PROVIDER_ID }
                    .forEach { refreshDirectory(it.id) }
            }
        }
    }

    /** Starts a background full scan if the index is empty or older than [maxAgeMs]. */
    fun ensureFresh(maxAgeMs: Long = DEFAULT_MAX_AGE_MS) {
        scope.launch {
            restoreState()
            val current = _state.value
            val stale = !current.isReady ||
                System.currentTimeMillis() - current.lastIndexedEpochMs > maxAgeMs
            if (stale) startFullScan()
        }
    }

    fun rebuild() {
        scope.launch {
            restoreState()
            startFullScan()
        }
    }

    /**
     * Re-syncs one folder's direct children; new subfolders are scanned fully. During a full scan the
     * request waits for it to finish rather than being dropped, so a delete made mid-scan still lands.
     */
    fun refreshDirectory(path: String) {
        scope.launch {
            restoreState()
            if (!_state.value.isReady) return@launch
            mutex.withLock {
                runCatching { nearestIndexedFolder(File(path))?.let { syncDirectory(it) } }
            }
        }
    }

    /** A restored item may recreate missing parents; sync from the closest folder the index knows. */
    private suspend fun nearestIndexedFolder(start: File): File? {
        var cursor: File? = start
        while (cursor != null) {
            if (dao.get(cursor.absolutePath)?.isDirectory == true) return cursor
            cursor = cursor.parentFile
        }
        return null
    }

    private suspend fun restoreState() {
        if (restored) return
        restored = true
        val count = runCatching { dao.count() }.getOrDefault(0)
        val last = runCatching { dao.latestGeneration() ?: 0L }.getOrDefault(0L)
        _state.update { it.copy(isReady = count > 0, indexedCount = count, lastIndexedEpochMs = last) }
    }

    private fun startFullScan() {
        if (fullScanJob?.isActive == true) return
        if (!permissionCoordinator.refresh().canBrowseLocalDirectly) return
        fullScanJob = scope.launch {
            mutex.withLock {
                scannedSinceStart = 0
                _state.update { it.copy(isIndexing = true, scannedCount = 0) }
                try {
                    val generation = System.currentTimeMillis()
                    val roots = rootDiscoverer.discoverRoots().map { it.directory }.filter { it.canRead() }
                    roots.forEach { root -> scanRoot(root, generation) }
                    if (roots.isNotEmpty()) dao.deleteRootsNotIn(roots.map { it.absolutePath })
                    val count = dao.count()
                    _state.update {
                        it.copy(isReady = count > 0, indexedCount = count, lastIndexedEpochMs = generation)
                    }
                } finally {
                    _state.update { it.copy(isIndexing = false) }
                }
            }
        }
    }

    private suspend fun scanRoot(root: File, generation: Long) {
        val rootPath = root.absolutePath
        val batch = ArrayList<FileIndexEntity>(BATCH_SIZE)
        val rootTotals = scanTree(root, rootPath, parentHidden = false, generation = generation, batch = batch)
        batch += row(root, rootPath, parentPath = "", hidden = false, size = rootTotals.first, items = rootTotals.second, generation = generation)
        dao.upsertAll(batch)
        batch.clear()
        dao.deleteStaleForRoot(rootPath, generation)
    }

    /**
     * Iterative post-order walk of [dir]'s contents. Rows are flushed in batches; returns the
     * recursive (bytes, items) totals of [dir]. The row for [dir] itself is left to the caller.
     */
    private suspend fun scanTree(
        dir: File,
        rootPath: String,
        parentHidden: Boolean,
        generation: Long,
        batch: ArrayList<FileIndexEntity>,
    ): Pair<Long, Int> {
        class Frame(val dir: File, val hidden: Boolean, val children: Array<File>) {
            var index = 0
            var size = 0L
            var items = 0
        }

        val stack = ArrayDeque<Frame>()
        stack.addLast(Frame(dir, parentHidden, dir.listFiles() ?: emptyArray()))
        var result = 0L to 0

        while (stack.isNotEmpty()) {
            val frame = stack.last()
            if (frame.index < frame.children.size) {
                val child = frame.children[frame.index++]
                val hidden = frame.hidden || child.name.startsWith('.')
                val isLink = runCatching { Files.isSymbolicLink(child.toPath()) }.getOrDefault(false)
                if (child.name == RECYCLE_BIN_FOLDER_NAME) {
                    // Binned items are not part of the user's storage view.
                } else if (child.isDirectory && !isLink) {
                    stack.addLast(Frame(child, hidden, child.listFiles() ?: emptyArray()))
                } else if (!isLink) {
                    val size = child.length().coerceAtLeast(0L)
                    frame.size += size
                    frame.items += 1
                    batch += row(child, rootPath, frame.dir.absolutePath, hidden, size, 0, generation)
                    countScanned()
                }
            } else {
                stack.removeLast()
                val parent = stack.lastOrNull()
                if (parent == null) {
                    result = frame.size to frame.items
                } else {
                    parent.size += frame.size
                    parent.items += frame.items + 1
                    batch += row(frame.dir, rootPath, parent.dir.absolutePath, frame.hidden, frame.size, frame.items, generation)
                    countScanned()
                }
            }
            if (batch.size >= BATCH_SIZE) {
                currentCoroutineContext().ensureActive()
                dao.upsertAll(batch.toList())
                batch.clear()
            }
        }
        return result
    }

    private suspend fun syncDirectory(dir: File) {
        val path = dir.absolutePath
        val existing = dao.get(path)
        if (existing == null || !existing.isDirectory) return
        if (!dir.isDirectory) {
            dao.deleteSubtree(path)
            updateAncestorTotals(existing.parentPath, existing.rootPath)
            _state.update { it.copy(indexedCount = dao.count(), revision = it.revision + 1) }
            return
        }

        val indexed = dao.childrenBySize(path, includeHidden = true).associateBy { it.name }
        val onDisk = (dir.listFiles() ?: emptyArray())
            .filter { it.name != RECYCLE_BIN_FOLDER_NAME }
            .associateBy { it.name }
        var changed = false

        indexed.values.filter { it.name !in onDisk }.forEach {
            dao.deleteSubtree(it.path)
            changed = true
        }

        val batch = ArrayList<FileIndexEntity>()
        for ((name, file) in onDisk) {
            val known = indexed[name]
            val hidden = existing.isHidden || name.startsWith('.')
            val isLink = runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)
            if (isLink) continue
            if (file.isDirectory) {
                if (known == null || !known.isDirectory) {
                    if (known != null) dao.deleteSubtree(known.path)
                    val totals = scanTree(file, existing.rootPath, hidden, existing.generation, batch)
                    batch += row(file, existing.rootPath, path, hidden, totals.first, totals.second, existing.generation)
                    changed = true
                }
            } else {
                val size = file.length().coerceAtLeast(0L)
                val modified = file.lastModified()
                if (known == null || known.isDirectory || known.sizeBytes != size || known.modifiedEpochMs != modified) {
                    if (known?.isDirectory == true) dao.deleteSubtree(known.path)
                    batch += row(file, existing.rootPath, path, hidden, size, 0, existing.generation)
                    changed = true
                }
            }
        }
        if (batch.isNotEmpty()) dao.upsertAll(batch)
        if (changed) {
            updateAncestorTotals(path, existing.rootPath)
            _state.update { it.copy(indexedCount = dao.count(), revision = it.revision + 1) }
        }
    }

    private suspend fun updateAncestorTotals(startPath: String, rootPath: String) {
        var cursor: String? = startPath
        while (cursor != null && cursor.isNotEmpty()) {
            dao.updateTotals(cursor, dao.sumChildrenSize(cursor), dao.sumChildrenItems(cursor))
            if (cursor == rootPath) break
            cursor = File(cursor).parent
        }
    }

    private fun countScanned() {
        scannedSinceStart++
        if (scannedSinceStart % PROGRESS_STEP == 0) {
            _state.update { it.copy(scannedCount = scannedSinceStart) }
        }
    }

    private fun row(
        file: File,
        rootPath: String,
        parentPath: String,
        hidden: Boolean,
        size: Long,
        items: Int,
        generation: Long,
    ): FileIndexEntity {
        val isDir = file.isDirectory
        val name = file.name.ifBlank { file.absolutePath }
        val ext = FileFormatters.extractExtension(name, isDir)
        return FileIndexEntity(
            path = file.absolutePath,
            parentPath = parentPath,
            rootPath = rootPath,
            name = name,
            nameLower = name.lowercase(),
            extension = ext,
            category = FileFormatters.classifyCategory(isDir, ext, null).name,
            isDirectory = isDir,
            isHidden = hidden,
            sizeBytes = size,
            itemCount = items,
            modifiedEpochMs = file.lastModified(),
            generation = generation,
        )
    }

    companion object {
        const val DEFAULT_MAX_AGE_MS = 6L * 60 * 60 * 1000
        private const val TAG = "FileIndexer"
        private const val BATCH_SIZE = 500
        private const val PROGRESS_STEP = 250
    }
}
