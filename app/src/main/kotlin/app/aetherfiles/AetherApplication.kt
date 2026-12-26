package app.aetherfiles

import android.app.Application
import android.os.Build
import android.util.Log
import app.aetherfiles.core.operations.BackgroundWorkKeeper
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

    @Inject
    lateinit var backgroundWorkKeeper: BackgroundWorkKeeper

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
        backgroundWorkKeeper.start()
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
                // Traces can name the user's files. The external app folder is private only from Android 11.
                val dir = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) getExternalFilesDir(null) ?: filesDir else filesDir
                File(dir, "last-crash.txt").writeText(
                    "${Date()} on ${thread.name}\n${Log.getStackTraceString(error)}",
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
