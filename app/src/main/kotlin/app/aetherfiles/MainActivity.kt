package app.aetherfiles

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
