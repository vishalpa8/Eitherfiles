package app.aetherfiles.feature.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.DuplicateFinder
import app.aetherfiles.core.indexing.DuplicateGroup
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexState
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Collections
import java.util.IdentityHashMap
import javax.inject.Inject

data class DuplicatesUiState(
    val index: IndexState = IndexState(),
    val groups: List<DuplicateGroup> = emptyList(),
    /** Paths marked for removal. Every group always keeps at least one file. */
    val selectedPaths: Set<String> = emptySet(),
    val isScanning: Boolean = false,
    val checkedSizes: Int = 0,
    val totalSizes: Int = 0,
    val hasScanned: Boolean = false,
    val message: String? = null,
) {
    val selectedBytes: Long
        get() = groups.sumOf { g -> g.sizeBytes * g.files.count { it.reference.id in selectedPaths } }
    val wastedBytes: Long get() = groups.sumOf { it.wastedBytes }
}

@HiltViewModel
class DuplicatesViewModel @Inject constructor(
    private val finder: DuplicateFinder,
    private val indexer: FileIndexer,
    private val operationEngine: FileOperationEngine,
    private val preferencesRepository: AppPreferencesRepository,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _uiState = MutableStateFlow(DuplicatesUiState())
    val uiState: StateFlow<DuplicatesUiState> = _uiState.asStateFlow()

    private var scanJob: Job? = null

    init {
        indexer.ensureFresh()
        viewModelScope.launch {
            indexer.state.collect { index ->
                val wasWaiting = !_uiState.value.hasScanned && !_uiState.value.isScanning
                _uiState.update { it.copy(index = index) }
                if (wasWaiting && index.isReady && !index.isIndexing) scan()
            }
        }
        viewModelScope.launch {
            changeNotifier.changes.collect { change ->
                val folders = change.directories
                    .filter { it.providerId == LocalStorageProvider.PROVIDER_ID }
                    .map { "${it.id.trimEnd('/')}/" }
                if (folders.isNotEmpty()) pruneMissing { path -> folders.any { path.startsWith(it) } }
            }
        }
    }

    fun scan() {
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val includeHidden = preferencesRepository.preferences.first().showHiddenFiles
            _uiState.update { it.copy(isScanning = true, checkedSizes = 0, totalSizes = 0) }
            // Only files seen for the first time are auto-selected, so the user's choices survive a rescan.
            val known = _uiState.value.groups.flatMapTo(HashSet()) { g -> g.files.map { it.reference.id } }
            val handled = Collections.newSetFromMap(IdentityHashMap<DuplicateGroup, Boolean>())
            finder.scan(includeHidden = includeHidden).collect { scan ->
                val autoSelect = ArrayList<String>()
                scan.groups.forEach { group ->
                    if (!handled.add(group)) return@forEach
                    group.files.drop(1).forEach { if (it.reference.id !in known) autoSelect += it.reference.id }
                    group.files.forEach { known += it.reference.id }
                }
                _uiState.update { state ->
                    state.copy(
                        groups = scan.groups,
                        selectedPaths = state.selectedPaths + autoSelect,
                        checkedSizes = scan.checkedSizes,
                        totalSizes = scan.totalSizes,
                        isScanning = !scan.isComplete,
                        hasScanned = scan.isComplete || state.hasScanned,
                    )
                }
            }
        }
    }

    fun toggle(group: DuplicateGroup, path: String) {
        _uiState.update { state ->
            val next = if (path in state.selectedPaths) state.selectedPaths - path else state.selectedPaths + path
            val groupPaths = group.files.map { it.reference.id }
            if (groupPaths.all { it in next }) {
                state.copy(message = "Keep at least one copy of each file.")
            } else {
                state.copy(selectedPaths = next)
            }
        }
    }

    fun moveSelectedToTrash() {
        val state = _uiState.value
        val targets = state.groups.flatMap { it.files }.filter { it.reference.id in state.selectedPaths }
        if (targets.isEmpty()) return
        val targetPaths = targets.mapTo(HashSet()) { it.reference.id }
        operationEngine.enqueue(FileOperation.Trash(targets)) { result ->
            viewModelScope.launch {
                pruneMissing { it in targetPaths }
                _uiState.update { s ->
                    s.copy(
                        message = when (result.status) {
                            OperationStatus.COMPLETED -> "Moved ${FileFormatters.count(result.succeededCount, "duplicate")} to Recycle Bin."
                            else -> result.message ?: "Some files couldn't be moved."
                        },
                    )
                }
            }
        }
    }

    /**
     * Drops files that no longer exist (deleted here or anywhere else) and groups left with one copy.
     * Only files whose path passes [mayBeAffected] are checked on disk.
     */
    private suspend fun pruneMissing(mayBeAffected: (String) -> Boolean) {
        val groups = _uiState.value.groups
        if (groups.isEmpty()) return
        val missing = withContext(Dispatchers.IO) {
            groups.asSequence()
                .flatMap { it.files }
                .map { it.reference.id }
                .filter { mayBeAffected(it) && !File(it).exists() }
                .toSet()
        }
        if (missing.isEmpty()) return
        _uiState.update { s ->
            s.copy(
                groups = s.groups
                    .map { g -> g.copy(files = g.files.filter { it.reference.id !in missing }) }
                    .filter { it.files.size > 1 },
                selectedPaths = s.selectedPaths - missing,
            )
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
