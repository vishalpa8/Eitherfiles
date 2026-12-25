package app.aetherfiles.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.model.AppUpdateManager
import app.aetherfiles.core.model.AppUpdateState
import app.aetherfiles.core.model.FavoriteLocation
import app.aetherfiles.core.model.FileChange
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileClipboard
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.MediaCategoryRoot
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.PermissionState
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File
import javax.inject.Inject

data class HomeUiState(
    val isLoading: Boolean = true,
    val storageLocations: List<StorageLocation> = emptyList(),
    val primaryStorage: StorageLocation? = null,
    val recentFiles: List<FileEntry> = emptyList(),
    val favorites: List<FavoriteLocation> = emptyList(),
    val activeOperations: List<OperationProgress> = emptyList(),
    val clipboard: FileClipboard? = null,
    val permissionState: PermissionState? = null,
    val statusBanner: String? = null,
    val updateState: AppUpdateState = AppUpdateState.Idle,
    val updateDismissed: Boolean = false,
)

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val storageRegistry: StorageRegistry,
    private val operationEngine: FileOperationEngine,
    private val permissionCoordinator: PermissionCoordinator,
    private val updateManager: AppUpdateManager,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _locations = MutableStateFlow<List<StorageLocation>>(emptyList())
    private val _recentFiles = MutableStateFlow<List<FileEntry>>(emptyList())
    private val _isLoading = MutableStateFlow(true)
    private val _statusBanner = MutableStateFlow<String?>(null)

    private val recentFiles = combine(storageRegistry.observeRecentFiles(), _recentFiles, changeNotifier.changes.onStart { emit(FileChange(emptySet())) }) { opened, newest, _ ->
        opened.filter { it.reference.providerId != LocalStorageProvider.PROVIDER_ID || File(it.reference.id).exists() }
            .ifEmpty { newest }
    }.flowOn(Dispatchers.IO)

    private val updatePair = combine(updateManager.state, updateManager.dismissedVersion) { state, dismissed ->
        state to dismissed
    }

    val uiState: StateFlow<HomeUiState> = combine(
        combine(_isLoading, _locations, recentFiles, _statusBanner) { loading, locs, recents, banner ->
            Quad(loading, locs, recents, banner)
        },
        combine(storageRegistry.observeFavorites(), operationEngine.activeOperations, operationEngine.clipboard) { favs, ops, clip ->
            Triple(favs, ops, clip)
        },
        permissionCoordinator.state,
        updatePair,
    ) { base, opsGroup, perms, (uState, dismissedVer) ->
        val primary = base.second.firstOrNull { it.isPrimary } ?: base.second.firstOrNull()
        val offerVersion = (uState as? AppUpdateState.Available)?.info?.version
        HomeUiState(
            isLoading = base.first,
            storageLocations = base.second,
            primaryStorage = primary,
            recentFiles = base.third,
            favorites = opsGroup.first,
            activeOperations = opsGroup.second,
            clipboard = opsGroup.third,
            permissionState = perms,
            statusBanner = base.fourth,
            updateState = uState,
            updateDismissed = offerVersion != null && offerVersion == dismissedVer,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = HomeUiState(),
    )

    init {
        refresh()
        viewModelScope.launch {
            changeNotifier.changes.collect { refresh(silent = true) }
        }
    }

    fun refresh(silent: Boolean = false) {
        viewModelScope.launch {
            if (!silent) _isLoading.value = true
            permissionCoordinator.refresh()
            _locations.value = runCatching { storageRegistry.listAllLocations() }.getOrDefault(emptyList())
            _recentFiles.value = runCatching { storageRegistry.mediaStoreProvider.queryRecentFiles(5) }
                .getOrDefault(emptyList())
            _isLoading.value = false
        }
    }

    fun mediaRootReference(root: MediaCategoryRoot): StorageReference =
        storageRegistry.mediaRootReference(root)

    fun dismissBanner() {
        _statusBanner.value = null
    }

    fun canRequestPackageInstalls(): Boolean = updateManager.canRequestPackageInstalls()

    fun installUpdate() = updateManager.installUpdate()

    fun dismissUpdateOffer() = updateManager.dismissOffer()

    fun buildAllFilesIntent() = permissionCoordinator.buildAllFilesAccessIntent()

    fun runtimeMediaPermissions() = permissionCoordinator.runtimeMediaPermissionsToRequest()

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}
