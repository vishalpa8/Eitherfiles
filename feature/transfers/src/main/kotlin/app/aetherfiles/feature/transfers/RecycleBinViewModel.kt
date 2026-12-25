package app.aetherfiles.feature.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.operations.RecycleBinManager
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RecycleBinUiState(
    val items: List<TrashItem> = emptyList(),
    val totalCount: Int = 0,
    val totalBytes: Long = 0L,
    val isLoaded: Boolean = false,
    val message: String? = null,
) {
    val hasMore: Boolean get() = items.size < totalCount
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RecycleBinViewModel @Inject constructor(
    private val recycleBinManager: RecycleBinManager,
) : ViewModel() {

    private val pageLimit = MutableStateFlow(PAGE_SIZE)
    private val _message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<RecycleBinUiState> = combine(
        pageLimit.flatMapLatest { recycleBinManager.observeTrashPage(it) },
        recycleBinManager.observeTrashCount(),
        recycleBinManager.observeTrashTotalBytes(),
        _message,
    ) { items, count, bytes, msg ->
        RecycleBinUiState(
            items = items,
            totalCount = count,
            totalBytes = bytes,
            isLoaded = true,
            message = msg,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RecycleBinUiState(),
    )

    fun loadMore() {
        val state = uiState.value
        if (!state.hasMore || state.items.size < pageLimit.value) return
        pageLimit.update { it + PAGE_SIZE }
    }

    fun restore(item: TrashItem) {
        viewModelScope.launch {
            recycleBinManager.restore(item).fold(
                onSuccess = { _message.value = "Restored \"${item.originalName}\"." },
                onFailure = { err -> _message.value = err.message ?: "Restore failed." },
            )
        }
    }

    fun permanentlyDelete(item: TrashItem) {
        viewModelScope.launch {
            recycleBinManager.permanentlyDelete(item).fold(
                onSuccess = { _message.value = "Deleted \"${item.originalName}\" permanently." },
                onFailure = { err -> _message.value = err.message ?: "Delete failed." },
            )
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            val count = recycleBinManager.emptyTrash()
            pageLimit.value = PAGE_SIZE
            _message.value = "Recycle Bin emptied ($count item(s))."
        }
    }

    fun dismissMessage() {
        _message.value = null
    }

    private companion object {
        const val PAGE_SIZE = 40
    }
}
