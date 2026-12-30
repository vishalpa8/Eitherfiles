package app.aetherfiles

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Build
import android.util.Log
import app.aetherfiles.core.designsystem.components.trimThumbnailCache
import app.aetherfiles.core.operations.BackgroundWorkKeeper
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.TrashCleanupWorker
import app.aetherfiles.core.pdf.PdfEngine
import app.aetherfiles.core.storage.mediastore.MediaIndexRepair
import app.aetherfiles.core.storage.mediastore.MediaIndexSync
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

    @Inject
    lateinit var mediaIndexSync: MediaIndexSync

    @Inject
    lateinit var mediaIndexRepair: MediaIndexRepair

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        installCrashRecorder()
        backgroundWorkKeeper.start()
        // Started before any operation can run so Gallery sees every move, copy and delete.
        mediaIndexSync.start()
        appScope.launch { runCatching { mediaIndexRepair.runOnce() } }
        // Inspect Room journal for any operations interrupted by process death or reboot.
        appScope.launch {
            runCatching { operationEngine.recoverInterruptedOperations() }
        }
        // Decrypted PDF copies outlive the viewer if the process is killed; never leave plaintext behind.
        appScope.launch { runCatching { pdfEngine.clearViewCache() } }
        // Schedule daily Recycle Bin retention enforcement.
        runCatching { TrashCleanupWorker.schedulePeriodic(this) }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            trimThumbnailCache(evictAll = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        }
    }

    private val crashLock = Any()

    /** Keeps the last crash's stack trace in private internal storage for diagnosis. */
    private fun installCrashRecorder() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                synchronized(crashLock) {
                    // Always store in private internal filesDir; external files dir is readable over USB MTP
                    // and by any app holding MANAGE_EXTERNAL_STORAGE.
                    File(filesDir, "last-crash.txt").writeText(
                        "${Date()} on ${thread.name}\n${Log.getStackTraceString(error)}",
                    )
                }
            }
            previous?.uncaughtException(thread, error)
        }
    }
}
