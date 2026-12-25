package app.aetherfiles.core.model

import kotlinx.coroutines.flow.StateFlow

data class AppUpdateInfo(
    val version: String,
    val versionCode: Long,
    val notes: String,
    val downloadUrl: String,
    val sha256: String,
)

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data object UpToDate : AppUpdateState
    data class Available(val info: AppUpdateInfo) : AppUpdateState
    data class Downloading(val info: AppUpdateInfo, val progress: Float) : AppUpdateState
    data class Installing(val info: AppUpdateInfo) : AppUpdateState
    data class Error(val message: String, val retryInfo: AppUpdateInfo? = null) : AppUpdateState
}

interface AppUpdateManager {
    val state: StateFlow<AppUpdateState>
    val dismissedVersion: StateFlow<String?>

    fun checkForUpdate(silent: Boolean = false)
    fun installUpdate()
    fun dismissOffer()
    fun canRequestPackageInstalls(): Boolean
}
