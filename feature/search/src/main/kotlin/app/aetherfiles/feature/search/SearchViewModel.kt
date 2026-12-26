package app.aetherfiles.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.indexing.IndexedSearch
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FilterSpec
import app.aetherfiles.core.model.SortSpec
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.operations.LocalSearchEngine
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SearchUiState(
    val query: String = "",
    val selectedCategory: FileCategory? = null,
    val showHiddenFiles: Boolean = false,
    val isSearching: Boolean = false,
    val scannedCount: Int = 0,
    val isTruncated: Boolean = false,
    val errorMessage: String? = null,
    val results: List<FileEntry> = emptyList(),
    val recentSearches: List<String> = emptyList(),
    val scopeLabel: String = "All Accessible Storage",
    val scopedRoot: StorageReference? = null,
)

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchEngine: LocalSearchEngine,
    private val storageRegistry: StorageRegistry,
    private val preferencesRepository: AppPreferencesRepository,
    private val indexedSearch: IndexedSearch,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SearchUiState())
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    private var activeSearchJob: Job? = null

    init {
        viewModelScope.launch {
            preferencesRepository.recentSearches.collect { recent ->
                _uiState.update { it.copy(recentSearches = recent) }
            }
        }
        viewModelScope.launch {
            preferencesRepository.preferences.collect { prefs ->
                val changed = _uiState.value.showHiddenFiles != prefs.showHiddenFiles
                _uiState.update { it.copy(showHiddenFiles = prefs.showHiddenFiles) }
                if (changed && hasActiveFilter(_uiState.value)) {
                    scheduleSearch(debounceMs = 0L)
                }
            }
        }
        viewModelScope.launch {
            changeNotifier.changes
                .debounce(300L)
                .collect {
                    if (hasActiveFilter(_uiState.value) && !_uiState.value.isSearching) {
                        scheduleSearch(debounceMs = 0L)
                    }
                }
        }
    }

    fun updateQuery(query: String) {
        _uiState.update { it.copy(query = query, errorMessage = null) }
        scheduleSearch(debounceMs = 260L)
    }

    fun selectCategory(category: FileCategory?) {
        _uiState.update { it.copy(selectedCategory = category, errorMessage = null) }
        scheduleSearch(debounceMs = 0L)
    }

    fun runSearchNow() {
        val q = _uiState.value.query.trim()
        if (q.isNotEmpty()) {
            viewModelScope.launch { preferencesRepository.recordSearchQuery(q) }
        }
        scheduleSearch(debounceMs = 0L)
    }

    fun recordCurrentQuery() {
        val q = _uiState.value.query.trim()
        if (q.isNotEmpty()) viewModelScope.launch { preferencesRepository.recordSearchQuery(q) }
    }

    fun applyRecentSearch(query: String) {
        _uiState.update { it.copy(query = query, errorMessage = null) }
        scheduleSearch(debounceMs = 0L)
    }

    fun clearRecentSearches() {
        viewModelScope.launch { preferencesRepository.clearRecentSearches() }
    }

    fun cancelSearch() {
        activeSearchJob?.cancel()
        _uiState.update { it.copy(isSearching = false) }
    }

    private fun hasActiveFilter(s: SearchUiState): Boolean =
        s.query.isNotBlank() || s.selectedCategory != null

    private fun scheduleSearch(debounceMs: Long) {
        activeSearchJob?.cancel()
        val snapshot = _uiState.value
        val filter = FilterSpec(
            query = snapshot.query,
            category = snapshot.selectedCategory,
            showHidden = snapshot.showHiddenFiles,
        )
        if (!filter.isActive) {
            _uiState.update {
                it.copy(
                    isSearching = false,
                    results = emptyList(),
                    scannedCount = 0,
                    isTruncated = false,
                    errorMessage = null,
                )
            }
            return
        }

        // Clear stale matches right away so users cannot click outdated rows during debounce.
        _uiState.update { it.copy(isSearching = true, isTruncated = false, errorMessage = null) }

        activeSearchJob = viewModelScope.launch {
            try {
                if (debounceMs > 0L) delay(debounceMs)
                _uiState.update { it.copy(isSearching = true, scannedCount = 0, isTruncated = false) }

                val scope = snapshot.scopedRoot
                val indexed = if (scope == null || scope.providerId == LocalStorageProvider.PROVIDER_ID) {
                    indexedSearch.searchWithStatus(
                        query = snapshot.query,
                        category = snapshot.selectedCategory,
                        includeHidden = snapshot.showHiddenFiles,
                        scopePath = scope?.id,
                    )
                } else {
                    null
                }
                if (indexed != null) {
                    _uiState.update {
                        it.copy(
                            results = indexed.entries,
                            isTruncated = indexed.isTruncated,
                            isSearching = false,
                            scannedCount = 0,
                        )
                    }
                    return@launch
                }
                _uiState.update { it.copy(results = emptyList()) }

                val roots = snapshot.scopedRoot?.let { listOf(it) }
                    ?: buildList {
                        addAll(storageRegistry.listAllLocations().map { it.rootReference })
                        if (isEmpty()) {
                            addAll(storageRegistry.listMediaCategoryLocations().map { it.rootReference })
                        }
                    }

                val defaultSort = SortSpec()
                searchEngine.search(roots = roots, filter = filter).collect { update ->
                    _uiState.update {
                        it.copy(
                            results = FileFormatters.sortEntries(update.matches, defaultSort),
                            scannedCount = update.scannedCount,
                            isTruncated = update.matches.size >= 500,
                            isSearching = !update.isComplete,
                        )
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSearching = false,
                        errorMessage = e.message ?: "Search couldn't finish.",
                    )
                }
            }
        }
    }
}
