package app.aetherfiles.core.operations

import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.OperationType
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageProviderType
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

class FileOperationEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootDir: File
    private lateinit var trashDir: File
    private lateinit var localProvider: LocalStorageProvider
    private lateinit var journal: InMemoryJournalStore
    private lateinit var failingWriteProvider: FailingWriteStorageProvider
    private lateinit var corruptingProvider: CorruptingDestinationProvider
    private lateinit var engine: FileOperationEngine
    private lateinit var rootRef: StorageReference

    @Before
    fun setUp() {
        rootDir = tempFolder.newFolder("engine_root")
        trashDir = tempFolder.newFolder("engine_trash")
        localProvider = LocalStorageProvider(
            LocalRootDiscoverer {
                listOf(LocalRootInfo("root", "Root", rootDir.absolutePath, rootDir, isPrimary = true, isRemovable = false))
            },
        )
        journal = InMemoryJournalStore()
        failingWriteProvider = FailingWriteStorageProvider()
        corruptingProvider = CorruptingDestinationProvider()
        val lookup = ProviderLookup { id ->
            when (id) {
                LocalStorageProvider.PROVIDER_ID -> localProvider
                failingWriteProvider.providerId -> failingWriteProvider
                corruptingProvider.providerId -> corruptingProvider
                else -> error("Unknown provider $id")
            }
        }
        val checksumCalc = ChecksumCalculator(lookup)
        val trashStore = SimpleTrashStore()
        val recycleBin = RecycleBinManager(
            trashRootProvider = TrashRootProvider { trashDir },
            trashStore = trashStore,
            providerLookup = lookup,
            retentionDaysProvider = { 30 },
            ioDispatcher = Dispatchers.IO,
        )
        engine = FileOperationEngine(
            providerLookup = lookup,
            journalStore = journal,
            checksumCalculator = checksumCalc,
            recycleBinManager = recycleBin,
            bufferBytesProvider = { 64 * 1024 },
            defaultChecksumProvider = { ChecksumAlgorithm.NONE },
            ioDispatcher = Dispatchers.IO,
        )
        rootRef = StorageReference(LocalStorageProvider.PROVIDER_ID, rootDir.absolutePath, rootDir.absolutePath)
    }

    @Test
    fun copyRecursive_preservesNestedDirectoriesAndPayloadIntegrity() = runTest {
        val srcFolder = localProvider.createDirectory(rootRef, "SourceTree").getOrThrow()
        val subFolder = localProvider.createDirectory(srcFolder.reference, "Nested").getOrThrow()
        localProvider.createDirectory(srcFolder.reference, "EmptySub").getOrThrow()
        val destFolder = localProvider.createDirectory(rootRef, "Destination").getOrThrow()

        val payload = ByteArray(300_000) { (it % 251).toByte() }
        val fileOnDisk = File(subFolder.reference.id, "large.bin").apply { writeBytes(payload) }
        assertTrue(fileOnDisk.exists())

        val result = engine.execute(
            FileOperation.Copy(
                sources = listOf(srcFolder),
                destinationDirectory = destFolder.reference,
                defaultConflict = ConflictResolution.REPLACE,
            ),
        )

        assertEquals(OperationStatus.COMPLETED, result.status)
        assertTrue(result.failedItems.isEmpty())

        val copiedFile = File(destFolder.reference.id, "SourceTree/Nested/large.bin")
        val copiedEmpty = File(destFolder.reference.id, "SourceTree/EmptySub")
        assertTrue(copiedFile.exists())
        assertTrue(copiedEmpty.isDirectory)
        assertArrayEquals(payload, copiedFile.readBytes())
        assertFalse(File(destFolder.reference.id, "SourceTree/Nested").list().orEmpty().any { it.startsWith(".aetherpart-") })
        // Completed transfers are not retained in transfer history.
        assertTrue(journal.records.value.isEmpty())
    }

    @Test
    fun copyWithSha256Verification_recordsExactDigestAndRejectsCorruptDestination() = runTest {
        val destFolder = localProvider.createDirectory(rootRef, "VerifiedDest").getOrThrow()
        val srcFile = File(rootDir, "check.txt").apply { writeText("abc") }
        val srcEntry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, srcFile.absolutePath, srcFile.absolutePath),
        ).getOrThrow().entry

        val ok = engine.execute(
            FileOperation.Copy(
                sources = listOf(srcEntry),
                destinationDirectory = destFolder.reference,
                defaultConflict = ConflictResolution.REPLACE,
                checksumAlgorithm = ChecksumAlgorithm.SHA_256,
            ),
        )
        assertEquals(OperationStatus.COMPLETED, ok.status)
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            ok.verifiedChecksums[srcEntry.reference.stableKey],
        )

        // Now move to a corrupting provider with SHA-256 verification: MUST fail AND keep source intact!
        val badMove = engine.execute(
            FileOperation.Move(
                sources = listOf(srcEntry),
                destinationDirectory = StorageReference(corruptingProvider.providerId, "corrupt_dir", "Corrupt"),
                defaultConflict = ConflictResolution.REPLACE,
                checksumAlgorithm = ChecksumAlgorithm.SHA_256,
            ),
        )
        assertEquals(OperationStatus.FAILED, badMove.status)
        assertTrue(badMove.message.orEmpty().contains("checksum mismatch", ignoreCase = true))
        assertTrue(srcFile.exists())
        assertEquals("abc", srcFile.readText())
    }

    @Test
    fun processDeathRecoveryAndByteOffsetResume_completesPartialTempFileCleanly() = runTest {
        val destDir = localProvider.createDirectory(rootRef, "ResumedDest").getOrThrow()
        val payload = ByteArray(200_000) { (it * 13 % 253).toByte() }
        val srcFile = File(rootDir, "video.bin").apply { writeBytes(payload) }
        val srcEntry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, srcFile.absolutePath, srcFile.absolutePath),
        ).getOrThrow().entry

        // Simulate a crashed RUNNING transfer that had already written the first 80,000 bytes to a temp file.
        val tempFile = File(destDir.reference.id, ".aetherpart-crashed-1").apply {
            writeBytes(payload.copyOfRange(0, 80_000))
        }
        val opId = "op-crashed-123"
        journal.upsertRecord(
            OperationJournalRecord(
                id = opId,
                type = OperationType.COPY,
                status = OperationStatus.RUNNING,
                checksumAlgorithm = ChecksumAlgorithm.SHA_256,
                conflictPolicy = ConflictResolution.REPLACE,
                title = "Copy \"video.bin\"",
                sourceSummary = "video.bin",
                destinationSummary = destDir.reference.displayPath,
                destinationReference = destDir.reference,
                totalItems = 1,
                completedItems = 0,
                totalBytes = payload.size.toLong(),
                completedBytes = 80_000L,
                errorMessage = null,
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 2_000L,
            ),
        )
        journal.upsertItem(
            OperationItemRecord(
                operationId = opId,
                sourceReference = srcEntry.reference,
                destinationReference = StorageReference(LocalStorageProvider.PROVIDER_ID, File(destDir.reference.id, "video.bin").absolutePath),
                itemName = srcEntry.name,
                expectedBytes = srcEntry.sizeBytes,
                completedBytes = 80_000L,
                status = OperationStatus.RUNNING,
                tempReference = tempFile.absolutePath,
                sourceFingerprint = "${srcEntry.sizeBytes}:${srcEntry.lastModifiedEpochMs}",
            ),
        )

        // App restarts -> recoverInterruptedOperations transitions it to PAUSED
        val recovered = engine.recoverInterruptedOperations()
        assertEquals(1, recovered)
        val afterCrash = journal.getRecord(opId)
        assertNotNull(afterCrash)
        assertEquals(OperationStatus.PAUSED, afterCrash!!.status)

        // User taps Resume -> completes remaining 120,000 bytes and verifies SHA-256!
        val resumed = engine.resumeOperationAndAwait(opId)
        assertEquals(OperationStatus.COMPLETED, resumed.status)
        val finalFile = File(destDir.reference.id, "video.bin")
        assertTrue(finalFile.exists())
        assertArrayEquals(payload, finalFile.readBytes())
        assertFalse(tempFile.exists())
    }

    @Test
    fun resumePausedFolderCopy_fillsTheSameFolderWithoutDuplicates() = runTest {
        val album = File(rootDir, "Album").apply { mkdirs() }
        File(album, "a.txt").writeText("first")
        File(album, "b.txt").writeText("second")
        val albumEntry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, album.absolutePath, album.absolutePath),
        ).getOrThrow().entry
        val destDir = localProvider.createDirectory(rootRef, "Backup").getOrThrow()

        // Paused after a.txt arrived: the folder exists at the destination with one finished file.
        val partial = File(destDir.reference.id, "Album").apply { mkdirs() }
        File(album, "a.txt").copyTo(File(partial, "a.txt")).setLastModified(File(album, "a.txt").lastModified())
        val opId = "op-paused-folder"
        journal.upsertRecord(
            OperationJournalRecord(
                id = opId,
                type = OperationType.COPY,
                status = OperationStatus.PAUSED,
                checksumAlgorithm = ChecksumAlgorithm.NONE,
                conflictPolicy = ConflictResolution.KEEP_BOTH,
                title = "Copy \"Album\"",
                sourceSummary = "Album",
                destinationSummary = destDir.reference.displayPath,
                destinationReference = destDir.reference,
                totalItems = 3,
                completedItems = 1,
                totalBytes = 11L,
                completedBytes = 5L,
                errorMessage = null,
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 2_000L,
            ),
        )
        journal.upsertItem(
            OperationItemRecord(
                operationId = opId,
                sourceReference = albumEntry.reference,
                destinationReference = destDir.reference,
                itemName = "Album",
                isDirectory = true,
                expectedBytes = 0L,
                completedBytes = 0L,
                status = OperationStatus.QUEUED,
            ),
        )

        val resumed = engine.resumeOperationAndAwait(opId)

        assertEquals(OperationStatus.COMPLETED, resumed.status)
        assertEquals(listOf("Album"), File(destDir.reference.id).list()!!.toList())
        assertEquals(setOf("a.txt", "b.txt"), partial.list()!!.toSet())
        assertEquals("second", File(partial, "b.txt").readText())
    }

    @Test
    fun copyIntoDescendant_isRejectedSafely() = runTest {
        val parent = localProvider.createDirectory(rootRef, "Parent").getOrThrow()
        val child = localProvider.createDirectory(parent.reference, "Child").getOrThrow()

        val result = engine.execute(
            FileOperation.Copy(
                sources = listOf(parent),
                destinationDirectory = child.reference,
                defaultConflict = ConflictResolution.KEEP_BOTH,
            ),
        )

        assertEquals(OperationStatus.FAILED, result.status)
        assertEquals(1, result.failedItems.size)
        assertTrue(result.failedItems.first().reason.contains("subfolder", ignoreCase = true))
    }

    @Test
    fun crossProviderMove_neverDeletesSourceWhenDestinationWriteFails() = runTest {
        val importantFile = File(rootDir, "precious.dat").apply { writeText("DO NOT LOSE THIS DATA") }
        val entry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, importantFile.absolutePath, importantFile.absolutePath),
        ).getOrThrow().entry

        val failingDestDir = StorageReference(failingWriteProvider.providerId, "remote_dir", "Remote")

        val result = engine.execute(
            FileOperation.Move(
                sources = listOf(entry),
                destinationDirectory = failingDestDir,
                defaultConflict = ConflictResolution.REPLACE,
            ),
        )

        assertEquals(OperationStatus.FAILED, result.status)
        assertTrue(importantFile.exists())
        assertEquals("DO NOT LOSE THIS DATA", importantFile.readText())
    }

    @Test
    fun conflictPolicies_keepBothAndSkipWorkAsExpected() = runTest {
        val destDir = localProvider.createDirectory(rootRef, "Target").getOrThrow()
        File(destDir.reference.id, "notes.txt").writeText("existing")
        val srcFile = File(rootDir, "notes.txt").apply { writeText("incoming") }
        val srcEntry = localProvider.stat(
            StorageReference(LocalStorageProvider.PROVIDER_ID, srcFile.absolutePath, srcFile.absolutePath),
        ).getOrThrow().entry

        val keepBoth = engine.execute(
            FileOperation.Copy(
                sources = listOf(srcEntry),
                destinationDirectory = destDir.reference,
                defaultConflict = ConflictResolution.KEEP_BOTH,
            ),
        )
        assertEquals(OperationStatus.COMPLETED, keepBoth.status)
        assertEquals("existing", File(destDir.reference.id, "notes.txt").readText())
        assertEquals("incoming", File(destDir.reference.id, "notes (1).txt").readText())

        val skip = engine.execute(
            FileOperation.Copy(
                sources = listOf(srcEntry),
                destinationDirectory = destDir.reference,
                defaultConflict = ConflictResolution.SKIP,
            ),
        )
        assertEquals(OperationStatus.COMPLETED, skip.status)
        assertEquals(1, skip.skippedCount)
    }

    @Test
    fun delete_reportsPartialFailureWhenOneItemFails() = runTest {
        val deletable = localProvider.createFile(rootRef, "ok.txt").getOrThrow()
        val failingTarget = deletable.copy(
            reference = StorageReference(failingWriteProvider.providerId, "locked_item", "Locked"),
            name = "locked_item",
        )

        val result = engine.execute(FileOperation.Delete(listOf(deletable, failingTarget)))

        assertEquals(OperationStatus.PARTIAL_FAILURE, result.status)
        assertEquals(1, result.succeededCount)
        assertEquals(1, result.failedItems.size)
        assertFalse(localProvider.exists(deletable.reference))
    }

    private class InMemoryJournalStore : OperationJournalStore {
        val records = MutableStateFlow<List<OperationJournalRecord>>(emptyList())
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
                if (rec.id == operationId) {
                    rec.copy(
                        status = status,
                        completedItems = completedItems,
                        totalItems = totalItems,
                        completedBytes = completedBytes,
                        totalBytes = totalBytes,
                        errorMessage = errorMessage,
                        recoveryMessage = recoveryMessage,
                        updatedAtEpochMs = updatedAtEpochMs,
                    )
                } else {
                    rec
                }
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
            records.value = records.value.filter {
                it.status == OperationStatus.QUEUED || it.status == OperationStatus.RUNNING || it.status == OperationStatus.PAUSED
            }
        }
    }

    private class SimpleTrashStore : TrashStore {
        private val state = MutableStateFlow<List<TrashItem>>(emptyList())
        override fun observeAll(): Flow<List<TrashItem>> = state
        override fun observeCount(): Flow<Int> = state.map { it.size }
        override suspend fun getAll(): List<TrashItem> = state.value
        override suspend fun getById(id: String): TrashItem? = state.value.firstOrNull { it.id == id }
        override suspend fun getExpired(nowEpochMs: Long): List<TrashItem> = emptyList()
        override suspend fun upsert(item: TrashItem) { state.value = listOf(item) + state.value }
        override suspend fun deleteById(id: String) { state.value = state.value.filterNot { it.id == id } }
        override suspend fun deleteAll() { state.value = emptyList() }
    }

    private class FailingWriteStorageProvider : StorageProvider {
        override val providerId: String = "failing_remote"
        override val providerType: StorageProviderType = StorageProviderType.SMB
        override suspend fun listLocations(): List<StorageLocation> = emptyList()
        override suspend fun listChildren(directory: StorageReference, showHidden: Boolean) = Result.success(emptyList<FileEntry>())
        override suspend fun stat(reference: StorageReference) = Result.failure<FileMetadata>(IOException("Not found"))
        override suspend fun exists(reference: StorageReference): Boolean = false
        override suspend fun resolveChild(parent: StorageReference, name: String): StorageReference? = null
        override suspend fun createDirectory(parent: StorageReference, name: String) = Result.failure<FileEntry>(IOException("Read-only"))
        override suspend fun createFile(parent: StorageReference, name: String, mimeType: String): Result<FileEntry> =
            Result.success(
                FileEntry(
                    reference = StorageReference(providerId, "${parent.id}/$name", name),
                    name = name,
                    parentReference = parent,
                    isDirectory = false,
                    sizeBytes = 0L,
                    lastModifiedEpochMs = 0L,
                    mimeType = mimeType,
                    extension = "",
                    category = FileCategory.OTHER,
                    isHidden = false,
                    capabilities = FileCapabilities.SAF_TREE,
                ),
            )
        override suspend fun rename(reference: StorageReference, newName: String) = Result.failure<FileEntry>(IOException("Unsupported"))
        override suspend fun delete(reference: StorageReference) = Result.failure<Unit>(IOException("Permission denied"))
        override suspend fun openInputStream(reference: StorageReference) = Result.failure<InputStream>(IOException("Unsupported"))
        override suspend fun openOutputStream(reference: StorageReference, append: Boolean): Result<OutputStream> =
            Result.success(
                object : OutputStream() {
                    override fun write(b: Int) { throw IOException("Simulated interrupted network write") }
                    override fun write(b: ByteArray, off: Int, len: Int) { throw IOException("Simulated interrupted network write") }
                },
            )
        override suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities = FileCapabilities.SAF_TREE
        override suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment> = emptyList()
    }

    /**
     * Simulates a destination storage backend that silently corrupts a byte during write.
     */
    private class CorruptingDestinationProvider : StorageProvider {
        override val providerId: String = "corrupting_remote"
        override val providerType: StorageProviderType = StorageProviderType.SMB
        private val written = mutableMapOf<String, ByteArray>()

        override suspend fun listLocations(): List<StorageLocation> = emptyList()
        override suspend fun listChildren(directory: StorageReference, showHidden: Boolean) = Result.success(emptyList<FileEntry>())
        override suspend fun stat(reference: StorageReference) = Result.failure<FileMetadata>(IOException("Not found"))
        override suspend fun exists(reference: StorageReference): Boolean = written.containsKey(reference.id)
        override suspend fun resolveChild(parent: StorageReference, name: String): StorageReference? = null
        override suspend fun createDirectory(parent: StorageReference, name: String) = Result.failure<FileEntry>(IOException("Unsupported"))
        override suspend fun createFile(parent: StorageReference, name: String, mimeType: String): Result<FileEntry> =
            Result.success(
                FileEntry(
                    reference = StorageReference(providerId, "${parent.id}/$name", name),
                    name = name,
                    parentReference = parent,
                    isDirectory = false,
                    sizeBytes = 0L,
                    lastModifiedEpochMs = 0L,
                    mimeType = mimeType,
                    extension = "",
                    category = FileCategory.OTHER,
                    isHidden = false,
                    capabilities = FileCapabilities.SAF_TREE,
                ),
            )
        override suspend fun rename(reference: StorageReference, newName: String) = Result.failure<FileEntry>(IOException("Unsupported"))
        override suspend fun delete(reference: StorageReference): Result<Unit> {
            written.remove(reference.id)
            return Result.success(Unit)
        }
        override suspend fun openInputStream(reference: StorageReference): Result<InputStream> =
            Result.success(ByteArrayInputStream(written[reference.id] ?: ByteArray(0)))
        override suspend fun openOutputStream(reference: StorageReference, append: Boolean): Result<OutputStream> =
            Result.success(
                object : ByteArrayOutputStream() {
                    override fun close() {
                        super.close()
                        val bytes = toByteArray()
                        if (bytes.isNotEmpty()) bytes[0] = (bytes[0].toInt() xor 0xFF).toByte()
                        written[reference.id] = bytes
                    }
                },
            )
        override suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities = FileCapabilities.SAF_TREE
        override suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment> = emptyList()
    }
}
