package app.aetherfiles.feature.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.DuplicateFinder
import app.aetherfiles.core.indexing.DuplicateGroup
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.indexing.IndexState
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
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
    val selectedCount: Int
        get() = groups.sumOf { g -> g.files.count { it.reference.id in selectedPaths } }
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
    private var removing = false

    /** The first scan starts by itself once the index is ready; after that, only when asked. */
    private var autoScanStarted = false

    init {
        indexer.ensureFresh()
        viewModelScope.launch {
            indexer.state.collect { index ->
                _uiState.update { it.copy(index = index) }
                if (!autoScanStarted && index.isReady && !index.isIndexing) scan()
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
        autoScanStarted = true
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val includeHidden = preferencesRepository.preferences.first().showHiddenFiles
            _uiState.update { it.copy(isScanning = true, checkedSizes = 0, totalSizes = 0) }
            // Only files seen for the first time are auto-selected, so the user's choices survive a rescan.
            val known = _uiState.value.groups.flatMapTo(HashSet()) { g -> g.files.map { it.reference.id } }
            val handled = Collections.newSetFromMap(IdentityHashMap<DuplicateGroup, Boolean>())
            try {
                finder.scan(includeHidden = includeHidden).collect { scan ->
                    val autoSelect = ArrayList<String>()
                    scan.groups.forEach { group ->
                        if (!handled.add(group)) return@forEach
                        group.files.drop(1).forEach { if (it.reference.id !in known) autoSelect += it.reference.id }
                        group.files.forEach { known += it.reference.id }
                    }
                    _uiState.update { state ->
                        val nextSelected = sanitizeSelection(scan.groups, state.selectedPaths + autoSelect)
                        state.copy(
                            groups = scan.groups,
                            selectedPaths = nextSelected,
                            checkedSizes = scan.checkedSizes,
                            totalSizes = scan.totalSizes,
                            isScanning = !scan.isComplete,
                            hasScanned = scan.isComplete || state.hasScanned,
                        )
                    }
                }
            } finally {
                _uiState.update { it.copy(isScanning = false) }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        _uiState.update { it.copy(isScanning = false) }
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
        if (state.isScanning) {
            _uiState.update { it.copy(message = "Wait for the scan to finish or cancel it before deleting.") }
            return
        }
        if (state.selectedCount == 0) return
        if (removing) return
        removing = true
        viewModelScope.launch {
            var handedOffToEngine = false
            try {
                val plan = withContext(Dispatchers.IO) { planRemoval(state.groups, state.selectedPaths) }
                val skippedNote = if (plan.skipped > 0) {
                    " Skipped ${FileFormatters.count(plan.skipped, "file")} that changed since the scan or would have removed the last copy."
                } else {
                    ""
                }
                if (plan.targets.isEmpty()) {
                    _uiState.update { it.copy(message = "Nothing was moved.$skippedNote Scan again to refresh.") }
                    return@launch
                }
                val targetPaths = plan.targets.mapTo(HashSet()) { it.reference.id }
                operationEngine.enqueue(FileOperation.Trash(plan.targets)) { result ->
                    viewModelScope.launch {
                        removing = false
                        pruneMissing { it in targetPaths }
                        _uiState.update { s ->
                            s.copy(
                                message = when (result.status) {
                                    OperationStatus.COMPLETED -> "Moved ${FileFormatters.count(result.succeededCount, "duplicate")} to Recycle Bin."
                                    else -> result.message ?: "Some files couldn't be moved."
                                } + skippedNote,
                            )
                        }
                    }
                }
                handedOffToEngine = true
            } finally {
                if (!handedOffToEngine) removing = false
            }
        }
    }

    private class RemovalPlan(val targets: List<FileEntry>, val skipped: Int)

    /**
     * Re-checks the disk right before removing: a file is only removed if it is still exactly what was
     * hashed, and only while another copy in its group is also still intact. Selections can outlive
     * the scan (a kept copy deleted elsewhere, a rescan), so the keep-one rule is enforced here too.
     */
    private fun planRemoval(groups: List<DuplicateGroup>, selected: Set<String>): RemovalPlan {
        val targets = ArrayList<FileEntry>()
        var skipped = 0
        for (group in groups) {
            val chosen = group.files.filter { it.reference.id in selected }
            if (chosen.isEmpty()) continue
            val keptIntact = group.files.any { it.reference.id !in selected && isUnchanged(it, group.sizeBytes) }
            if (!keptIntact) {
                skipped += chosen.size
                continue
            }
            chosen.forEach { if (isUnchanged(it, group.sizeBytes)) targets += it else skipped++ }
        }
        return RemovalPlan(targets, skipped)
    }

    private fun isUnchanged(entry: FileEntry, size: Long): Boolean {
        val file = File(entry.reference.id)
        return file.isFile && file.length() == size && file.lastModified() == entry.lastModifiedEpochMs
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
            val survivingGroups = s.groups
                .map { g -> g.copy(files = g.files.filter { it.reference.id !in missing }) }
                .filter { it.files.size > 1 }
            s.copy(
                groups = survivingGroups,
                selectedPaths = sanitizeSelection(survivingGroups, s.selectedPaths - missing),
            )
        }
    }

    /** Intersects selection with surviving files and enforces the keep-at-least-one-copy invariant. */
    private fun sanitizeSelection(groups: List<DuplicateGroup>, selected: Set<String>): Set<String> {
        if (selected.isEmpty() || groups.isEmpty()) return emptySet()
        val valid = groups.flatMapTo(HashSet()) { g -> g.files.map { it.reference.id } }
        val result = selected.filterTo(HashSet()) { it in valid }
        groups.forEach { group ->
            if (group.files.isNotEmpty() && group.files.all { it.reference.id in result }) {
                result.remove(group.files.first().reference.id)
            }
        }
        return result
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }
}
