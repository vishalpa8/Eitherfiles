package app.aetherfiles.core.operations

import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalRootInfo
import app.aetherfiles.core.storage.local.LocalStorageProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class RecycleBinManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var workRoot: File
    private lateinit var trashRoot: File
    private lateinit var localProvider: LocalStorageProvider
    private lateinit var trashStore: InMemoryTrashStore
    private lateinit var journal: TestJournalStore
    private lateinit var manager: RecycleBinManager
    private lateinit var workRef: StorageReference

    @Before
    fun setUp() {
        workRoot = tempFolder.newFolder("work")
        trashRoot = tempFolder.newFolder("trash")
        localProvider = LocalStorageProvider(
            LocalRootDiscoverer {
                listOf(LocalRootInfo("work", "Work", workRoot.absolutePath, workRoot, isPrimary = true, isRemovable = false))
            },
        )
        trashStore = InMemoryTrashStore()
        journal = TestJournalStore()
        manager = RecycleBinManager(
            trashRootProvider = TrashRootProvider { trashRoot },
            trashStore = trashStore,
            providerLookup = ProviderLookup { localProvider },
            retentionDaysProvider = { 30 },
            ioDispatcher = Dispatchers.IO,
        )
        workRef = StorageReference(LocalStorageProvider.PROVIDER_ID, workRoot.absolutePath, workRoot.absolutePath)
    }

    @Test
    fun moveToTrashAndRestore_recreatesMissingParentAndRefusesDuplicate() = runTest {
        val docs = File(workRoot, "Docs").apply { mkdirs() }
        val file = File(docs, "contract.txt").apply { writeText("v1-important") }
        val entry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, file.absolutePath, file.absolutePath),
        ).getOrThrow().entry

        val trashResult = manager.moveToTrash(listOf(entry))
        assertEquals(OperationStatus.COMPLETED, trashResult.status)
        assertFalse(file.exists())
        assertEquals(1, trashStore.getAll().size)

        // Delete original parent directory AND recreate a colliding file to test safe restore
        assertTrue(docs.delete())
        docs.mkdirs()
        File(docs, "contract.txt").writeText("v2-newer")

        val trashedItem = trashStore.getAll().first()
        val refused = manager.restore(trashedItem).exceptionOrNull()
        assertTrue(refused is RestoreConflictException)
        assertEquals(listOf("contract.txt"), docs.list()!!.toList())
        assertEquals("v2-newer", File(docs, "contract.txt").readText())
        assertEquals(listOf(trashedItem.id), trashStore.getAll().map { it.id })
        assertTrue(manager.progress.value.isEmpty())
    }

    @Test
    fun restoreWithReplace_movesExistingToTrashAndRestoresUnderOriginalName() = runTest {
        val file = File(workRoot, "notes.txt").apply { writeText("old-version") }
        val entry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, file.absolutePath, file.absolutePath),
        ).getOrThrow().entry
        manager.moveToTrash(listOf(entry))
        val trashed = trashStore.getAll().single()
        File(workRoot, "notes.txt").writeText("new-version")

        val restored = manager.restore(trashed, replaceExisting = true).getOrThrow()

        assertEquals(File(workRoot, "notes.txt").absolutePath, restored.id)
        assertEquals("old-version", File(workRoot, "notes.txt").readText())
        assertEquals(listOf("notes.txt"), workRoot.list()!!.toList())
        val binNow = trashStore.getAll().single()
        assertEquals("notes.txt", binNow.originalName)
        assertEquals("new-version", File(binNow.trashedLocalPath).readText())
        assertTrue(manager.progress.value.isEmpty())
    }

    @Test
    fun restoreToAlternativeLocation_restoresRecursiveDirectoryTree() = runTest {
        val altDest = File(workRoot, "AltRestore").apply { mkdirs() }
        val srcFolder = File(workRoot, "Album").apply { mkdirs() }
        File(srcFolder, "photo.jpg").writeText("jpeg-bytes")
        val entry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, srcFolder.absolutePath, srcFolder.absolutePath),
        ).getOrThrow().entry

        manager.moveToTrash(listOf(entry))
        assertFalse(srcFolder.exists())

        val altRef = StorageReference(LocalStorageProvider.PROVIDER_ID, altDest.absolutePath, altDest.absolutePath)
        val restored = manager.restore(trashStore.getAll().first(), alternativeDestination = altRef).getOrThrow()
        assertTrue(File(restored.id, "photo.jpg").exists())
        assertEquals("jpeg-bytes", File(restored.id, "photo.jpg").readText())
    }

    @Test
    fun purgeExpiredAndEmptyTrash_removeOnlyExpiredOrAllItems() = runTest {
        val f1 = File(workRoot, "old.txt").apply { writeText("old") }
        val f2 = File(workRoot, "fresh.txt").apply { writeText("fresh") }
        val e1 = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, f1.absolutePath)).getOrThrow().entry
        val e2 = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, f2.absolutePath)).getOrThrow().entry

        manager.moveToTrash(listOf(e1, e2))
        val items = trashStore.getAll()
        assertEquals(2, items.size)

        // Force first item to be expired
        val expired = items.first { it.originalName == "old.txt" }.copy(expiresAtEpochMs = 1_000L)
        trashStore.upsert(expired)

        val purged = manager.purgeExpired(nowEpochMs = 2_000L)
        assertEquals(1, purged)
        assertEquals(listOf("fresh.txt"), trashStore.getAll().map { it.originalName })

        val emptied = manager.emptyTrash()
        assertEquals(1, emptied)
        assertTrue(trashStore.getAll().isEmpty())
    }

    @Test
    fun permanentlyDelete_removesEntryAndWholeTreeAndLeavesNothingInBin() = runTest {
        val folder = File(workRoot, "Heavy").apply { mkdirs() }
        repeat(3) { d ->
            val sub = File(folder, "d$d").apply { mkdirs() }
            repeat(150) { f -> File(sub, "f$f.bin").writeBytes(ByteArray(1_000)) }
        }
        val entry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, folder.absolutePath, folder.absolutePath),
        ).getOrThrow().entry
        manager.moveToTrash(listOf(entry))
        val binned = trashStore.getAll().single()
        assertEquals(450_000L, binned.sizeBytes)

        manager.permanentlyDelete(binned).getOrThrow()

        assertTrue(trashStore.getAll().isEmpty())
        assertTrue(trashRoot.listFiles().orEmpty().isEmpty())
        assertFalse(folder.exists())
        assertTrue(manager.progress.value.isEmpty())
    }

    @Test
    fun moveToTrash_recordsTheEntryBeforeTheFileLeavesItsFolder() = runTest {
        val file = File(workRoot, "draft.txt").apply { writeText("draft") }
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, file.absolutePath)).getOrThrow().entry
        var sourceExistedAtFirstRecord: Boolean? = null
        trashStore.onUpsert = { if (sourceExistedAtFirstRecord == null) sourceExistedAtFirstRecord = file.exists() }

        val result = manager.moveToTrash(listOf(entry))

        assertEquals(OperationStatus.COMPLETED, result.status)
        assertEquals(true, sourceExistedAtFirstRecord)
        assertFalse(file.exists())
        assertEquals("draft", File(trashStore.getAll().single().trashedLocalPath).readText())
    }

    @Test
    fun foreignFolder_keepsTheBinCopyWhenPartOfTheOriginalCannotBeRemoved() = runTest {
        val folder = File(workRoot, "Shared").apply { mkdirs() }
        File(folder, "a.txt").writeText("a")
        File(folder, "locked.txt").writeText("locked")
        val foreign = ForeignProvider(localProvider, undeletable = setOf("locked.txt"))
        val manager = managerWith(foreign)
        val entry = foreign.stat(StorageReference(foreign.providerId, folder.absolutePath)).getOrThrow().entry

        val result = manager.moveToTrash(listOf(entry))

        assertEquals(OperationStatus.PARTIAL_FAILURE, result.status)
        val binned = trashStore.getAll().single()
        assertEquals("a", File(binned.trashedLocalPath, "a.txt").readText())
        assertEquals("locked", File(binned.trashedLocalPath, "locked.txt").readText())
        assertFalse(File(folder, "a.txt").exists())
        assertEquals("locked", File(folder, "locked.txt").readText())
    }

    @Test
    fun foreignFile_thatCannotBeRemovedIsLeftAloneAndNotBinned() = runTest {
        val file = File(workRoot, "locked.txt").apply { writeText("locked") }
        val foreign = ForeignProvider(localProvider, undeletable = setOf("locked.txt"))
        val manager = managerWith(foreign)
        val entry = foreign.stat(StorageReference(foreign.providerId, file.absolutePath)).getOrThrow().entry

        val result = manager.moveToTrash(listOf(entry))

        assertEquals(OperationStatus.FAILED, result.status)
        assertTrue(trashStore.getAll().isEmpty())
        assertEquals("locked", file.readText())
        assertTrue(trashRoot.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun foreignFolder_withAnUnsafeChildNameIsRefusedWithoutWritingOutsideTheBin() = runTest {
        val folder = File(workRoot, "Odd").apply { mkdirs() }
        File(folder, "fine.txt").writeText("fine")
        val foreign = ForeignProvider(localProvider, extraChildName = "../escape.txt")
        val manager = managerWith(foreign)
        val entry = foreign.stat(StorageReference(foreign.providerId, folder.absolutePath)).getOrThrow().entry

        val result = manager.moveToTrash(listOf(entry))

        assertEquals(OperationStatus.FAILED, result.status)
        assertEquals("fine", File(folder, "fine.txt").readText())
        assertTrue(trashStore.getAll().isEmpty())
        assertFalse(File(trashRoot, "escape.txt").exists())
        assertTrue(trashRoot.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun foreignFolder_withTwoChildrenOfTheSameNameStopsBeforeAnythingIsLost() = runTest {
        val folder = File(workRoot, "Twins").apply { mkdirs() }
        File(folder, "a.txt").writeText("a")
        File(folder, "b.txt").writeText("b")
        val foreign = ForeignProvider(localProvider, extraChildName = "b.txt")
        val manager = managerWith(foreign)
        val entry = foreign.stat(StorageReference(foreign.providerId, folder.absolutePath)).getOrThrow().entry

        val result = manager.moveToTrash(listOf(entry))

        assertEquals(OperationStatus.FAILED, result.status)
        assertTrue(result.message.orEmpty().contains("same name"))
        assertEquals("a", File(folder, "a.txt").readText())
        assertEquals("b", File(folder, "b.txt").readText())
        assertTrue(trashStore.getAll().isEmpty())
        assertTrue(trashRoot.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun restore_keepsTheEntryWhenTheDriveHoldingItIsDisconnected() = runTest {
        val file = File(workRoot, "card.txt").apply { writeText("on the card") }
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, file.absolutePath)).getOrThrow().entry
        manager.moveToTrash(listOf(entry))
        val binned = trashStore.getAll().single()
        assertTrue(trashRoot.deleteRecursively())

        val failed = manager.restore(binned).exceptionOrNull()

        assertTrue(failed?.message.orEmpty().contains("isn't connected"))
        assertEquals(listOf(binned.id), trashStore.getAll().map { it.id })
    }

    private fun managerWith(foreign: ForeignProvider) = RecycleBinManager(
        trashRootProvider = TrashRootProvider { trashRoot },
        trashStore = trashStore,
        providerLookup = ProviderLookup { id -> if (id == foreign.providerId) foreign else localProvider },
        retentionDaysProvider = { 30 },
        ioDispatcher = Dispatchers.IO,
    )

    /** Local files seen through a document-style provider, so the bin has to copy them in. */
    private class ForeignProvider(
        private val local: LocalStorageProvider,
        private val undeletable: Set<String> = emptySet(),
        private val extraChildName: String? = null,
    ) : StorageProvider by local {
        override val providerId: String = "foreign"

        private fun StorageReference.asLocal() = copy(providerId = LocalStorageProvider.PROVIDER_ID)
        private fun FileEntry.asForeign() = copy(
            reference = reference.copy(providerId = "foreign"),
            parentReference = parentReference?.copy(providerId = "foreign"),
        )

        override suspend fun listChildren(directory: StorageReference, showHidden: Boolean): Result<List<FileEntry>> =
            local.listChildren(directory.asLocal(), showHidden).map { list ->
                val children = list.map { it.asForeign() }
                val extra = extraChildName?.let { name -> children.first().copy(name = name) }
                children + listOfNotNull(extra)
            }
        override suspend fun stat(reference: StorageReference) =
            local.stat(reference.asLocal()).map { it.copy(entry = it.entry.asForeign()) }
        override suspend fun exists(reference: StorageReference) = local.exists(reference.asLocal())
        override suspend fun openInputStream(reference: StorageReference) = local.openInputStream(reference.asLocal())
        override suspend fun delete(reference: StorageReference): Result<Unit> =
            if (File(reference.id).name in undeletable) Result.failure(IOException("Protected"))
            else local.delete(reference.asLocal())
        override suspend fun deleteEmptyDirectory(reference: StorageReference) = local.deleteEmptyDirectory(reference.asLocal())
    }

    private class InMemoryTrashStore : TrashStore {
        var onUpsert: () -> Unit = {}
        private val state = MutableStateFlow<List<TrashItem>>(emptyList())

        override fun observeAll(): Flow<List<TrashItem>> = state
        override fun observeCount(): Flow<Int> = state.map { it.size }
        override suspend fun getAll(): List<TrashItem> = state.value
        override suspend fun getById(id: String): TrashItem? = state.value.firstOrNull { it.id == id }
        override suspend fun getExpired(nowEpochMs: Long): List<TrashItem> =
            state.value.filter { it.expiresAtEpochMs <= nowEpochMs }

        override suspend fun upsert(item: TrashItem) {
            onUpsert()
            state.value = listOf(item) + state.value.filterNot { it.id == item.id }
        }

        override suspend fun deleteById(id: String) {
            state.value = state.value.filterNot { it.id == id }
        }

        override suspend fun deleteAll() {
            state.value = emptyList()
        }
    }

    private class TestJournalStore : OperationJournalStore {
        val records = MutableStateFlow<List<OperationJournalRecord>>(emptyList())
        val items = mutableListOf<OperationItemRecord>()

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
            records.value = records.value.map {
                if (it.id == operationId) {
                    it.copy(
                        status = status,
                        completedItems = completedItems,
                        totalItems = totalItems,
                        completedBytes = completedBytes,
                        totalBytes = totalBytes,
                        errorMessage = errorMessage,
                        recoveryMessage = recoveryMessage,
                        updatedAtEpochMs = updatedAtEpochMs,
                    )
                } else it
            }
        }

        override suspend fun upsertItem(item: OperationItemRecord): Long {
            items.removeIf { it.operationId == item.operationId && it.sourceReference == item.sourceReference }
            items.add(item)
            return items.size.toLong()
        }

        override suspend fun getItemsForOperation(operationId: String) = items.filter { it.operationId == operationId }
        override suspend fun findItemBySource(operationId: String, source: StorageReference) =
            items.firstOrNull { it.operationId == operationId && it.sourceReference == source }

        override suspend fun deleteRecord(operationId: String) {
            records.value = records.value.filterNot { it.id == operationId }
            items.removeIf { it.operationId == operationId }
        }

        override suspend fun clearFinishedHistory() {
            records.value = emptyList()
        }

        override suspend fun pruneFinishedHistory(olderThanEpochMs: Long) = Unit
    }
}
