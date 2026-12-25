package app.aetherfiles.feature.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.AnalyzedVolume
import app.aetherfiles.core.indexing.CategoryShare
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexedSearch
import app.aetherfiles.core.indexing.IndexState
import app.aetherfiles.core.indexing.SizedEntry
import app.aetherfiles.core.indexing.StorageAnalyzer
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.operations.FileOperationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

enum class AnalyzerTab(val label: String) {
    FOLDERS("Folders"),
    LARGEST("Largest files"),
    TYPES("By type"),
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
) : ViewModel() {

    private val _uiState = MutableStateFlow(AnalyzerUiState())
    val uiState: StateFlow<AnalyzerUiState> = _uiState.asStateFlow()

    private var includeHidden = false

    init {
        indexer.ensureFresh()
        viewModelScope.launch {
            includeHidden = preferencesRepository.preferences.first().showHiddenFiles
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
        _uiState.update { it.copy(selectedVolume = volume, pathStack = listOf(volume.path)) }
        reload()
    }

    fun selectTab(tab: AnalyzerTab) {
        _uiState.update { it.copy(tab = tab, openCategory = null, categoryFiles = emptyList()) }
    }

    fun openCategory(category: FileCategory) {
        val root = _uiState.value.selectedVolume?.path ?: return
        _uiState.update {
            if (it.openCategory == category) it else it.copy(openCategory = category, categoryFiles = emptyList())
        }
        viewModelScope.launch {
            val files = withContext(Dispatchers.IO) {
                runCatching { indexedSearch.filesInCategory(root, category, includeHidden) }
                    .getOrDefault(emptyList())
                    .filter { File(it.reference.id).exists() }
                    .map { SizedEntry(it, it.sizeBytes, 0) }
            }
            _uiState.update { if (it.openCategory == category) it.copy(categoryFiles = files) else it }
        }
    }

    /** Steps back inside the analyzer; returns false when there is nothing left to go back to. */
    fun back(): Boolean {
        val state = _uiState.value
        return when {
            state.tab == AnalyzerTab.TYPES && state.openCategory != null -> {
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
        operationEngine.enqueue(FileOperation.Trash(listOf(entry))) { result ->
            viewModelScope.launch {
                val ok = result.status == OperationStatus.COMPLETED
                _uiState.update {
                    it.copy(message = if (ok) "Moved \"${entry.name}\" to Recycle Bin." else result.message ?: "Couldn't delete.")
                }
                // The index re-syncs from the change signal and its revision bump reloads totals.
                if (ok) {
                    val path = entry.reference.id
                    _uiState.update { s ->
                        s.copy(
                            children = s.children.filterNot { it.entry.reference.id == path },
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
        viewModelScope.launch {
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
            val categories = analyzer.categories(root)
            _uiState.update { it.copy(largestFiles = largest, categories = categories) }
            _uiState.value.openCategory?.let(::openCategory)
        }
    }

    private fun loadChildren() {
        val path = _uiState.value.currentPath ?: return
        viewModelScope.launch {
            val children = analyzer.children(path, includeHidden)
            val stack = _uiState.value.pathStack
            if (!File(path).exists() && stack.size > 1) {
                _uiState.update { it.copy(pathStack = stack.dropLast(1)) }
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
