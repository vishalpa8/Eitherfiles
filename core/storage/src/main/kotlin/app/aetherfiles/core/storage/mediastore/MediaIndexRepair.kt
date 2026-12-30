package app.aetherfiles.core.storage.mediastore

import android.content.Context
import androidx.core.content.edit
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.delay
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One full rescan of every local volume, for files that versions before [MediaIndexSync] moved,
 * copied or deleted without telling MediaStore (photos missing from Gallery, deleted ones still
 * listed). Runs once per install; [MediaIndexSync] keeps the index current after that.
 */
@Singleton
class MediaIndexRepair @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rootDiscoverer: LocalRootDiscoverer,
    private val scanner: MediaScanRequester,
) {
    suspend fun runOnce() {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DONE, false)) return
        // Leaves launch and the first listing alone; the scan itself runs in the media provider.
        delay(STARTUP_DELAY_MS)
        val roots = rootDiscoverer.discoverRoots().map { it.directory.path }.filter { File(it).isDirectory }
        if (roots.isEmpty()) return
        scanner.rescanFolders(roots)
        prefs.edit { putBoolean(KEY_DONE, true) }
    }

    private companion object {
        const val PREFS = "media_index"
        const val KEY_DONE = "full_repair_v1_done"
        const val STARTUP_DELAY_MS = 15_000L
    }
}
