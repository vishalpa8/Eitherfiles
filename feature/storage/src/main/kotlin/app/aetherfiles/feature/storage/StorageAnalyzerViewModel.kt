package app.aetherfiles.feature.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.AnalyzedVolume
import app.aetherfiles.core.indexing.CategoryShare
import app.aetherfiles.core.indexing.CleanupFinder
import app.aetherfiles.core.indexing.CleanupGroup
import app.aetherfiles.core.indexing.CleanupKind
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexState
import app.aetherfiles.core.indexing.IndexedSearch
import app.aetherfiles.core.indexing.SizedEntry
import app.aetherfiles.core.indexing.StorageAnalyzer
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.operations.FileOperationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

enum class AnalyzerTab(val label: String) {
    FOLDERS("Folders"),
    LARGEST("Largest files"),
    TYPES("By type"),
    CLEANUP("Clean up"),
}

data class AnalyzerUiState(
    val index: IndexState = IndexState(),
    val volumes: List<AnalyzedVolume> = emptyList(),
    val selectedVolume: AnalyzedVolume? = null,
    val tab: AnalyzerTab = AnalyzerTab.FOLDERS,
    /** Folder drill-down stack; the first element is the volume root. */
    val pathStack: List<String> = emptyList(),
    val currentTotalBytes: Long = 0L,
    val children: List<SizedEntry> = emptyList(),
    val largestFiles: List<SizedEntry> = emptyList(),
    val categories: List<CategoryShare> = emptyList(),
    /** The category opened from the By type tab, with its files. */
    val openCategory: FileCategory? = null,
    val categoryFiles: List<SizedEntry> = emptyList(),
    val cleanupGroups: List<CleanupGroup> = emptyList(),
    val isScanningCleanup: Boolean = false,
    /** The group being cleared right now. */
    val cleaning: CleanupKind? = null,
    val isLoading: Boolean = true,
    val message: String? = null,
) {
    val currentPath: String? get() = pathStack.lastOrNull()
    val canGoUp: Boolean get() = pathStack.size > 1
}

