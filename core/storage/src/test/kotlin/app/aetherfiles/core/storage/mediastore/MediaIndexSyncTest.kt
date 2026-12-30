package app.aetherfiles.core.storage.mediastore

import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.mediastore.MediaIndexSync.Companion.foldersToScan
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MediaIndexSyncTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val existing = setOf(
        "/storage/emulated/0",
        "/storage/emulated/0/DCIM",
        "/storage/emulated/0/DCIM/Camera",
        "/storage/emulated/0/Pictures",
        "/storage/emulated/0/Download",
    )
    private val isDirectory: (String) -> Boolean = { it in existing }

    @Test
    fun nestedFoldersCollapseIntoTheirAncestor() {
        val folders = foldersToScan(
            listOf("/storage/emulated/0/DCIM/Camera", "/storage/emulated/0/DCIM", "/storage/emulated/0/Pictures"),
            isDirectory,
        )
        assertEquals(listOf("/storage/emulated/0/DCIM", "/storage/emulated/0/Pictures"), folders)
    }

    @Test
    fun siblingWithSharedPrefixIsNotTreatedAsNested() {
        val dirs = existing + "/storage/emulated/0/DCIM2"
        val folders = foldersToScan(listOf("/storage/emulated/0/DCIM", "/storage/emulated/0/DCIM2"), { it in dirs })
        assertEquals(listOf("/storage/emulated/0/DCIM", "/storage/emulated/0/DCIM2"), folders)
    }

    @Test
    fun goneFolderFallsBackToNearestExistingAncestor() {
        val folders = foldersToScan(listOf("/storage/emulated/0/DCIM/Old/Trip"), isDirectory)
        assertEquals(listOf("/storage/emulated/0/DCIM"), folders)
    }

    @Test
    fun recycleBinFoldersAreSkipped() {
        val folders = foldersToScan(listOf("/storage/emulated/0/.AetherTrash/abc", "/storage/emulated/0/Download/"), isDirectory)
        assertEquals(listOf("/storage/emulated/0/Download"), folders)
    }

    @Test
    fun neverClimbsAboveAStorageVolume() {
        assertEquals(emptyList<String>(), foldersToScan(listOf("/storage/1234-ABCD/DCIM"), isDirectory))
        assertEquals(emptyList<String>(), foldersToScan(listOf("/storage/emulated/10/DCIM"), isDirectory))
    }

    @Test
    fun localChangesReachTheScannerAndOtherProvidersDoNot() = runBlocking {
        assumeTrue("Device paths are '/'-separated", File.separatorChar == '/')
        val folder = tempFolder.newFolder("DCIM").path
        val notifier = FileChangeNotifier()
        val scanned = CompletableDeferred<List<String>>()
        MediaIndexSync(notifier) { folders -> scanned.complete(folders) }.start()

        val change = listOf(
            StorageReference("saf", "content://tree/x", "x"),
            StorageReference(LocalStorageProvider.PROVIDER_ID, folder, "DCIM"),
        )
        // The collector subscribes asynchronously; keep reporting until it is listening.
        val reporter = launch { while (true) { notifier.notifyChanged(change); delay(20) } }
        val folders = withTimeout(5_000) { scanned.await() }
        reporter.cancel()
        assertEquals(listOf(folder), folders)
    }
}
