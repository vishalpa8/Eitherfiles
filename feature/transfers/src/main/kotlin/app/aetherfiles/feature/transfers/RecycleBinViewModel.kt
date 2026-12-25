package app.aetherfiles.feature.transfers

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.operations.RecycleBinManager
import app.aetherfiles.core.operations.RestoreConflictException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** A restore that stopped because an item with the same name already sits at the destination. */
data class RestoreConflict(
    val item: TrashItem,
    val existingName: String,
    val folderName: String,
)

data class RecycleBinUiState(
    val items: List<TrashItem> = emptyList(),
    val totalCount: Int = 0,
    val totalBytes: Long = 0L,
    val isLoaded: Boolean = false,
    val message: String? = null,
    val restoreConflict: RestoreConflict? = null,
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
    private val _conflict = MutableStateFlow<RestoreConflict?>(null)

    val uiState: StateFlow<RecycleBinUiState> = combine(
        pageLimit.flatMapLatest { recycleBinManager.observeTrashPage(it) },
        recycleBinManager.observeTrashCount(),
        recycleBinManager.observeTrashTotalBytes(),
        _message,
        _conflict,
    ) { items, count, bytes, msg, conflict ->
        RecycleBinUiState(
            items = items,
            totalCount = count,
            totalBytes = bytes,
            isLoaded = true,
            message = msg,
            restoreConflict = conflict,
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

    fun restore(item: TrashItem) = runRestore(item, replaceExisting = false)

    /** Replaces the clashing item: it goes to the Recycle Bin and the restored one takes its place. */
    fun replaceOnRestore() {
        val conflict = _conflict.value ?: return
        _conflict.value = null
        runRestore(conflict.item, replaceExisting = true)
    }

    fun dismissRestoreConflict() {
        _conflict.value = null
    }

    private fun runRestore(item: TrashItem, replaceExisting: Boolean) {
        viewModelScope.launch {
            val result = withContext(NonCancellable) {
                recycleBinManager.restore(item, replaceExisting = replaceExisting)
            }
            result.fold(
                onSuccess = { _message.value = "Restored \"${item.originalName}\"." },
                onFailure = { err ->
                    if (err is RestoreConflictException) {
                        _conflict.value = RestoreConflict(item, err.existingName, err.destinationLabel)
                    } else {
                        _message.value = err.message ?: "Restore failed."
                    }
                },
            )
        }
    }

    fun permanentlyDelete(item: TrashItem) {
        viewModelScope.launch {
            withContext(NonCancellable) { recycleBinManager.permanentlyDelete(item) }.fold(
                onSuccess = { _message.value = "Deleted \"${item.originalName}\" permanently." },
                onFailure = { err -> _message.value = err.message ?: "Delete failed." },
            )
        }
    }

    fun emptyTrash() {
        viewModelScope.launch {
            val count = withContext(NonCancellable) { recycleBinManager.emptyTrash() }
            pageLimit.value = PAGE_SIZE
            _message.value = "Recycle Bin emptied (${FileFormatters.count(count, "item")})."
        }
    }

    fun dismissMessage() {
        _message.value = null
    }

    private companion object {
        const val PAGE_SIZE = 40
    }
}
