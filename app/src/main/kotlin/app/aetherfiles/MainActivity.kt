package app.aetherfiles

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.model.AppUpdateManager
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import app.aetherfiles.update.UpdatedReceiver
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var storageRegistry: StorageRegistry

    @Inject
    lateinit var permissionCoordinator: PermissionCoordinator

    @Inject
    lateinit var fileIndexer: FileIndexer

    @Inject
    lateinit var appUpdateManager: AppUpdateManager

    override fun onResume() {
        super.onResume()
        UpdatedReceiver.dismiss(this)
        permissionCoordinator.refresh()
        fileIndexer.ensureFresh()
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            permissionCoordinator.refresh()
        }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) requestNotificationPermissionIfNeeded()
        appUpdateManager.checkForUpdate(silent = true)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(
                scrim = android.graphics.Color.TRANSPARENT,
                darkScrim = android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.light(
                scrim = android.graphics.Color.TRANSPARENT,
                darkScrim = android.graphics.Color.TRANSPARENT,
            ),
        )

        setContent {
            val windowSizeClass = calculateWindowSizeClass(this)
            val isWideScreen = windowSizeClass.widthSizeClass == WindowWidthSizeClass.Expanded

            AetherTheme {
                AetherAppRoot(
                    isWideScreen = isWideScreen,
                    appVersionName = BuildConfig.VERSION_NAME,
                    onOpenFileExternal = ::openFileExternally,
                )
            }
        }
    }

    /** Transfer progress lives in a notification, which Android 13+ hides until this is granted. */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun openFileExternally(entry: FileEntry) {
        val uri = storageRegistry.resolveShareableUri(entry.reference)
        if (uri == null) {
            Toast.makeText(this, "Unable to resolve file URI for ${entry.name}.", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, entry.mimeType ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(intent, "Open ${entry.name}"))
        }.onSuccess {
            lifecycleScope.launch { storageRegistry.recordRecentAccess(entry) }
        }.onFailure {
            Toast.makeText(this, "No app available to open ${entry.name}.", Toast.LENGTH_SHORT).show()
        }
    }
}
