package app.aetherfiles.feature.browser

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.archive.ArchiveEngine
import app.aetherfiles.core.archive.ArchiveException
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.pdf.PdfEngine
import app.aetherfiles.core.pdf.PdfException
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.CappedListing
import app.aetherfiles.core.model.ClipboardMode
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileClipboard
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.FilterSpec
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.PermissionState
import app.aetherfiles.core.model.SortSpec
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.ViewMode
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexedSearch
import app.aetherfiles.core.operations.LocalSearchEngine
import app.aetherfiles.core.operations.ToolJobRunner
import kotlinx.coroutines.CancellationException
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.hasFilePath
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

enum class PaneId {
    PRIMARY,
    SECONDARY,
}

/** In-folder name search; always covers nested subfolders. */
data class FolderFilterState(
    val query: String = "",
) {
    val isActive: Boolean
        get() = query.isNotBlank()

    fun toFilterSpec(showHidden: Boolean): FilterSpec = FilterSpec(
        query = query,
        showHidden = showHidden,
    )
}

data class BrowserPaneState(
    val paneId: PaneId = PaneId.PRIMARY,
    val currentDirectory: StorageReference? = null,
    val rawEntries: List<FileEntry> = emptyList(),
    val visibleEntries: List<FileEntry> = emptyList(),
    val breadcrumbs: List<BreadcrumbSegment> = emptyList(),
    val selectedKeys: Set<String> = emptySet(),
    val capabilities: FileCapabilities = FileCapabilities.READ_ONLY,
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val isPermissionError: Boolean = false,
    val folderFilter: FolderFilterState = FolderFilterState(),
    val isNestedSearching: Boolean = false,
    val nestedScannedCount: Int = 0,
    /** The subfolder search hit its result limit, so more matches may exist. */
    val nestedResultsTruncated: Boolean = false,
    /** The listing itself was capped at this many items (very large media categories). */
    val listingCappedAt: Int? = null,
) {
    val hasSelection: Boolean get() = selectedKeys.isNotEmpty()
    val selectedEntries: List<FileEntry>
        get() = if (selectedKeys.isEmpty()) emptyList() else visibleEntries.filter { it.reference.stableKey in selectedKeys }
    val canNavigateUp: Boolean get() = breadcrumbs.size > 1
}

data class BrowserUiState(
    val primaryPane: BrowserPaneState = BrowserPaneState(PaneId.PRIMARY),
    val secondaryPane: BrowserPaneState = BrowserPaneState(PaneId.SECONDARY),
    val activePane: PaneId = PaneId.PRIMARY,
    val storageLocations: List<StorageLocation> = emptyList(),
    val mediaLocations: List<StorageLocation> = emptyList(),
    val viewMode: ViewMode = ViewMode.LIST,
    val sortSpec: SortSpec = SortSpec(),
    val showHiddenFiles: Boolean = false,
    val recentSearches: List<String> = emptyList(),
    val clipboard: FileClipboard? = null,
    val activeOperations: List<OperationProgress> = emptyList(),
    val pendingConflict: ConflictPrompt? = null,
    val permissionState: PermissionState? = null,
    val inspectedMetadata: FileMetadata? = null,
    val favoriteKeys: Set<String> = emptySet(),
    val snackbarMessage: String? = null,
    val toolBusyMessage: String? = null,
    val pendingPdfLock: PdfLockPrompt? = null,
    val pendingExtractPassword: ExtractPasswordPrompt? = null,
) {
    fun pane(id: PaneId): BrowserPaneState = when (id) {
        PaneId.PRIMARY -> primaryPane
        PaneId.SECONDARY -> secondaryPane
    }
}

data class PdfLockPrompt(
    val paneId: PaneId,
    val entry: FileEntry,
    val isLocked: Boolean,
)

data class ExtractPasswordPrompt(
    val paneId: PaneId,
    val entry: FileEntry,
    val toSubfolder: Boolean,
    val error: String? = null,
    /** Archives picked together with this one, extracted after it. */
    val remaining: List<FileEntry> = emptyList(),
)

