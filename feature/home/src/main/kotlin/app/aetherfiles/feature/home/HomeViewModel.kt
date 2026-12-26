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
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.nearby.NearbyController
import app.aetherfiles.core.nearby.NearbyState
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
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
    val nearbyState: NearbyState = NearbyState(),
    val clipboard: FileClipboard? = null,
    val permissionState: PermissionState? = null,
    val statusBanner: String? = null,
    val updateState: AppUpdateState = AppUpdateState.Idle,
    val updateDismissed: Boolean = false,
)

@OptIn(FlowPreview::class)
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val storageRegistry: StorageRegistry,
    private val operationEngine: FileOperationEngine,
    private val nearbyController: NearbyController,
    private val permissionCoordinator: PermissionCoordinator,
    private val updateManager: AppUpdateManager,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _locations = MutableStateFlow<List<StorageLocation>>(emptyList())
    private val _recentFiles = MutableStateFlow<List<FileEntry>>(emptyList())
    private val _isLoading = MutableStateFlow(true)
    private val _statusBanner = MutableStateFlow<String?>(null)
    private var refreshJob: Job? = null

    private val recentFiles = combine(
        storageRegistry.observeRecentFiles(),
        _recentFiles,
        changeNotifier.changes.onStart { emit(FileChange(emptySet())) },
    ) { opened, newest, _ ->
        opened.mapNotNull { entry ->
            if (entry.reference.providerId != LocalStorageProvider.PROVIDER_ID) return@mapNotNull entry
            val file = File(entry.reference.id)
            when {
                !file.exists() -> null
                file.isFile -> entry.copy(sizeBytes = file.length(), lastModifiedEpochMs = file.lastModified())
                else -> entry
            }
        }.ifEmpty { newest }
    }.flowOn(Dispatchers.IO)

    private val updatePair = combine(updateManager.state, updateManager.dismissedVersion) { state, dismissed ->
        state to dismissed
    }

    val uiState: StateFlow<HomeUiState> = combine(
        combine(_isLoading, _locations, recentFiles, _statusBanner) { loading, locs, recents, banner ->
            Quad(loading, locs, recents, banner)
        },
        combine(
            storageRegistry.observeFavorites(),
            operationEngine.activeOperations,
            operationEngine.clipboard,
            nearbyController.state,
        ) { favs, ops, clip, nearby ->
            Quad(favs, ops, clip, nearby)
        },
        permissionCoordinator.state,
        updatePair,
    ) { base, opsGroup, perms, (uState, dismissedVer) ->
        val primary = base.second.firstOrNull { it.isPrimary } ?: base.second.firstOrNull()
        val offerVersion = when (uState) {
            is AppUpdateState.Available -> uState.info.version
            is AppUpdateState.Error -> uState.retryInfo?.version
            else -> null
        }
        HomeUiState(
            isLoading = base.first,
            storageLocations = base.second,
            primaryStorage = primary,
            recentFiles = base.third,
            favorites = opsGroup.first,
            activeOperations = opsGroup.second,
            clipboard = opsGroup.third,
            nearbyState = opsGroup.fourth,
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
            changeNotifier.changes
                .debounce(CHANGE_DEBOUNCE_MS)
                .collect { refresh(silent = true) }
        }
    }

    fun refresh(silent: Boolean = false) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            if (!silent) _isLoading.value = true
            permissionCoordinator.refresh()
            _locations.value = runSuspendCatching { storageRegistry.listAllLocations() }.getOrDefault(emptyList())
            _recentFiles.value = runSuspendCatching { storageRegistry.mediaStoreProvider.queryRecentFiles(5) }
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

    private companion object {
        const val CHANGE_DEBOUNCE_MS = 250L
    }
}
