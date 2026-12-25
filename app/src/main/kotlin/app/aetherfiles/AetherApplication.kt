package app.aetherfiles

import android.app.Application
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.TrashCleanupWorker
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class AetherApplication : Application() {

    @Inject
    lateinit var operationEngine: FileOperationEngine

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        // Inspect Room journal for any operations interrupted by process death or reboot.
        appScope.launch {
            runCatching { operationEngine.recoverInterruptedOperations() }
        }
        // Schedule daily Recycle Bin retention enforcement.
        runCatching { TrashCleanupWorker.schedulePeriodic(this) }
    }
}
