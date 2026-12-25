package app.aetherfiles.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.model.AppPreferences
import app.aetherfiles.core.model.AppUpdateManager
import app.aetherfiles.core.model.AppUpdateState
import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.FavoriteLocation
import app.aetherfiles.core.model.PermissionState
import app.aetherfiles.core.model.SortDirection
import app.aetherfiles.core.model.SortField
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.ViewMode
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

data class ToolsSettingsUiState(
    val preferences: AppPreferences = AppPreferences(),
    val permissionState: PermissionState? = null,
    val favorites: List<FavoriteLocation> = emptyList(),
    val updateState: AppUpdateState = AppUpdateState.Idle,
    val message: String? = null,
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val preferencesRepository: AppPreferencesRepository,
    private val permissionCoordinator: PermissionCoordinator,
    private val storageRegistry: StorageRegistry,
    private val updateManager: AppUpdateManager,
) : ViewModel() {

    private val _message = MutableStateFlow<String?>(null)

    val uiState: StateFlow<ToolsSettingsUiState> = combine(
        preferencesRepository.preferences,
        permissionCoordinator.state,
        storageRegistry.observeFavorites(),
        updateManager.state,
        _message,
    ) { prefs, perms, favorites, updateState, msg ->
        ToolsSettingsUiState(
            preferences = prefs,
            permissionState = perms,
            favorites = favorites,
            updateState = updateState,
            message = msg,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ToolsSettingsUiState(),
    )

    fun refreshPermissions() {
        permissionCoordinator.refresh()
    }

    fun setDefaultViewMode(mode: ViewMode) {
        viewModelScope.launch { preferencesRepository.setDefaultViewMode(mode) }
    }

    fun setShowHiddenFiles(show: Boolean) {
        viewModelScope.launch { preferencesRepository.setShowHiddenFiles(show) }
    }

    fun setFoldersFirst(foldersFirst: Boolean) {
        viewModelScope.launch { preferencesRepository.setFoldersFirst(foldersFirst) }
    }

    fun setDefaultSort(field: SortField, direction: SortDirection) {
        viewModelScope.launch { preferencesRepository.setDefaultSort(field, direction) }
    }

    fun setCopyBufferSizeKb(sizeKb: Int) {
        viewModelScope.launch { preferencesRepository.setCopyBufferSizeKb(sizeKb) }
    }

    fun setChecksumAlgorithm(algorithm: ChecksumAlgorithm) {
        viewModelScope.launch { preferencesRepository.setChecksumAlgorithm(algorithm) }
    }

    fun setMaxConcurrentTransfers(concurrency: Int) {
        viewModelScope.launch { preferencesRepository.setMaxConcurrentTransfers(concurrency) }
    }

    fun setTrashRetentionDays(days: Int) {
        viewModelScope.launch { preferencesRepository.setTrashRetentionDays(days) }
    }

    fun removeFavorite(reference: StorageReference) {
        viewModelScope.launch {
            storageRegistry.removeFavorite(reference)
        }
    }

    fun dismissMessage() {
        _message.value = null
    }

    fun buildAllFilesIntent() = permissionCoordinator.buildAllFilesAccessIntent()

    fun runtimeMediaPermissions() = permissionCoordinator.runtimeMediaPermissionsToRequest()

    fun checkForUpdate() = updateManager.checkForUpdate(silent = false)

    fun installUpdate() = updateManager.installUpdate()

    fun canRequestPackageInstalls(): Boolean = updateManager.canRequestPackageInstalls()
}
