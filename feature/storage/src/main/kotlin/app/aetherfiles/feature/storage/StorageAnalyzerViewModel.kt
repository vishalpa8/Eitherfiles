package app.aetherfiles.feature.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.AnalyzedVolume
import app.aetherfiles.core.indexing.CategoryShare
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexState
import app.aetherfiles.core.indexing.SizedEntry
import app.aetherfiles.core.indexing.StorageAnalyzer
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.operations.FileOperationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
            indexer.state
                .distinctUntilChangedBy { Triple(it.isReady, it.isIndexing, it.lastIndexedEpochMs) }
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
        _uiState.update { it.copy(tab = tab) }
    }

    fun openFolder(entry: FileEntry) {
        if (!entry.isDirectory) return
        _uiState.update { it.copy(pathStack = it.pathStack + entry.reference.id) }
        loadChildren()
    }

    fun goUp(): Boolean {
        if (!_uiState.value.canGoUp) return false
        _uiState.update { it.copy(pathStack = it.pathStack.dropLast(1)) }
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
                if (ok) {
                    entry.parentReference?.id?.let(indexer::refreshDirectory)
                    delay(INDEX_SYNC_DELAY_MS)
                    reload()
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
        }
    }

    private fun loadChildren() {
        val path = _uiState.value.currentPath ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true) }
            val children = analyzer.children(path, includeHidden)
            val stack = _uiState.value.pathStack
            if (!File(path).exists() && stack.size > 1) {
                _uiState.update { it.copy(pathStack = stack.dropLast(1)) }
                loadChildren()
                return@launch
            }
            _uiState.update {
                it.copy(
                    children = children,
                    currentTotalBytes = children.sumOf { c -> c.sizeBytes },
                    isLoading = false,
                )
            }
        }
    }

    private companion object {
        const val INDEX_SYNC_DELAY_MS = 400L
    }
}
