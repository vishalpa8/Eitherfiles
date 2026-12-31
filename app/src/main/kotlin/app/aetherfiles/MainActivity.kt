package app.aetherfiles

import android.content.Intent
import android.os.BatteryManager
import android.os.Bundle
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.material3.windowsizeclass.calculateWindowSizeClass
import androidx.lifecycle.lifecycleScope
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.model.AppUpdateManager
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.permissions.PermissionCoordinator
import app.aetherfiles.feature.applock.AppLockService
import app.aetherfiles.feature.applock.AppLockStore
import app.aetherfiles.share.IncomingShareViewModel
import app.aetherfiles.update.UpdatedReceiver
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

    @Inject
    lateinit var appLockStore: AppLockStore

    private val incomingViewModel: IncomingShareViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        UpdatedReceiver.dismiss(this)
        permissionCoordinator.refresh()
        // A full rescan reads every folder; it waits out Battery Saver or a low battery unless there's no index yet.
        fileIndexer.ensureFresh(if (batteryIsLow()) LOW_BATTERY_INDEX_AGE_MS else FileIndexer.DEFAULT_MAX_AGE_MS)
        // Android may refuse to restart App Lock from the background (after Force stop, say); here it always can.
        AppLockService.sync(this, appLockStore)
    }

    @OptIn(ExperimentalMaterial3WindowSizeClassApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            appUpdateManager.checkForUpdate(silent = true)
            incomingViewModel.handle(intent)
        }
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
                    onCloseApp = ::finish,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingViewModel.handle(intent)
    }

    private fun openFileExternally(entry: FileEntry) {
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                storageRegistry.resolveShareableUri(entry.reference)
            }
            if (uri == null) {
                Toast.makeText(this@MainActivity, "Unable to resolve file URI for ${entry.name}.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, entry.mimeType ?: "*/*")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching {
                startActivity(Intent.createChooser(intent, "Open ${entry.name}"))
            }.onSuccess {
                storageRegistry.recordRecentAccess(entry)
            }.onFailure {
                Toast.makeText(this@MainActivity, "No app available to open ${entry.name}.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun batteryIsLow(): Boolean {
        if (getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return true
        val battery = getSystemService(BatteryManager::class.java) ?: return false
        return !battery.isCharging && battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) in 1..LOW_BATTERY_PERCENT
    }

    private companion object {
        const val LOW_BATTERY_PERCENT = 20
        const val LOW_BATTERY_INDEX_AGE_MS = 3L * 24 * 60 * 60 * 1000
    }
}