@HiltViewModel
class StorageAnalyzerViewModel @Inject constructor(
    private val analyzer: StorageAnalyzer,
    private val indexer: FileIndexer,
    private val indexedSearch: IndexedSearch,
    private val operationEngine: FileOperationEngine,
    private val preferencesRepository: AppPreferencesRepository,
    private val cleanupFinder: CleanupFinder,
) : ViewModel() {

    private val _uiState = MutableStateFlow(AnalyzerUiState())
    val uiState: StateFlow<AnalyzerUiState> = _uiState.asStateFlow()

    private var includeHidden = false
    private var reloadJob: Job? = null
    private var childrenJob: Job? = null
    private var categoryJob: Job? = null
    private var cleanupJob: Job? = null
    private val deletingPaths = HashSet<String>()

    init {
        indexer.ensureFresh()
        viewModelScope.launch {
            preferencesRepository.preferences
                .map { it.showHiddenFiles }
                .distinctUntilChanged()
                .collect { hidden ->
                    val changed = includeHidden != hidden
                    includeHidden = hidden
                    if (changed && _uiState.value.selectedVolume != null) reload()
                }
        }
        viewModelScope.launch {
            if (!indexer.state.value.isReady) reload()
            indexer.state
                .distinctUntilChangedBy { listOf(it.isReady, it.isIndexing, it.lastIndexedEpochMs, it.revision) }
                .collect { index ->
                    _uiState.update { it.copy(index = index) }
                    if (index.isReady && !index.isIndexing) reload()
                }
        }
        viewModelScope.launch {
            indexer.state.collect { index -> _uiState.update { it.copy(index = index) } }
        }
    }

    fun selectVolume(volume: AnalyzedVolume) {
        _uiState.update {
            it.copy(
                selectedVolume = volume,
                pathStack = listOf(volume.path),
                openCategory = null,
                categoryFiles = emptyList(),
                isLoading = true,
            )
        }
        reload()
    }

    fun selectTab(tab: AnalyzerTab) {
        categoryJob?.cancel()
        _uiState.update { it.copy(tab = tab, openCategory = null, categoryFiles = emptyList()) }
        if (tab == AnalyzerTab.CLEANUP) scanCleanup()
    }

    /** Clears [entries] of one cleanup group, or the whole group when null, in a single operation. */
    fun cleanUp(kind: CleanupKind, entries: List<FileEntry>? = null) {
        val state = _uiState.value
        val root = state.selectedVolume?.path ?: return
        if (state.cleaning != null) return
        val chosen = entries ?: state.cleanupGroups.firstOrNull { it.kind == kind }?.items?.map { it.entry }.orEmpty()
        if (chosen.isEmpty()) return
        _uiState.update { it.copy(cleaning = kind) }
        viewModelScope.launch {
            val targets = cleanupFinder.stillClearable(kind, root, chosen)
            if (targets.isEmpty()) {
                _uiState.update { it.copy(cleaning = null, message = "Nothing left to clear.") }
                scanCleanup()
                return@launch
            }
            val operation = if (kind.deletesPermanently) FileOperation.Delete(targets, onlyIfEmpty = true) else FileOperation.Trash(targets)
            operationEngine.enqueue(operation) { result ->
                viewModelScope.launch {
                    val ok = result.status == OperationStatus.COMPLETED
                    val what = if (targets.size == 1) "\"${targets.first().name}\"" else FileFormatters.count(targets.size, "item")
                    val done = if (kind.deletesPermanently) "Deleted $what." else "Moved $what to Recycle Bin."
                    _uiState.update {
                        it.copy(
                            cleaning = null,
                            message = if (ok) done else result.message ?: "Couldn't clear everything.",
                        )
                    }
                    scanCleanup()
                }
            }
        }
    }

    private fun scanCleanup() {
        val root = _uiState.value.selectedVolume?.path ?: return
        cleanupJob?.cancel()
        _uiState.update { it.copy(isScanningCleanup = true) }
        cleanupJob = viewModelScope.launch {
            val groups = runSuspendCatching { cleanupFinder.scan(root) }.getOrDefault(emptyList())
            _uiState.update {
                if (it.selectedVolume?.path != root) it else it.copy(cleanupGroups = groups, isScanningCleanup = false)
            }
        }
    }

    fun openCategory(category: FileCategory) {
        val root = _uiState.value.selectedVolume?.path ?: return
        _uiState.update {
            if (it.openCategory == category) it else it.copy(openCategory = category, categoryFiles = emptyList())
        }
        categoryJob?.cancel()
        categoryJob = viewModelScope.launch {
            val files = withContext(Dispatchers.IO) {
                runSuspendCatching { indexedSearch.filesInCategory(root, category, includeHidden) }
                    .getOrDefault(emptyList())
                    .map { SizedEntry(it, it.sizeBytes, 0) }
            }
            _uiState.update {
                if (it.openCategory == category && it.selectedVolume?.path == root) {
                    it.copy(categoryFiles = files)
                } else {
                    it
                }
            }
        }
    }

    /** Steps back inside the analyzer; returns false when there is nothing left to go back to. */
    fun back(): Boolean {
        val state = _uiState.value
        return when {
            state.tab == AnalyzerTab.TYPES && state.openCategory != null -> {
                categoryJob?.cancel()
                _uiState.update { it.copy(openCategory = null, categoryFiles = emptyList()) }
                true
            }
            state.tab == AnalyzerTab.FOLDERS -> goUp()
            else -> false
        }
    }

    fun openFolder(entry: FileEntry) {
        if (!entry.isDirectory) return
        _uiState.update {
            it.copy(pathStack = it.pathStack + entry.reference.id, children = emptyList(), isLoading = true)
        }
        loadChildren()
    }

    fun goUp(): Boolean {
        if (!_uiState.value.canGoUp) return false
        _uiState.update { it.copy(pathStack = it.pathStack.dropLast(1), children = emptyList(), isLoading = true) }
        loadChildren()
        return true
    }

    fun rescan() {
        indexer.rebuild()
    }

    fun moveToTrash(entry: FileEntry) {
        val path = entry.reference.id
        if (!deletingPaths.add(path)) return
        operationEngine.enqueue(FileOperation.Trash(listOf(entry))) { result ->
            viewModelScope.launch {
                deletingPaths.remove(path)
                val ok = result.status == OperationStatus.COMPLETED
                _uiState.update {
                    it.copy(message = if (ok) "Moved \"${entry.name}\" to Recycle Bin." else result.message ?: "Couldn't delete.")
                }
                // The index re-syncs from the change signal and its revision bump reloads totals.
                if (ok) {
                    _uiState.update { s ->
                        val nextChildren = s.children.filterNot { it.entry.reference.id == path }
                        s.copy(
                            children = nextChildren,
                            currentTotalBytes = nextChildren.sumOf { it.sizeBytes },
                            largestFiles = s.largestFiles.filterNot { it.entry.reference.id == path },
                            categoryFiles = s.categoryFiles.filterNot { it.entry.reference.id == path },
                        )
                    }
                }
            }
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun reload() {
        reloadJob?.cancel()
        reloadJob = viewModelScope.launch {
            val volumes = analyzer.volumes()
            val selected = _uiState.value.selectedVolume?.let { prev -> volumes.firstOrNull { it.path == prev.path } }
                ?: volumes.firstOrNull()
            _uiState.update { state ->
                state.copy(
                    volumes = volumes,
                    selectedVolume = selected,
                    pathStack = state.pathStack.takeIf { it.isNotEmpty() && it.first() == selected?.path }
                        ?: listOfNotNull(selected?.path),
                )
            }
            val root = selected?.path ?: run {
                _uiState.update { it.copy(isLoading = false) }
                return@launch
            }
            loadChildren()
            val largest = analyzer.largestFiles(root, includeHidden)
            val categories = analyzer.categories(root, includeHidden)
            _uiState.update { state ->
                if (state.selectedVolume?.path != root) state
                else state.copy(largestFiles = largest, categories = categories)
            }
            _uiState.value.openCategory?.let(::openCategory)
            if (_uiState.value.tab == AnalyzerTab.CLEANUP && _uiState.value.cleaning == null) scanCleanup()
        }
    }

    private fun loadChildren() {
        val path = _uiState.value.currentPath ?: return
        childrenJob?.cancel()
        childrenJob = viewModelScope.launch {
            val (children, exists) = withContext(Dispatchers.IO) {
                analyzer.children(path, includeHidden) to File(path).exists()
            }
            val currentState = _uiState.value
            if (currentState.currentPath != path) return@launch
            if (!exists && currentState.pathStack.size > 1) {
                _uiState.update { state ->
                    if (state.currentPath == path && state.pathStack.size > 1) {
                        state.copy(pathStack = state.pathStack.dropLast(1))
                    } else {
                        state
                    }
                }
                loadChildren()
                return@launch
            }
            _uiState.update {
                if (it.currentPath != path) it
                else it.copy(
                    children = children,
                    currentTotalBytes = children.sumOf { c -> c.sizeBytes },
                    isLoading = false,
                )
            }
        }
    }
}
