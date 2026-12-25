package app.aetherfiles

import android.app.Application
import android.util.Log
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.TrashCleanupWorker
import app.aetherfiles.core.pdf.PdfEngine
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.util.Date
import javax.inject.Inject

@HiltAndroidApp
class AetherApplication : Application() {

    @Inject
    lateinit var operationEngine: FileOperationEngine

    @Inject
    lateinit var pdfEngine: PdfEngine

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
        // Inspect Room journal for any operations interrupted by process death or reboot.
        appScope.launch {
            runCatching { operationEngine.recoverInterruptedOperations() }
        }
        // Decrypted PDF copies outlive the viewer if the process is killed; never leave plaintext behind.
        appScope.launch { runCatching { pdfEngine.clearViewCache() } }
        // Schedule daily Recycle Bin retention enforcement.
        runCatching { TrashCleanupWorker.schedulePeriodic(this) }
    }

    /** Keeps the last crash's stack trace in the app's external files folder for diagnosis. */
    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val dir = getExternalFilesDir(null) ?: filesDir
                File(dir, "last-crash.txt").writeText(
                    "${Date()} on ${thread.name}\n${Log.getStackTraceString(error)}",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
