package app.aetherfiles.core.operations.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.operations.ChecksumCalculator
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.OperationJournalStore
import app.aetherfiles.core.operations.ProviderLookup
import app.aetherfiles.core.operations.RecycleBinManager
import app.aetherfiles.core.operations.TrashRootProvider
import app.aetherfiles.core.operations.TrashStore
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalRootInfo
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.mediastore.AndroidMediaScanRequester
import app.aetherfiles.core.storage.mediastore.MediaIndexSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs real operations on real shared storage and checks what Android's media index (what Gallery
 * shows) sees afterwards, plus behaviour that only real storage has (case-insensitive names,
 * 255-byte name limit). Everything happens under /sdcard/AetherAuditTestData and is removed after.
 */
@RunWith(AndroidJUnit4::class)
class DeviceFileOperationsTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var base: File
    private lateinit var provider: LocalStorageProvider
    private lateinit var engine: FileOperationEngine
    private lateinit var trashStore: SimpleTrashStore
    private lateinit var recycleBin: RecycleBinManager

    @Before
    fun setUp() = runBlocking {
        grantStorageAccess()
        val volume = Environment.getExternalStorageDirectory()
        base = File(volume, "AetherAuditTestData/run-${System.currentTimeMillis()}").apply { mkdirs() }
        assertTrue("No write access to $base", base.isDirectory && base.canWrite())

        provider = LocalStorageProvider(
            LocalRootDiscoverer {
                listOf(LocalRootInfo("primary", "Internal", volume.path, volume, isPrimary = true, isRemovable = false))
            },
        )
        val notifier = FileChangeNotifier()
        MediaIndexSync(notifier, AndroidMediaScanRequester(context)).start()
        val lookup = ProviderLookup { id ->
            check(id == LocalStorageProvider.PROVIDER_ID) { "Unknown provider $id" }
            provider
        }
        trashStore = SimpleTrashStore()
        val bin = File(base, RECYCLE_BIN_FOLDER_NAME).apply { mkdirs(); File(this, ".nomedia").createNewFile() }
        recycleBin = RecycleBinManager(
            trashRootProvider = TrashRootProvider { bin },
            trashStore = trashStore,
            providerLookup = lookup,
            retentionDaysProvider = { 30 },
            ioDispatcher = Dispatchers.IO,
            changeNotifier = notifier,
        )
        engine = FileOperationEngine(
            providerLookup = lookup,
            journalStore = InMemoryJournalStore(),
            checksumCalculator = ChecksumCalculator(lookup),
            recycleBinManager = recycleBin,
            bufferBytesProvider = { 256 * 1024 },
            ioDispatcher = Dispatchers.IO,
            changeNotifier = notifier,
        )
        // The sync subscribes asynchronously, as it does at app start.
        delay(500)
    }

    @After
    fun tearDown() = runBlocking {
        base.deleteRecursively()
        AndroidMediaScanRequester(context).rescanFolders(listOf(base.parentFile!!.path))
    }

    @Test
    fun move_photoLeavesOldAlbumAndAppearsInNewOne() = runBlocking {
        val src = dir("Camera")
        val dst = dir("Moved")
        val photo = jpeg(src, "IMG_0001.jpg")
        indexed(photo)

        val result = engine.execute(FileOperation.Move(listOf(entry(photo)), ref(dst), ConflictResolution.KEEP_BOTH))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        awaitMedia("moved photo shows at its new path") { File(dst, "IMG_0001.jpg").path in it && photo.path !in it }
    }

    @Test
    fun moveFolder_everyNestedPhotoFollows() = runBlocking {
        val trip = dir("DCIM-copy/Trip")
        val nested = dir("DCIM-copy/Trip/Day2")
        jpeg(trip, "a.jpg")
        jpeg(nested, "b.jpg")
        indexed(File(trip, "a.jpg"), File(nested, "b.jpg"))
        val dst = dir("Albums")

        val result = engine.execute(FileOperation.Move(listOf(entry(trip)), ref(dst), ConflictResolution.KEEP_BOTH))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        awaitMedia("whole moved tree is indexed at the new place") {
            File(dst, "Trip/a.jpg").path in it && File(dst, "Trip/Day2/b.jpg").path in it &&
                it.none { p -> p.startsWith(trip.path + "/") }
        }
    }

    @Test
    fun copy_addsPhotoToGallery() = runBlocking {
        val photo = jpeg(dir("Src"), "copy.jpg")
        val dst = dir("Dst")

        val result = engine.execute(FileOperation.Copy(listOf(entry(photo)), ref(dst), ConflictResolution.KEEP_BOTH))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        awaitMedia("copy is indexed") { File(dst, "copy.jpg").path in it }
    }

    @Test
    fun rename_updatesGallery() = runBlocking {
        val photo = jpeg(dir("Ren"), "before.jpg")
        indexed(photo)

        val result = engine.execute(FileOperation.Rename(entry(photo), "after.jpg"))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        awaitMedia("renamed photo indexed under new name only") {
            File(photo.parentFile, "after.jpg").path in it && photo.path !in it
        }
    }

    @Test
    fun delete_removesPhotoFromGallery() = runBlocking {
        val photo = jpeg(dir("Del"), "gone.jpg")
        indexed(photo)

        val result = engine.execute(FileOperation.Delete(listOf(entry(photo))))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        awaitMedia("deleted photo no longer indexed") { photo.path !in it }
    }

    @Test
    fun trashAndRestore_photoLeavesAndReturnsToGallery() = runBlocking {
        val photo = jpeg(dir("Bin"), "keep.jpg")
        indexed(photo)

        val trashed = engine.execute(FileOperation.Trash(listOf(entry(photo))))
        assertEquals(trashed.message, OperationStatus.COMPLETED, trashed.status)
        awaitMedia("trashed photo hidden from Gallery") { paths -> paths.none { it.endsWith("/keep.jpg") } }

        recycleBin.restore(trashStore.getAll().single()).getOrThrow()
        awaitMedia("restored photo back in Gallery") { photo.path in it }
    }

    @Test
    fun copyIntoFolderWithSameNameDifferentCase_keepBothNeverOverwrites() = runBlocking {
        val dst = dir("CaseDst")
        val existing = File(dst, "Photo.jpg").apply { writeText("ORIGINAL") }
        val incoming = File(dir("CaseSrc"), "photo.jpg").apply { writeText("INCOMING") }

        val result = engine.execute(FileOperation.Copy(listOf(entry(incoming)), ref(dst), ConflictResolution.KEEP_BOTH))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        assertEquals("existing file must be untouched", "ORIGINAL", existing.readText())
        val contents = dst.listFiles()!!.filter { it.isFile }.map { it.readText() }.sorted()
        assertEquals(listOf("INCOMING", "ORIGINAL"), contents)
    }

    @Test
    fun copyIntoFolderWithSameNameDifferentCase_skipLeavesExistingAlone() = runBlocking {
        val dst = dir("SkipDst")
        val existing = File(dst, "Photo.jpg").apply { writeText("ORIGINAL") }
        val incoming = File(dir("SkipSrc"), "photo.jpg").apply { writeText("INCOMING") }

        engine.execute(FileOperation.Copy(listOf(entry(incoming)), ref(dst), ConflictResolution.SKIP))

        assertEquals("ORIGINAL", existing.readText())
        assertEquals(1, dst.listFiles()!!.count { it.isFile })
    }

    @Test
    fun renameCaseOnly_keepsContent() = runBlocking {
        val file = File(dir("CaseRen"), "photo.jpg").apply { writeText("DATA") }

        val result = engine.execute(FileOperation.Rename(entry(file), "PHOTO.jpg"))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        val files = file.parentFile!!.listFiles()!!.filter { it.isFile }
        assertEquals(listOf("PHOTO.jpg"), files.map { it.name })
        assertEquals("DATA", files.single().readText())
    }

    @Test
    fun keepBothOnNameNearByteLimit_producesValidName() = runBlocking {
        // 83 Devanagari letters are 249 bytes; with ".jpg" the name is 253 of the 255 allowed bytes.
        val name = "क".repeat(83) + ".jpg"
        val folder = dir("LongName")
        val file = File(folder, name).apply { writeText("ONE") }

        val result = engine.execute(FileOperation.Copy(listOf(entry(file)), ref(folder), ConflictResolution.KEEP_BOTH))

        assertEquals(result.message, OperationStatus.COMPLETED, result.status)
        val names = folder.listFiles()!!.filter { it.isFile && !it.name.startsWith(".") }.map { it.name }
        assertEquals(2, names.size)
        assertTrue(names.all { it.toByteArray().size <= 255 })
        assertEquals("ONE", file.readText())
    }

    private fun dir(relative: String) = File(base, relative).apply { mkdirs() }

    private fun ref(file: File) = StorageReference(LocalStorageProvider.PROVIDER_ID, file.path, file.path)

    private suspend fun entry(file: File): FileEntry = provider.stat(ref(file)).getOrThrow().entry

    private fun jpeg(folder: File, name: String): File {
        val file = File(folder, name)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(200, 80, 40)) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return file
    }

    /** Puts files into the media index first, as photos taken by the camera already are. */
    private suspend fun indexed(vararg files: File) {
        AndroidMediaScanRequester(context).rescanFolders(listOf(base.path))
        awaitMedia("test photos indexed before the operation") { paths -> files.all { it.path in paths } }
    }

    private suspend fun awaitMedia(what: String, timeoutMs: Long = 20_000, condition: (Set<String>) -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last = emptySet<String>()
        while (System.currentTimeMillis() < deadline) {
            last = indexedPaths()
            if (condition(last)) return
            delay(250)
        }
        throw AssertionError("Timed out waiting until $what. Indexed under ${base.name}: $last")
    }

    @Suppress("DEPRECATION")
    private fun indexedPaths(): Set<String> {
        val out = HashSet<String>()
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"),
            arrayOf(MediaStore.MediaColumns.DATA),
            "${MediaStore.MediaColumns.DATA} LIKE ?",
            arrayOf("${base.path}/%"),
            null,
        )?.use { c -> while (c.moveToNext()) c.getString(0)?.let(out::add) }
        return out
    }

    private fun grantStorageAccess() {
        val pkg = context.packageName
        val commands = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            listOf("appops set --uid $pkg MANAGE_EXTERNAL_STORAGE allow")
        } else {
            listOf("pm grant $pkg android.permission.READ_EXTERNAL_STORAGE", "pm grant $pkg android.permission.WRITE_EXTERNAL_STORAGE")
        }
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        commands.forEach { cmd ->
            ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(cmd)).use { it.readBytes() }
        }
    }

    private class InMemoryJournalStore : OperationJournalStore {
        private val records = MutableStateFlow<List<OperationJournalRecord>>(emptyList())
        private val items = mutableListOf<OperationItemRecord>()

        override fun observeRecent(limit: Int): Flow<List<OperationJournalRecord>> = records
        override suspend fun getRecord(id: String) = records.value.firstOrNull { it.id == id }
        override suspend fun getInFlightRecords() =
            records.value.filter { it.status == OperationStatus.RUNNING || it.status == OperationStatus.QUEUED }

        override suspend fun upsertRecord(record: OperationJournalRecord) {
            records.value = listOf(record) + records.value.filterNot { it.id == record.id }
        }

        override suspend fun updateProgress(
            operationId: String,
            status: OperationStatus,
            completedItems: Int,
            totalItems: Int,
            completedBytes: Long,
            totalBytes: Long,
            errorMessage: String?,
            recoveryMessage: String?,
            updatedAtEpochMs: Long,
        ) {
            records.value = records.value.map { rec ->
                if (rec.id != operationId) rec else rec.copy(
                    status = status,
                    completedItems = completedItems,
                    totalItems = totalItems,
                    completedBytes = completedBytes,
                    totalBytes = totalBytes,
                    errorMessage = errorMessage,
                    recoveryMessage = recoveryMessage,
                    updatedAtEpochMs = updatedAtEpochMs,
                )
            }
        }

        override suspend fun upsertItem(item: OperationItemRecord): Long = synchronized(items) {
            items.removeIf { it.operationId == item.operationId && it.sourceReference == item.sourceReference }
            items.add(item)
            items.size.toLong()
        }

        override suspend fun getItemsForOperation(operationId: String) =
            synchronized(items) { items.filter { it.operationId == operationId } }

        override suspend fun findItemBySource(operationId: String, source: StorageReference) =
            synchronized(items) { items.firstOrNull { it.operationId == operationId && it.sourceReference == source } }

        override suspend fun deleteRecord(operationId: String) {
            records.value = records.value.filterNot { it.id == operationId }
            synchronized(items) { items.removeIf { it.operationId == operationId } }
        }

        override suspend fun clearFinishedHistory() = Unit
        override suspend fun pruneFinishedHistory(olderThanEpochMs: Long) = Unit
    }

    private class SimpleTrashStore : TrashStore {
        private val state = MutableStateFlow<List<TrashItem>>(emptyList())
        override fun observeAll(): Flow<List<TrashItem>> = state
        override fun observeCount(): Flow<Int> = state.map { it.size }
        override suspend fun getAll(): List<TrashItem> = state.value
        override suspend fun getById(id: String): TrashItem? = state.value.firstOrNull { it.id == id }
        override suspend fun getExpired(nowEpochMs: Long): List<TrashItem> = emptyList()
        override suspend fun upsert(item: TrashItem) { state.value = listOf(item) + state.value.filterNot { it.id == item.id } }
        override suspend fun deleteById(id: String) { state.value = state.value.filterNot { it.id == id } }
        override suspend fun deleteAll() { state.value = emptyList() }
    }
}