@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val storageRegistry: StorageRegistry,
    private val operationEngine: FileOperationEngine,
    private val localSearchEngine: LocalSearchEngine,
    private val permissionCoordinator: PermissionCoordinator,
    private val preferencesRepository: AppPreferencesRepository,
    private val fileIndexer: FileIndexer,
    private val indexedSearch: IndexedSearch,
    private val archiveEngine: ArchiveEngine,
    private val pdfEngine: PdfEngine,
    private val fileChangeNotifier: FileChangeNotifier,
    private val toolJobs: ToolJobRunner,
) : ViewModel() {

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    private var initialized = false
    private val nestedSearchJobs = mutableMapOf<PaneId, Job>()
    private val openJobs = mutableMapOf<PaneId, Job>()
    private val sortJobs = mutableMapOf<PaneId, Job>()

    /** Recently opened folder listings, so revisiting a folder never waits on storage. */
    private val listingCache = object : LinkedHashMap<String, List<FileEntry>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<FileEntry>>?): Boolean =
            size > LISTING_CACHE_SIZE
    }

    private fun listingKey(directory: StorageReference, showHidden: Boolean) =
        "${directory.stableKey}|$showHidden"

    /** Caches [entries], evicting the least recently used listings so the cache stays under an item budget. */
    private fun cacheListing(key: String, entries: List<FileEntry>) {
        if (entries.size > LISTING_CACHE_MAX_ITEMS) {
            listingCache.remove(key)
            return
        }
        listingCache[key] = entries
        var total = listingCache.values.sumOf { it.size }
        val eldest = listingCache.entries.iterator()
        while (total > LISTING_CACHE_MAX_ITEMS && eldest.hasNext()) {
            val next = eldest.next()
            if (next.key == key) continue
            total -= next.value.size
            eldest.remove()
        }
    }

    init {
        viewModelScope.launch {
            val prefs = preferencesRepository.preferences.first()
            _uiState.update {
                it.copy(
                    viewMode = prefs.defaultViewMode,
                    sortSpec = SortSpec(
                        field = prefs.defaultSortField,
                        direction = prefs.defaultSortDirection,
                        foldersFirst = prefs.foldersFirst,
                    ),
                    showHiddenFiles = prefs.showHiddenFiles,
                )
            }
            loadLocationsAndInitialDirectory(initialTarget = null)
        }

        // Continuously observe global preferences (especially global showHiddenFiles).
        viewModelScope.launch {
            preferencesRepository.preferences.collect { prefs ->
                val prevShowHidden = _uiState.value.showHiddenFiles
                _uiState.update { it.copy(showHiddenFiles = prefs.showHiddenFiles) }
                if (initialized && prevShowHidden != prefs.showHiddenFiles) {
                    reloadCurrentDirectories()
                }
            }
        }

        viewModelScope.launch {
            preferencesRepository.recentSearches.collect { recent ->
                _uiState.update { it.copy(recentSearches = recent) }
            }
        }

        // Changes made anywhere (analyzer, duplicates, Recycle Bin restore, the other pane) refresh
        // every cached listing of the affected folders and any pane showing one of them.
        viewModelScope.launch {
            fileChangeNotifier.changes.collect { change ->
                val keys = change.directories.map { it.stableKey }.toSet()
                listingCache.keys.removeAll { it.substringBeforeLast('|') in keys }
                PaneId.entries.forEach { paneId ->
                    val dir = _uiState.value.pane(paneId).currentDirectory ?: return@forEach
                    if (dir.stableKey in keys) openDirectory(paneId, dir, preserveFilter = true)
                }
            }
        }

        viewModelScope.launch {
            operationEngine.clipboard.collect { clip ->
                _uiState.update { it.copy(clipboard = clip) }
            }
        }
        viewModelScope.launch {
            operationEngine.activeOperations.collect { active ->
                _uiState.update { it.copy(activeOperations = active) }
            }
        }
        viewModelScope.launch {
            operationEngine.pendingConflict.collect { conflict ->
                _uiState.update { it.copy(pendingConflict = conflict) }
            }
        }
        viewModelScope.launch {
            permissionCoordinator.state.collect { perms ->
                val prevAccess = _uiState.value.permissionState?.canBrowseLocalDirectly
                _uiState.update { it.copy(permissionState = perms) }
                if (initialized && prevAccess == false && perms.canBrowseLocalDirectly) {
                    refreshAll()
                }
            }
        }
        viewModelScope.launch {
            storageRegistry.observeFavorites().collect { favs ->
                _uiState.update { it.copy(favoriteKeys = favs.map { f -> f.reference.stableKey }.toSet()) }
            }
        }
    }

    private var handledBrowseRequest = -1

    /**
     * Handles a navigation request once: a [target] opens that folder, null opens the internal
     * storage root. Re-entering the screen with the same [requestId] keeps the current folder.
     */
    fun handleBrowseRequest(requestId: Int, target: StorageReference?) {
        if (requestId == handledBrowseRequest) return
        handledBrowseRequest = requestId
        if (target != null) {
            openExternalTarget(target)
        } else if (initialized) {
            val locations = _uiState.value.storageLocations
            val root = locations.firstOrNull { it.isPrimary }?.rootReference
                ?: locations.firstOrNull { it.capabilities.canRead }?.rootReference
                ?: return
            openDirectory(PaneId.PRIMARY, root)
        }
    }

    fun openExternalTarget(reference: StorageReference) {
        viewModelScope.launch {
            if (!initialized) {
                loadLocationsAndInitialDirectory(initialTarget = reference)
            } else {
                openDirectory(PaneId.PRIMARY, reference)
            }
        }
    }

    fun refreshAll() {
        viewModelScope.launch {
            permissionCoordinator.refresh()
            val locations = runCatching { storageRegistry.listAllLocations() }.getOrDefault(emptyList())
            val media = runCatching { storageRegistry.listMediaCategoryLocations() }.getOrDefault(emptyList())
            _uiState.update { it.copy(storageLocations = locations, mediaLocations = media) }
            reloadCurrentDirectories()
        }
    }

    private fun reloadCurrentDirectories() {
        listingCache.clear()
        _uiState.value.primaryPane.currentDirectory?.let { openDirectory(PaneId.PRIMARY, it, preserveFilter = true) }
        _uiState.value.secondaryPane.currentDirectory?.let { openDirectory(PaneId.SECONDARY, it, preserveFilter = true) }
    }

    fun setActivePane(paneId: PaneId) {
        _uiState.update { it.copy(activePane = paneId) }
    }

    fun openDirectory(
        paneId: PaneId,
        directory: StorageReference,
        preserveFilter: Boolean = false,
    ) {
        nestedSearchJobs.remove(paneId)?.cancel()
        sortJobs.remove(paneId)?.cancel()
        openJobs.remove(paneId)?.cancel()
        openJobs[paneId] = viewModelScope.launch {
            val previous = _uiState.value.pane(paneId)
            val targetFilter = if (preserveFilter) previous.folderFilter else FolderFilterState()
            val showHidden = _uiState.value.showHiddenFiles
            val cacheKey = listingKey(directory, showHidden)
            val sameDirectory = previous.currentDirectory == directory
            val instant = listingCache[cacheKey] ?: previous.rawEntries.takeIf { sameDirectory }
            val instantVisible = instant?.let { entries ->
                offMainIfLarge(entries.size) {
                    applyFilterAndSort(entries, targetFilter.toFilterSpec(showHidden), _uiState.value.sortSpec)
                }
            }

            // Show the folder right away from memory; the live listing replaces it below.
            updatePane(paneId) {
                it.copy(
                    currentDirectory = directory,
                    rawEntries = instant.orEmpty(),
                    visibleEntries = instantVisible.orEmpty(),
                    listingCappedAt = (instant as? CappedListing)?.cap,
                    isLoading = true,
                    errorMessage = null,
                    isPermissionError = false,
                    selectedKeys = if (sameDirectory) it.selectedKeys else emptySet(),
                    folderFilter = targetFilter,
                    isNestedSearching = false,
                    nestedScannedCount = 0,
                    nestedResultsTruncated = false,
                )
            }

            val provider = runCatching { storageRegistry.providerFor(directory) }.getOrElse { err ->
                updatePane(paneId) {
                    it.copy(isLoading = false, errorMessage = err.message ?: "Unsupported storage location.")
                }
                return@launch
            }

            val listing = async { provider.listChildren(directory, showHidden = showHidden) }
            val header = async {
                val crumbs = runCatching { provider.getBreadcrumbs(directory) }
                    .getOrDefault(listOf(BreadcrumbSegment(directory.displayPath, directory)))
                val caps = runCatching { provider.capabilitiesOf(directory) }
                    .getOrDefault(FileCapabilities.READ_ONLY)
                updatePane(paneId) { it.copy(breadcrumbs = crumbs, capabilities = caps) }
                crumbs to caps
            }

            if (instant == null && directory.providerId == LocalStorageProvider.PROVIDER_ID) {
                launch {
                    runCatching { indexedSearch.children(directory.id, showHidden) }.getOrNull()?.let { indexed ->
                        val visible = offMainIfLarge(indexed.size) {
                            applyFilterAndSort(indexed, targetFilter.toFilterSpec(showHidden), _uiState.value.sortSpec)
                        }
                        updatePane(paneId) {
                            if (!it.isLoading || it.currentDirectory != directory) it
                            else it.copy(rawEntries = indexed, visibleEntries = visible)
                        }
                    }
                }
            }

            val childrenResult = listing.await()
            val (breadcrumbs, capabilities) = header.await()

            childrenResult.fold(
                onSuccess = { entries ->
                    cacheListing(cacheKey, entries)
                    val state = _uiState.value
                    val visible = offMainIfLarge(entries.size) {
                        applyFilterAndSort(entries, targetFilter.toFilterSpec(state.showHiddenFiles), state.sortSpec)
                    }
                    updatePane(paneId) {
                        it.copy(
                            currentDirectory = directory,
                            rawEntries = entries,
                            visibleEntries = visible,
                            listingCappedAt = (entries as? CappedListing)?.cap,
                            breadcrumbs = breadcrumbs,
                            capabilities = capabilities,
                            isLoading = false,
                            errorMessage = null,
                            isPermissionError = false,
                        )
                    }
                    if (directory.providerId == LocalStorageProvider.PROVIDER_ID) {
                        // Re-syncing the index reads every child again; skip it for folders the user only passes through.
                        launch {
                            delay(INDEX_REFRESH_DELAY_MS)
                            fileIndexer.refreshDirectory(directory.id)
                        }
                    }
                    if (targetFilter.isActive) {
                        triggerNestedSearch(paneId, directory, targetFilter, debounceMs = 0L)
                    }
                },
                onFailure = { error ->
                    listingCache.remove(cacheKey)
                    val isPerm = error is SecurityException
                    updatePane(paneId) {
                        it.copy(
                            currentDirectory = directory,
                            rawEntries = emptyList(),
                            visibleEntries = emptyList(),
                            listingCappedAt = null,
                            breadcrumbs = breadcrumbs,
                            capabilities = capabilities,
                            isLoading = false,
                            errorMessage = error.message ?: "Unable to read this folder.",
                            isPermissionError = isPerm,
                        )
                    }
                },
            )
        }
    }

    fun navigateUp(paneId: PaneId): Boolean {
        val crumbs = _uiState.value.pane(paneId).breadcrumbs
        if (crumbs.size <= 1) return false
        val parent = crumbs[crumbs.lastIndex - 1].reference
        openDirectory(paneId, parent)
        return true
    }

    fun toggleSelection(paneId: PaneId, entry: FileEntry) {
        val key = entry.reference.stableKey
        updatePane(paneId) { pane ->
            val next = if (key in pane.selectedKeys) pane.selectedKeys - key else pane.selectedKeys + key
            pane.copy(selectedKeys = next)
        }
        _uiState.update { it.copy(activePane = paneId) }
    }

    fun setSelection(paneId: PaneId, keys: Set<String>) {
        updatePane(paneId) { it.copy(selectedKeys = keys) }
        _uiState.update { it.copy(activePane = paneId) }
    }

    fun selectAll(paneId: PaneId) {
        updatePane(paneId) { pane ->
            pane.copy(selectedKeys = pane.visibleEntries.map { it.reference.stableKey }.toSet())
        }
    }

    fun clearSelection(paneId: PaneId) {
        updatePane(paneId) { it.copy(selectedKeys = emptySet()) }
    }

    fun setViewMode(mode: ViewMode) {
        _uiState.update { it.copy(viewMode = mode) }
    }

    fun updateSort(sortSpec: SortSpec) {
        _uiState.update { it.copy(sortSpec = sortSpec) }
        PaneId.entries.forEach { paneId ->
            showVisible(paneId, _uiState.value.pane(paneId).visibleEntries) { FileFormatters.sortEntries(it, sortSpec) }
        }
    }

    fun updateFolderQuery(paneId: PaneId, query: String) {
        updateFolderFilter(paneId, debounceMs = 220L) { it.copy(query = query) }
    }

    fun recordSearch(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch { preferencesRepository.recordSearchQuery(query) }
    }

    fun clearCurrentFolderFilter(paneId: PaneId) {
        updateFolderFilter(paneId, debounceMs = 0L) { FolderFilterState() }
    }

    private fun updateFolderFilter(
        paneId: PaneId,
        debounceMs: Long,
        transform: (FolderFilterState) -> FolderFilterState,
    ) {
        nestedSearchJobs.remove(paneId)?.cancel()
        val state = _uiState.value
        val pane = state.pane(paneId)
        val nextFilter = transform(pane.folderFilter)
        val dir = pane.currentDirectory
        val searchesSubfolders = nextFilter.isActive && dir != null

        // The folder's own matches show at once; a nested search across subfolders follows.
        updatePane(paneId) {
            it.copy(folderFilter = nextFilter, isNestedSearching = searchesSubfolders, nestedScannedCount = 0, nestedResultsTruncated = false)
        }
        val filterSpec = nextFilter.toFilterSpec(state.showHiddenFiles)
        showVisible(paneId, pane.rawEntries) { applyFilterAndSort(it, filterSpec, state.sortSpec) }
        if (searchesSubfolders) triggerNestedSearch(paneId, dir, nextFilter, debounceMs)
    }

    private fun triggerNestedSearch(
        paneId: PaneId,
        directory: StorageReference,
        filter: FolderFilterState,
        debounceMs: Long,
    ) {
        nestedSearchJobs.remove(paneId)?.cancel()
        nestedSearchJobs[paneId] = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)
            val showHidden = _uiState.value.showHiddenFiles
            val indexed = if (directory.providerId == LocalStorageProvider.PROVIDER_ID) {
                indexedSearch.search(filter.query, category = null, includeHidden = showHidden, scopePath = directory.id)
            } else {
                null
            }
            if (indexed != null) {
                val sortSpec = _uiState.value.sortSpec
                val sorted = offMainIfLarge(indexed.size) { FileFormatters.sortEntries(indexed, sortSpec) }
                sortJobs.remove(paneId)?.cancel()
                updatePane(paneId) { pane ->
                    if (pane.currentDirectory != directory) pane
                    else pane.copy(
                        visibleEntries = sorted,
                        isNestedSearching = false,
                        nestedScannedCount = 0,
                        nestedResultsTruncated = indexed.size >= IndexedSearch.DEFAULT_LIMIT,
                    )
                }
                return@launch
            }
            localSearchEngine.search(
                roots = listOf(directory),
                filter = filter.toFilterSpec(showHidden),
            ).collect { snapshot ->
                val sortSpec = _uiState.value.sortSpec
                val sorted = offMainIfLarge(snapshot.matches.size) { FileFormatters.sortEntries(snapshot.matches, sortSpec) }
                sortJobs.remove(paneId)?.cancel()
                updatePane(paneId) { pane ->
                    if (pane.currentDirectory != directory) pane
                    else pane.copy(
                        visibleEntries = sorted,
                        isNestedSearching = !snapshot.isComplete,
                        nestedScannedCount = snapshot.scannedCount,
                        nestedResultsTruncated = snapshot.isTruncated,
                    )
                }
            }
        }
    }

    fun createFolder(paneId: PaneId, name: String) {
        val parent = _uiState.value.pane(paneId).currentDirectory ?: return
        viewModelScope.launch {
            val result = operationEngine.execute(FileOperation.CreateFolder(parent, name))
            showMessage(
                if (result.status == OperationStatus.COMPLETED) "Created folder $name."
                else result.message ?: "Failed to create folder.",
            )
            openDirectory(paneId, parent, preserveFilter = true)
        }
    }

    fun createFile(paneId: PaneId, name: String) {
        val parent = _uiState.value.pane(paneId).currentDirectory ?: return
        viewModelScope.launch {
            val result = operationEngine.execute(FileOperation.CreateFile(parent, name))
            showMessage(
                if (result.status == OperationStatus.COMPLETED) "Created $name."
                else result.message ?: "Failed to create file.",
            )
            openDirectory(paneId, parent, preserveFilter = true)
        }
    }

    fun renameEntry(paneId: PaneId, entry: FileEntry, newName: String) {
        val dir = _uiState.value.pane(paneId).currentDirectory ?: return
        viewModelScope.launch {
            val result = operationEngine.execute(FileOperation.Rename(entry, newName))
            showMessage(
                if (result.status == OperationStatus.COMPLETED) "Renamed to $newName."
                else result.message ?: "Rename failed.",
            )
            clearSelection(paneId)
            openDirectory(paneId, dir, preserveFilter = true)
        }
    }

    fun moveToTrash(paneId: PaneId, targets: List<FileEntry>) {
        if (targets.isEmpty()) return
        val dir = _uiState.value.pane(paneId).currentDirectory ?: return
        val removedKeys = targets.map { it.reference.stableKey }.toSet()
        updatePane(paneId) { pane ->
            pane.copy(
                selectedKeys = emptySet(),
                rawEntries = pane.rawEntries.filterNot { it.reference.stableKey in removedKeys },
                visibleEntries = pane.visibleEntries.filterNot { it.reference.stableKey in removedKeys },
            )
        }
        operationEngine.enqueue(FileOperation.Trash(targets)) { result ->
            viewModelScope.launch {
                val msg = when (result.status) {
                    OperationStatus.COMPLETED -> "Moved ${FileFormatters.count(result.succeededCount, "item")} to Recycle Bin."
                    OperationStatus.PARTIAL_FAILURE ->
                        "Moved ${result.succeededCount} to Recycle Bin, failed ${result.failedCount}: ${result.message}"
                    else -> result.message ?: "Unable to move to Recycle Bin."
                }
                showMessage(msg)
                // A failed move puts the optimistically hidden items back.
                if (result.status != OperationStatus.COMPLETED && _uiState.value.pane(paneId).currentDirectory == dir) {
                    listingCache.keys.removeAll { it.startsWith(dir.stableKey + "|") }
                    openDirectory(paneId, dir, preserveFilter = true)
                }
            }
        }
    }

    fun copyToClipboard(paneId: PaneId, entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        operationEngine.setClipboard(ClipboardMode.COPY, entries)
        clearSelection(paneId)
        showMessage("${FileFormatters.count(entries.size, "item")} copied. Open a destination folder and tap Paste.")
    }

    fun cutToClipboard(paneId: PaneId, entries: List<FileEntry>) {
        if (entries.isEmpty()) return
        operationEngine.setClipboard(ClipboardMode.CUT, entries)
        clearSelection(paneId)
        showMessage("${FileFormatters.count(entries.size, "item")} ready to move. Open a destination folder and tap Move Here.")
    }

    fun clearClipboard() {
        operationEngine.clearClipboard()
    }

    /**
     * The entries that can go into [dest], or null (with a message) when none can. Checked before the
     * clipboard is cleared, so a paste into the wrong folder doesn't lose what was copied.
     */
    private fun transferableInto(dest: StorageReference, entries: List<FileEntry>, move: Boolean): List<FileEntry>? {
        if (entries.any { isSameOrInside(dest, it) }) {
            showMessage("A folder can't be copied or moved into itself.")
            return null
        }
        if (!move) return entries
        val remaining = entries.filterNot { isDirectChild(dest, it) }
        if (remaining.isEmpty()) {
            showMessage(if (entries.size == 1) "${entries.single().name} is already in this folder." else "These items are already in this folder.")
            return null
        }
        return remaining
    }

    private fun isSameOrInside(dest: StorageReference, source: FileEntry): Boolean {
        val src = source.reference
        if (dest.providerId != src.providerId) return false
        if (dest.stableKey == src.stableKey) return true
        return source.isDirectory && dest.providerId == LocalStorageProvider.PROVIDER_ID &&
            dest.id.startsWith(src.id.trimEnd('/') + "/")
    }

    private fun isDirectChild(dest: StorageReference, source: FileEntry): Boolean {
        val src = source.reference
        if (dest.providerId != src.providerId) return false
        if (source.parentReference?.stableKey == dest.stableKey) return true
        return dest.providerId == LocalStorageProvider.PROVIDER_ID && File(src.id).parent == File(dest.id).path
    }

    fun pasteClipboardHere(paneId: PaneId) {
        val clip = _uiState.value.clipboard ?: return
        val dest = _uiState.value.pane(paneId).currentDirectory ?: return
        val sources = transferableInto(dest, clip.entries, move = clip.mode == ClipboardMode.CUT) ?: return
        val operation = when (clip.mode) {
            ClipboardMode.COPY -> FileOperation.Copy(sources, dest)
            ClipboardMode.CUT -> FileOperation.Move(sources, dest)
        }
        operationEngine.clearClipboard()
        operationEngine.enqueue(operation) { result ->
            viewModelScope.launch {
                val verb = if (clip.mode == ClipboardMode.COPY) "Copied" else "Moved"
                val msg = when (result.status) {
                    OperationStatus.COMPLETED -> "$verb ${FileFormatters.count(result.succeededCount, "item")}."
                    OperationStatus.PARTIAL_FAILURE ->
                        "$verb ${result.succeededCount}, failed ${result.failedCount}: ${result.message}"
                    OperationStatus.CANCELLED -> "Operation cancelled."
                    else -> result.message ?: "Transfer failed."
                }
                showMessage(msg)
                refreshAll()
            }
        }
    }

    fun transferSelectionToOtherPane(sourcePaneId: PaneId, move: Boolean) {
        val targetPaneId = if (sourcePaneId == PaneId.PRIMARY) PaneId.SECONDARY else PaneId.PRIMARY
        val selected = _uiState.value.pane(sourcePaneId).selectedEntries
        val destination = _uiState.value.pane(targetPaneId).currentDirectory ?: return
        if (selected.isEmpty()) return
        val sources = transferableInto(destination, selected, move) ?: return

        clearSelection(sourcePaneId)
        val op = if (move) {
            FileOperation.Move(sources, destination)
        } else {
            FileOperation.Copy(sources, destination)
        }
        operationEngine.enqueue(op) { result ->
            viewModelScope.launch {
                val verb = if (move) "Moved" else "Copied"
                val msg = when (result.status) {
                    OperationStatus.COMPLETED -> "$verb ${FileFormatters.count(result.succeededCount, "item")} to the other pane."
                    OperationStatus.PARTIAL_FAILURE ->
                        "$verb ${result.succeededCount}, failed ${result.failedCount}."
                    else -> result.message ?: "Transfer failed."
                }
                showMessage(msg)
                refreshAll()
            }
        }
    }

    fun inspectProperties(entry: FileEntry) {
        viewModelScope.launch {
            val provider = runCatching { storageRegistry.providerFor(entry.reference) }.getOrNull() ?: return@launch
            provider.stat(entry.reference).fold(
                onSuccess = { meta -> _uiState.update { it.copy(inspectedMetadata = meta) } },
                onFailure = { err -> showMessage(err.message ?: "Unable to read file properties.") },
            )
        }
    }

    fun dismissProperties() {
        _uiState.update { it.copy(inspectedMetadata = null) }
    }

    fun isArchiveEntry(entry: FileEntry): Boolean =
        !entry.isDirectory && entry.reference.hasFilePath && archiveEngine.isArchive(entry.name)

    /** Where each item is on this device, for tools that read files directly; null if any has no path. */
    private suspend fun filesOf(entries: List<FileEntry>): List<File>? =
        entries.map { File(storageRegistry.localPathOf(it.reference) ?: return null) }

    /** New files go in the open folder, or, in a media category, beside the first item they came from. */
    private fun outputFolder(paneId: PaneId, sources: List<File>): File? {
        val dir = _uiState.value.pane(paneId).currentDirectory
        return if (dir?.providerId == LocalStorageProvider.PROVIDER_ID) File(dir.id) else sources.firstOrNull()?.parentFile
    }

    /** Shows a tool's new or changed file: in the open listing, and wherever its folder is shown. */
    private fun showToolResult(paneId: PaneId, folder: File?) {
        folder?.let { fileChangeNotifier.notifyChanged(listOf(StorageReference(LocalStorageProvider.PROVIDER_ID, it.path))) }
        _uiState.value.pane(paneId).currentDirectory?.let { openDirectory(paneId, it, preserveFilter = true) }
    }

    fun startPdfLockOrUnlock(paneId: PaneId, entry: FileEntry) {
        viewModelScope.launch {
            val file = filesOf(listOf(entry))?.single() ?: return@launch
            runCatching {
                pdfEngine.inspect(file)
            }.onSuccess { info ->
                _uiState.update {
                    it.copy(pendingPdfLock = PdfLockPrompt(paneId, entry, isLocked = info.isEncrypted))
                }
            }.onFailure { err ->
                showMessage(err.friendly("Couldn't read ${entry.name}. The file may be damaged."))
            }
        }
    }

    fun dismissPdfLockPrompt() {
        _uiState.update { it.copy(pendingPdfLock = null) }
    }

    fun confirmPdfLockOrUnlock(password: String, inPlace: Boolean) {
        val prompt = _uiState.value.pendingPdfLock ?: return
        _uiState.update { it.copy(pendingPdfLock = null, toolBusyMessage = if (prompt.isLocked) "Unlocking PDF…" else "Locking PDF…") }
        clearSelection(prompt.paneId)
        viewModelScope.launch {
            val file = filesOf(listOf(prompt.entry))?.single() ?: return@launch
            runCatching {
                toolJobs.run(if (prompt.isLocked) "Unlock ${file.name}" else "Lock ${file.name}") {
                    if (prompt.isLocked) pdfEngine.unlockPdf(file, password, inPlace)
                    else pdfEngine.lockPdf(file, password, inPlace)
                }
            }.onSuccess { out ->
                _uiState.update { it.copy(toolBusyMessage = null) }
                val msg = when {
                    prompt.isLocked && inPlace -> "Unlocked ${out.name}."
                    prompt.isLocked -> "Saved an unlocked copy as ${out.name}."
                    inPlace -> "Locked ${out.name} with a password."
                    else -> "Saved a locked copy as ${out.name}."
                }
                showMessage(msg)
                showToolResult(prompt.paneId, out.parentFile)
            }.onFailure { err ->
                _uiState.update { it.copy(toolBusyMessage = null) }
                val action = if (prompt.isLocked) "unlock" else "lock"
                showMessage(err.friendly("Couldn't $action ${prompt.entry.name}. The file may be damaged."))
            }
        }
    }

    fun compressSelection(paneId: PaneId, entries: List<FileEntry>, archiveName: String, password: String?) {
        if (entries.isEmpty()) return
        val cleanName = withExtension(archiveName, "zip")
        clearSelection(paneId)
        viewModelScope.launch {
            val sources = filesOf(entries) ?: return@launch
            val folder = outputFolder(paneId, sources) ?: return@launch
            _uiState.update { it.copy(toolBusyMessage = "Compressing to $cleanName…") }
            runCatching {
                toolJobs.run("Compress to $cleanName") {
                    val destZip = FileFormatters.uniqueSibling(folder, cleanName, isDirectory = false)
                    archiveEngine.compressToZip(sources, destZip, password)
                }
            }.onSuccess { out ->
                _uiState.update { it.copy(toolBusyMessage = null) }
                showMessage("Compressed ${FileFormatters.count(entries.size, "item")} into ${out.name}.${passwordNote(password)}")
                showToolResult(paneId, folder)
            }.onFailure { err ->
                _uiState.update { it.copy(toolBusyMessage = null) }
                showMessage(err.friendly("Couldn't create $cleanName. Check that there's enough free space."))
            }
        }
    }

    /**
     * Extracts [entries] one after another; [firstPassword] opens the first. A locked archive pauses
     * the run on a password prompt that holds the rest, so answering or skipping it carries on.
     */
    fun extractArchives(paneId: PaneId, entries: List<FileEntry>, toSubfolder: Boolean, firstPassword: String? = null) {
        val archives = entries.filter(::isArchiveEntry)
        _uiState.update { it.copy(pendingExtractPassword = null) }
        if (archives.isEmpty()) return
        clearSelection(paneId)
        viewModelScope.launch {
            val archiveFiles = filesOf(archives) ?: return@launch
            var extracted = 0
            var files = 0
            val failures = mutableListOf<String>()
            var unsafe = false
            var outOfSpace = false
            var notWritable = false
            for ((index, entry) in archives.withIndex()) {
                _uiState.update { it.copy(toolBusyMessage = "Extracting ${entry.name}…") }
                val archive = archiveFiles[index]
                val parent = archive.parentFile ?: continue
                val result = runCatching {
                    toolJobs.run("Extract ${entry.name}") {
                        val dest = if (toSubfolder) {
                            FileFormatters.uniqueSibling(parent, archiveEngine.defaultExtractFolderName(archive.name), isDirectory = true)
                        } else {
                            parent
                        }
                        archiveEngine.extract(archive, dest, password = firstPassword.takeIf { index == 0 })
                    }
                }
                if (result.exceptionOrNull() is CancellationException) return@launch
                val error = result.exceptionOrNull()
                if (error is ArchiveException.PasswordRequired || error is ArchiveException.WrongPassword) {
                    _uiState.update {
                        it.copy(
                            toolBusyMessage = null,
                            pendingExtractPassword = ExtractPasswordPrompt(
                                paneId = paneId,
                                entry = entry,
                                toSubfolder = toSubfolder,
                                error = "Incorrect password.".takeIf { error is ArchiveException.WrongPassword },
                                remaining = archives.drop(index + 1),
                            ),
                        )
                    }
                    if (extracted > 0) showToolResult(paneId, archiveFiles.first().parentFile)
                    return@launch
                }
                if (error == null) {
                    extracted++
                    files += result.getOrThrow()
                } else {
                    failures += entry.name
                    if (error is ArchiveException.SecurityViolation) unsafe = true
                    if (error is ArchiveException.OutOfSpace) outOfSpace = true
                    if (error is ArchiveException.WriteFailed) notWritable = true
                }
            }
            _uiState.update { it.copy(toolBusyMessage = null) }
            val reason = when {
                outOfSpace -> "there isn't enough free space"
                notWritable -> "this folder can't be written to"
                unsafe -> "it isn't safe to open"
                else -> "it may be damaged or in an unsupported format"
            }
            showMessage(
                when {
                    failures.isEmpty() && archives.size == 1 ->
                        "Extracted ${FileFormatters.count(files, "file")} from ${archives.single().name}."
                    failures.isEmpty() ->
                        "Extracted ${FileFormatters.count(files, "file")} from ${FileFormatters.count(extracted, "archive")}."
                    extracted == 0 && failures.size == 1 -> "Couldn't extract ${failures.single()}: $reason."
                    extracted == 0 -> "Couldn't extract ${FileFormatters.count(failures.size, "archive")}: $reason."
                    else -> "Extracted $extracted of ${extracted + failures.size} archives. " +
                        "${FileFormatters.selectionTitle(failures)} couldn't be extracted."
                },
            )
            showToolResult(paneId, archiveFiles.first().parentFile)
        }
    }

    /** Skips the locked archive; the ones queued after it are still extracted. */
    fun dismissExtractPasswordPrompt() {
        val prompt = _uiState.value.pendingExtractPassword ?: return
        _uiState.update { it.copy(pendingExtractPassword = null) }
        if (prompt.remaining.isNotEmpty()) extractArchives(prompt.paneId, prompt.remaining, prompt.toSubfolder)
    }

    fun submitExtractPassword(password: String) {
        val prompt = _uiState.value.pendingExtractPassword ?: return
        extractArchives(prompt.paneId, listOf(prompt.entry) + prompt.remaining, prompt.toSubfolder, firstPassword = password)
    }

    /** Whether a PDF on this device is password-locked, or null when it can't be read. */
    suspend fun isPdfLocked(entry: FileEntry): Boolean? {
        if (!entry.isPdf) return null
        val file = filesOf(listOf(entry))?.single() ?: return null
        return runCatching { pdfEngine.inspect(file).isEncrypted }.getOrNull()
    }

    fun mergePdfs(paneId: PaneId, entries: List<FileEntry>, outputName: String, password: String?) {
        if (entries.size < 2) return
        createPdf(paneId, entries, outputName, password, "Merging ${entries.size} PDFs…", pdfEngine::mergePdfs) { out ->
            "Merged ${entries.size} PDFs into ${out.name}."
        }
    }

    fun createPdfFromImages(paneId: PaneId, entries: List<FileEntry>, outputName: String, password: String?) {
        if (entries.isEmpty()) return
        val images = FileFormatters.count(entries.size, "image")
        createPdf(paneId, entries, outputName, password, "Creating a PDF from $images…", pdfEngine::imagesToPdf) { out ->
            "Created ${out.name} from $images."
        }
    }

    /** Merge and Create PDF alike: a new PDF beside the sources, locked when a password was given. */
    private fun createPdf(
        paneId: PaneId,
        entries: List<FileEntry>,
        outputName: String,
        password: String?,
        busy: String,
        build: suspend (List<File>, File, String?) -> File,
        done: (File) -> String,
    ) {
        val cleanName = withExtension(outputName, "pdf")
        clearSelection(paneId)
        viewModelScope.launch {
            val sources = filesOf(entries) ?: return@launch
            val folder = outputFolder(paneId, sources) ?: return@launch
            _uiState.update { it.copy(toolBusyMessage = busy) }
            runCatching {
                toolJobs.run(busy.removeSuffix("…")) {
                    build(sources, FileFormatters.uniqueSibling(folder, cleanName, isDirectory = false), password)
                }
            }.onSuccess { out ->
                _uiState.update { it.copy(toolBusyMessage = null) }
                showMessage(done(out) + passwordNote(password))
                showToolResult(paneId, folder)
            }.onFailure { err ->
                _uiState.update { it.copy(toolBusyMessage = null) }
                showMessage(err.friendly("Couldn't create $cleanName. One of the files may be damaged, or there isn't enough free space."))
            }
        }
    }

    private fun withExtension(name: String, extension: String): String =
        name.trim().let {
            if (it.endsWith(".$extension", ignoreCase = true)) FileFormatters.fitName(it.dropLast(extension.length + 1), it.takeLast(extension.length + 1))
            else FileFormatters.fitName(it, ".$extension")
        }

    private fun passwordNote(password: String?): String = if (password != null) " It needs your password to open." else ""

    fun toggleFavorite(entry: FileEntry) {
        viewModelScope.launch {
            val added = storageRegistry.toggleFavorite(entry)
            showMessage(if (added) "Added ${entry.name} to Favorites." else "Removed ${entry.name} from Favorites.")
        }
    }

    fun resolveShareableUri(reference: StorageReference): Uri? =
        storageRegistry.resolveShareableUri(reference)

    fun resolveConflict(decision: ConflictDecision) {
        operationEngine.resolveConflict(decision)
    }

    fun buildAllFilesIntent() = permissionCoordinator.buildAllFilesAccessIntent()

    fun runtimeMediaPermissions() = permissionCoordinator.runtimeMediaPermissionsToRequest()

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    private suspend fun loadLocationsAndInitialDirectory(initialTarget: StorageReference?) {
        permissionCoordinator.refresh()
        val locations = runCatching { storageRegistry.listAllLocations() }.getOrDefault(emptyList())
        val media = runCatching { storageRegistry.listMediaCategoryLocations() }.getOrDefault(emptyList())
        _uiState.update { it.copy(storageLocations = locations, mediaLocations = media) }

        val perms = permissionCoordinator.state.value
        val defaultPrimary = initialTarget
            ?: locations.firstOrNull { it.isPrimary && perms.canBrowseLocalDirectly }?.rootReference
            ?: locations.firstOrNull { it.capabilities.canRead }?.rootReference
            ?: media.firstOrNull()?.rootReference

        val defaultSecondary = locations.firstOrNull { it.rootReference != defaultPrimary }?.rootReference
            ?: defaultPrimary

        initialized = true
        if (defaultPrimary != null) openDirectory(PaneId.PRIMARY, defaultPrimary)
        if (defaultSecondary != null) openDirectory(PaneId.SECONDARY, defaultSecondary)
    }

    private fun updatePane(paneId: PaneId, transform: (BrowserPaneState) -> BrowserPaneState) {
        _uiState.update { state ->
            when (paneId) {
                PaneId.PRIMARY -> state.copy(primaryPane = transform(state.primaryPane))
                PaneId.SECONDARY -> state.copy(secondaryPane = transform(state.secondaryPane))
            }
        }
    }

    private fun applyFilterAndSort(
        entries: List<FileEntry>,
        filterSpec: FilterSpec,
        sortSpec: SortSpec,
    ): List<FileEntry> {
        val filtered = entries.filter { FileFormatters.matchesFilter(it, filterSpec) }
        return FileFormatters.sortEntries(filtered, sortSpec)
    }

    /** Sorting tens of thousands of entries costs whole frames, so big lists are worked on in the background. */
    private suspend fun <T> offMainIfLarge(size: Int, work: () -> T): T =
        if (size < BACKGROUND_SORT_MIN) work() else withContext(Dispatchers.Default) { work() }

    /** Replaces a pane's visible list with [compute] of [input]; a newer request for the pane cancels an older one. */
    private fun showVisible(paneId: PaneId, input: List<FileEntry>, compute: (List<FileEntry>) -> List<FileEntry>) {
        sortJobs.remove(paneId)?.cancel()
        if (input.size < BACKGROUND_SORT_MIN) {
            val visible = compute(input)
            updatePane(paneId) { it.copy(visibleEntries = visible) }
            return
        }
        sortJobs[paneId] = viewModelScope.launch {
            val visible = withContext(Dispatchers.Default) { compute(input) }
            updatePane(paneId) { it.copy(visibleEntries = visible) }
        }
    }

    /** The PDF and archive engines word their own failures for people; anything else gets [fallback]. */
    private fun Throwable.friendly(fallback: String): String =
        if (this is PdfException || this is ArchiveException) message ?: fallback else fallback

    private fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    private companion object {
        const val LISTING_CACHE_SIZE = 40
        const val LISTING_CACHE_MAX_ITEMS = 100_000
        const val INDEX_REFRESH_DELAY_MS = 2_000L
        const val BACKGROUND_SORT_MIN = 2_000
    }
}
