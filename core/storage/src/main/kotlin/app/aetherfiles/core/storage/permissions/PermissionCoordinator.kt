package app.aetherfiles.core.storage.permissions

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import app.aetherfiles.core.model.PermissionState
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class PermissionCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val _state = MutableStateFlow(evaluate())
    val state: StateFlow<PermissionState> = _state.asStateFlow()

    fun refresh(): PermissionState {
        val current = evaluate()
        _state.value = current
        return current
    }

    fun evaluate(): PermissionState {
        val api = Build.VERSION.SDK_INT
        val allFiles = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            false
        }
        val legacy = hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE) &&
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE))

        val visualUserSelected = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)

        val mediaImages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_IMAGES) || visualUserSelected
        } else {
            legacy
        }
        val mediaVideo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_VIDEO) || visualUserSelected
        } else {
            legacy
        }
        val mediaAudio = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.READ_MEDIA_AUDIO)
        } else {
            legacy
        }
        val notifications = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasPermission(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            true
        }
        val safCount = runCatching { context.contentResolver.persistedUriPermissions.size }.getOrDefault(0)

        return PermissionState(
            hasAllFilesAccess = allFiles,
            hasLegacyStoragePermission = legacy,
            hasMediaImages = mediaImages,
            hasMediaVideo = mediaVideo,
            hasMediaAudio = mediaAudio,
            hasNotifications = notifications,
            grantedSafTreesCount = safCount,
            androidApiLevel = api,
        )
    }

    fun runtimeMediaPermissionsToRequest(): Array<String> = when {
        // Asking for VISUAL_USER_SELECTED too adds the "Select photos and videos" choice.
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.READ_MEDIA_AUDIO,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
        )
        else -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        )
    }

    /**
     * Media permissions to offer when the person came back from the All files access screen without
     * granting it, so the media categories still work; null when nothing is left to ask for.
     */
    fun mediaPermissionsIfAllFilesDeclined(): Array<String>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val state = refresh()
        if (state.hasAllFilesAccess) return null
        if (state.hasMediaImages && state.hasMediaVideo && state.hasMediaAudio) return null
        return runtimeMediaPermissionsToRequest()
    }

    fun buildAllFilesAccessIntent(): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val appIntent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.fromParts("package", context.packageName, null),
        )
        if (appIntent.resolveActivity(context.packageManager) != null) return appIntent
        val fallback = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        return fallback.takeIf { it.resolveActivity(context.packageManager) != null }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}
