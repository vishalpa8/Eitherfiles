package app.aetherfiles

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.nearby.NearbyController
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.RecycleBinManager
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.mediastore.MediaStoreStorageProvider
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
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
    private val operationEngine: FileOperationEngine,
    recycleBinManager: RecycleBinManager,
) : ViewModel() {

    private val _storageLocations = MutableStateFlow<List<StorageLocation>>(emptyList())

    val pendingConflict: StateFlow<ConflictPrompt?> = operationEngine.pendingConflict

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
            _storageLocations.value = runSuspendCatching { storageRegistry.listAllLocations() }.getOrDefault(emptyList())
        }
    }

    fun markAccessPrompted() {
        viewModelScope.launch { preferencesRepository.markStorageAccessPrompted() }
    }

    fun buildAllFilesIntent(): Intent? = permissionCoordinator.buildAllFilesAccessIntent()

    fun runtimeMediaPermissions(): Array<String> = permissionCoordinator.runtimeMediaPermissionsToRequest()

    fun mediaPermissionsIfAllFilesDeclined(): Array<String>? = permissionCoordinator.mediaPermissionsIfAllFilesDeclined()

    fun onAccessResult() {
        permissionCoordinator.refresh()
        refreshLocations()
    }

    fun recordRecentOpen(entry: FileEntry) {
        viewModelScope.launch { storageRegistry.recordRecentAccess(entry) }
    }

    /** Media-library items point at a readable file on disk; the built-in viewers need that file. */
    suspend fun resolveForViewer(entry: FileEntry): FileEntry {
        if (entry.isDirectory || entry.reference.providerId != MediaStoreStorageProvider.PROVIDER_ID) return entry
        val path = runSuspendCatching { storageRegistry.localPathOf(entry.reference) }.getOrNull() ?: return entry
        val readable = withContext(Dispatchers.IO) { File(path).canRead() }
        if (!readable) return entry
        return entry.copy(
            reference = StorageReference(LocalStorageProvider.PROVIDER_ID, path, path),
            parentReference = File(path).parent?.let { StorageReference(LocalStorageProvider.PROVIDER_ID, it, it) },
        )
    }

    fun resolveConflict(decision: ConflictDecision) {
        operationEngine.resolveConflict(decision)
    }

    /** Returns true when at least one selected item is on local storage and ready to send. */
    fun sendNearby(entries: List<FileEntry>): Boolean {
        val hasLocal = nearby.hasLocalEntries(entries)
        nearby.send(entries)
        return hasLocal
    }
}
