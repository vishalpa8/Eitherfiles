package app.aetherfiles

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.nearby.NearbyController
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.RecycleBinManager
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DrawerUiState(
    val storageLocations: List<StorageLocation> = emptyList(),
    val trashCount: Int = 0,
    val activeTransferCount: Int = 0,
)

@HiltViewModel
class AppNavigationViewModel @Inject constructor(
    private val storageRegistry: StorageRegistry,
    private val permissionCoordinator: PermissionCoordinator,
    private val preferencesRepository: AppPreferencesRepository,
    private val nearby: NearbyController,
    recycleBinManager: RecycleBinManager,
    operationEngine: FileOperationEngine,
) : ViewModel() {

    private val _storageLocations = MutableStateFlow<List<StorageLocation>>(emptyList())

    val drawerState: StateFlow<DrawerUiState> = combine(
        _storageLocations,
        recycleBinManager.observeTrashCount(),
        operationEngine.activeOperations,
        nearby.state,
    ) { locations, trashCount, activeOps, nearbyState ->
        DrawerUiState(
            storageLocations = locations,
            trashCount = trashCount,
            activeTransferCount = activeOps.size + if (nearbyState.phase.isOpen) 1 else 0,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DrawerUiState(),
    )

    /** True only on the very first launch without access; never becomes true again once dismissed. */
    val showFirstRunAccessPrompt: StateFlow<Boolean> = combine(
        preferencesRepository.storageAccessPrompted,
        permissionCoordinator.state,
    ) { prompted, perms ->
        !prompted && !perms.canBrowseLocalDirectly
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = false,
    )

    init {
        refreshLocations()
    }

    fun refreshLocations() {
        viewModelScope.launch {
            _storageLocations.value = runCatching { storageRegistry.listAllLocations() }.getOrDefault(emptyList())
        }
    }

    fun markAccessPrompted() {
        viewModelScope.launch { preferencesRepository.markStorageAccessPrompted() }
    }

    fun buildAllFilesIntent(): Intent? = permissionCoordinator.buildAllFilesAccessIntent()

    fun runtimeMediaPermissions(): Array<String> = permissionCoordinator.runtimeMediaPermissionsToRequest()

    fun onAccessResult() {
        permissionCoordinator.refresh()
        refreshLocations()
    }

    fun recordRecentOpen(entry: FileEntry) {
        viewModelScope.launch { storageRegistry.recordRecentAccess(entry) }
    }

    fun sendNearby(entries: List<FileEntry>) {
        nearby.send(entries)
    }
}
