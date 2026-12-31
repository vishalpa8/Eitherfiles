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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.atomic.AtomicInteger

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

    @Test
    fun resumedMove_keepsOriginalWhenSameNamedDestinationFileHasDifferentBytes() = runTest {
        val destDir = File(rootDir, "Dest").apply { mkdirs() }
        val source = File(rootDir, "contract.pdf").apply { writeText("ORIGINAL-1") }
        // A different file of the user's: same name, same size, unrelated content.
        File(destDir, "contract.pdf").writeText("STRANGER-2")
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, source.absolutePath)).getOrThrow().entry
        val destRef = StorageReference(LocalStorageProvider.PROVIDER_ID, destDir.absolutePath, destDir.absolutePath)
        val opId = "op-move-resume"
        journal.upsertRecord(pausedRecord(opId, OperationType.MOVE, destRef, ConflictResolution.KEEP_BOTH))
        journal.upsertItem(queuedItem(opId, entry, destRef))

        val result = engine.resumeOperationAndAwait(opId)

        assertEquals(OperationStatus.COMPLETED, result.status)
        assertEquals("STRANGER-2", File(destDir, "contract.pdf").readText())
        assertEquals("ORIGINAL-1", File(destDir, "contract (1).pdf").readText())
        assertFalse(source.exists())
    }

    @Test
    fun folderMove_keepsFilesAddedToTheSourceWhileItRuns() = runTest {
        val album = File(rootDir, "Album").apply { mkdirs() }
        File(album, "a.jpg").writeText("a")
        val late = File(album, "late.jpg")
        var albumListings = 0
        // The first listing sizes the job, the second drives the copy; the new file lands after that.
        val hooked = ListingHookProvider(localProvider) { dir ->
            if (dir == album.absolutePath && ++albumListings == 2) late.writeText("arrived during the move")
        }
        val engine = engineWith(hooked)
        val albumEntry = hooked.stat(StorageReference(hooked.providerId, album.absolutePath)).getOrThrow().entry
        val destDir = localProvider.createDirectory(rootRef, "Moved").getOrThrow()

        val result = engine.execute(FileOperation.Move(listOf(albumEntry), destDir.reference, ConflictResolution.KEEP_BOTH))

        assertEquals(OperationStatus.PARTIAL_FAILURE, result.status)
        assertEquals("a", File(destDir.reference.id, "Album/a.jpg").readText())
        assertFalse(File(album, "a.jpg").exists())
        assertEquals("arrived during the move", late.readText())
    }

    @Test
    fun replaceOnDocumentProvider_keepsTheOldFileWhenTheNewCopyFails() = runTest {
        val docs = MemoryDocumentProvider()
        docs.files["report.txt"] = "old but precious".toByteArray()
        docs.failWrites = true
        val engine = engineWith(docs)
        val src = File(rootDir, "report.txt").apply { writeText("new version") }
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, src.absolutePath)).getOrThrow().entry

        val result = engine.execute(FileOperation.Copy(listOf(entry), docs.dirRef, ConflictResolution.REPLACE))

        assertEquals(OperationStatus.FAILED, result.status)
        assertEquals("old but precious", String(docs.files.getValue("report.txt")))
        assertEquals(setOf("report.txt"), docs.files.keys)
    }

    @Test
    fun replaceOnDocumentProvider_publishesOnlyAfterTheCopyIsComplete() = runTest {
        val docs = MemoryDocumentProvider()
        docs.files["report.txt"] = "old".toByteArray()
        val engine = engineWith(docs)
        val src = File(rootDir, "report.txt").apply { writeText("new version") }
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, src.absolutePath)).getOrThrow().entry

        val result = engine.execute(FileOperation.Copy(listOf(entry), docs.dirRef, ConflictResolution.REPLACE))

        assertEquals(OperationStatus.COMPLETED, result.status)
        assertEquals("new version", String(docs.files.getValue("report.txt")))
        assertEquals(setOf("report.txt"), docs.files.keys)
    }

    @Test
    fun byteOffsetResume_restartsWhenThePartialFileNoLongerMatches() = runTest {
        val destDir = localProvider.createDirectory(rootRef, "Dest").getOrThrow()
        val payload = ByteArray(150_000) { (it % 241).toByte() }
        val src = File(rootDir, "movie.bin").apply { writeBytes(payload) }
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, src.absolutePath)).getOrThrow().entry
        val temp = File(destDir.reference.id, ".aetherpart-stale").apply { writeBytes(ByteArray(60_000) { 7 }) }
        val opId = "op-stale-temp"
        journal.upsertRecord(pausedRecord(opId, OperationType.COPY, destDir.reference, ConflictResolution.REPLACE))
        journal.upsertItem(
            queuedItem(opId, entry, destDir.reference).copy(
                status = OperationStatus.PAUSED,
                completedBytes = 60_000L,
                tempReference = temp.absolutePath,
            ),
        )

        val result = engine.resumeOperationAndAwait(opId)

        assertEquals(OperationStatus.COMPLETED, result.status)
        assertArrayEquals(payload, File(destDir.reference.id, "movie.bin").readBytes())
        assertFalse(temp.exists())
    }

    @Test
    fun resumeTappedTwice_runsTheJournalOnce() = runTest {
        val destDir = localProvider.createDirectory(rootRef, "Dest").getOrThrow()
        val src = File(rootDir, "x.txt").apply { writeText("x") }
        val entry = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, src.absolutePath)).getOrThrow().entry
        val opId = "op-double-tap"
        journal.upsertRecord(pausedRecord(opId, OperationType.COPY, destDir.reference, ConflictResolution.KEEP_BOTH))
        journal.upsertItem(queuedItem(opId, entry, destDir.reference))

        val completions = AtomicInteger(0)
        val firstDone = CompletableDeferred<Unit>()
        assertTrue(engine.resumeOperation(opId) { completions.incrementAndGet(); firstDone.complete(Unit) })
        // A later tap may legitimately be accepted once the first run has finished;
        // it must then find the journal no longer resumable and do nothing.
        engine.resumeOperation(opId) { completions.incrementAndGet() }
        engine.retryOperation(opId) { completions.incrementAndGet() }

        withContext(Dispatchers.IO) {
            withTimeout(10_000) { firstDone.await() }
            Thread.sleep(300)
        }

        assertEquals(1, completions.get())
        assertEquals(listOf("x.txt"), File(destDir.reference.id).list()!!.sorted())
    }

    @Test
    fun startupRecovery_keepsRecentFailuresRetryable() = runTest {
        val now = System.currentTimeMillis()
        val dest = rootRef
        journal.upsertRecord(pausedRecord("recent-fail", OperationType.COPY, dest, ConflictResolution.ASK).copy(status = OperationStatus.FAILED, updatedAtEpochMs = now))
        journal.upsertRecord(pausedRecord("old-fail", OperationType.COPY, dest, ConflictResolution.ASK).copy(status = OperationStatus.FAILED, updatedAtEpochMs = 1L))

        engine.recoverInterruptedOperations()

        assertNotNull(journal.getRecord("recent-fail"))
        assertEquals(null, journal.getRecord("old-fail"))
    }

    @Test
    fun replaceForAll_neverOverwritesAFileThisJobJustWrote() = runTest {
        // Two sources that land on one name where case is ignored (as on shared storage and SD cards).
        val first = File(tempFolder.newFolder("cam1"), "IMG.jpg").apply { writeText("first") }
        val second = File(tempFolder.newFolder("cam2"), "img.jpg").apply { writeText("second") }
        val dest = localProvider.createDirectory(rootRef, "Merged").getOrThrow()
        val sources = listOf(first, second).map {
            localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, it.absolutePath)).getOrThrow().entry
        }

        val result = engine.execute(FileOperation.Move(sources, dest.reference, ConflictResolution.REPLACE))

        assertEquals(OperationStatus.COMPLETED, result.status)
        val landed = File(dest.reference.id).listFiles()!!.map { it.readText() }.sorted()
        assertEquals(listOf("first", "second"), landed)
    }

    @Test
    fun replaceForAll_neverOverwritesAnotherSourceOfTheSameJob() = runTest {
        // Search results from two folders, copied into one of them: Docs/x.txt is both a source and the target.
        val outside = File(tempFolder.newFolder("Pictures"), "x.txt").apply { writeText("from pictures") }
        val docs = tempFolder.newFolder("Docs")
        val inside = File(docs, "x.txt").apply { writeText("from docs") }
        val sources = listOf(outside, inside).map {
            localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, it.absolutePath)).getOrThrow().entry
        }
        val dest = localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, docs.absolutePath)).getOrThrow().entry

        engine.execute(FileOperation.Copy(sources, dest.reference, ConflictResolution.REPLACE))

        val landed = docs.listFiles()!!.map { it.readText() }
        assertTrue("from docs" in landed)
        assertTrue("from pictures" in landed)
    }

    @Test
    fun emptyCleanup_keepsAnythingThatGainedContentAfterItWasFound() = runTest {
        val emptyTree = File(rootDir, "Empty/Inner").apply { mkdirs() }.parentFile!!
        val filledLater = File(rootDir, "WasEmpty").apply { mkdirs() }
        val zeroFile = File(rootDir, "blank.txt").apply { writeText("") }
        val targets = listOf(emptyTree, filledLater, zeroFile).map {
            localProvider.stat(StorageReference(LocalStorageProvider.PROVIDER_ID, it.absolutePath)).getOrThrow().entry
        }
        File(filledLater, "new photo.jpg").writeText("photo")
        zeroFile.writeText("now has text")

        val result = engine.execute(FileOperation.Delete(targets, onlyIfEmpty = true))

        assertEquals(OperationStatus.PARTIAL_FAILURE, result.status)
        assertFalse(emptyTree.exists())
        assertEquals("photo", File(filledLater, "new photo.jpg").readText())
        assertEquals("now has text", zeroFile.readText())
    }

    @Test
    fun driveErrors_areExplainedInPlainWords() {
        assertTrue(plainIoReason("write failed: EFBIG (File too large)").contains("4 GB"))
        assertTrue(plainIoReason("open failed: EINVAL (Invalid argument)").contains("doesn't accept this name"))
        assertTrue(plainIoReason("write failed: ENOSPC (No space left on device)").contains("free space"))
        assertEquals("Something else", plainIoReason("Something else"))
    }

    private fun engineWith(extra: StorageProvider): FileOperationEngine {
        val lookup = ProviderLookup { id ->
            when (id) {
                LocalStorageProvider.PROVIDER_ID -> localProvider
                extra.providerId -> extra
                else -> error("Unknown provider $id")
            }
        }
        return FileOperationEngine(
            providerLookup = lookup,
            journalStore = journal,
            checksumCalculator = ChecksumCalculator(lookup),
            recycleBinManager = RecycleBinManager(TrashRootProvider { trashDir }, SimpleTrashStore(), lookup, { 30 }, Dispatchers.IO),
            bufferBytesProvider = { 64 * 1024 },
            ioDispatcher = Dispatchers.IO,
        )
    }

    private fun pausedRecord(id: String, type: OperationType, dest: StorageReference, policy: ConflictResolution) =
        OperationJournalRecord(
            id = id,
            type = type,
            status = OperationStatus.PAUSED,
            checksumAlgorithm = ChecksumAlgorithm.NONE,
            conflictPolicy = policy,
            title = id,
            sourceSummary = id,
            destinationSummary = dest.displayPath,
            destinationReference = dest,
            totalItems = 1,
            completedItems = 0,
            totalBytes = 0L,
            completedBytes = 0L,
            errorMessage = null,
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 2_000L,
        )

    private fun queuedItem(opId: String, entry: FileEntry, dest: StorageReference) = OperationItemRecord(
        operationId = opId,
        sourceReference = entry.reference,
        destinationReference = dest,
        itemName = entry.name,
        isDirectory = entry.isDirectory,
        expectedBytes = entry.sizeBytes,
        completedBytes = 0L,
        status = OperationStatus.QUEUED,
        sourceFingerprint = "${entry.sizeBytes}:${entry.lastModifiedEpochMs}",
    )

    /** The local provider under another id (so moves stream), running [onList] after each listing. */
    private class ListingHookProvider(
        private val local: LocalStorageProvider,
        private val onList: (String) -> Unit,
    ) : StorageProvider by local {
        override val providerId: String = "hooked_local"

        private fun StorageReference.asLocal() = copy(providerId = LocalStorageProvider.PROVIDER_ID)
        private fun StorageReference.asHooked() = copy(providerId = this@ListingHookProvider.providerId)
        private fun FileEntry.asHooked() = copy(reference = reference.asHooked(), parentReference = parentReference?.asHooked())

        override suspend fun listChildren(directory: StorageReference, showHidden: Boolean): Result<List<FileEntry>> =
            local.listChildren(directory.asLocal(), showHidden).map { list -> list.map { it.asHooked() } }
                .also { onList(directory.id) }
        override suspend fun stat(reference: StorageReference) =
            local.stat(reference.asLocal()).map { it.copy(entry = it.entry.asHooked()) }
        override suspend fun exists(reference: StorageReference) = local.exists(reference.asLocal())
        override suspend fun delete(reference: StorageReference) = local.delete(reference.asLocal())
        override suspend fun deleteEmptyDirectory(reference: StorageReference) = local.deleteEmptyDirectory(reference.asLocal())
        override suspend fun openInputStream(reference: StorageReference) = local.openInputStream(reference.asLocal())
        override suspend fun moveNative(source: StorageReference, targetParent: StorageReference, targetName: String, replace: Boolean): Result<FileEntry>? = null
    }

    /** A single-folder document store with SAF-like rules: no overwrite on create or rename. */
    private class MemoryDocumentProvider : StorageProvider {
        override val providerId: String = "memory_docs"
        override val providerType: StorageProviderType = StorageProviderType.SAF
        val files = linkedMapOf<String, ByteArray>()
        var failWrites = false
        val dirRef = StorageReference(providerId, "dir", "Docs")

        private fun ref(name: String) = StorageReference(providerId, "dir/$name", "Docs/$name")
        private fun nameOf(reference: StorageReference) = reference.id.substringAfter("dir/")
        private fun entry(name: String) = FileEntry(
            reference = ref(name),
            name = name,
            parentReference = dirRef,
            isDirectory = false,
            sizeBytes = files[name]?.size?.toLong() ?: 0L,
            lastModifiedEpochMs = 0L,
            mimeType = null,
            extension = "",
            category = FileCategory.OTHER,
            isHidden = name.startsWith('.'),
            capabilities = FileCapabilities.SAF_TREE,
        )

        override suspend fun listLocations(): List<StorageLocation> = emptyList()
        override suspend fun listChildren(directory: StorageReference, showHidden: Boolean) = Result.success(files.keys.map(::entry))
        override suspend fun stat(reference: StorageReference): Result<FileMetadata> =
            if (reference == dirRef || reference.id == dirRef.id) {
                Result.success(FileMetadata(entry(".").copy(reference = dirRef, isDirectory = true)))
            } else if (files.containsKey(nameOf(reference))) {
                Result.success(FileMetadata(entry(nameOf(reference))))
            } else {
                Result.failure(IOException("Not found"))
            }
        override suspend fun exists(reference: StorageReference) = files.containsKey(nameOf(reference))
        override suspend fun resolveChild(parent: StorageReference, name: String) = ref(name)
        override suspend fun createDirectory(parent: StorageReference, name: String) = Result.failure<FileEntry>(IOException("Unsupported"))
        override suspend fun createFile(parent: StorageReference, name: String, mimeType: String): Result<FileEntry> {
            if (files.containsKey(name)) return Result.failure(IOException("Exists"))
            files[name] = ByteArray(0)
            return Result.success(entry(name))
        }
        override suspend fun rename(reference: StorageReference, newName: String): Result<FileEntry> {
            if (files.containsKey(newName)) return Result.failure(IOException("Exists"))
            val bytes = files.remove(nameOf(reference)) ?: return Result.failure(IOException("Gone"))
            files[newName] = bytes
            return Result.success(entry(newName))
        }
        override suspend fun delete(reference: StorageReference): Result<Unit> {
            files.remove(nameOf(reference))
            return Result.success(Unit)
        }
        override suspend fun openInputStream(reference: StorageReference): Result<InputStream> =
            Result.success(ByteArrayInputStream(files[nameOf(reference)] ?: ByteArray(0)))
        override suspend fun openOutputStream(reference: StorageReference, append: Boolean): Result<OutputStream> {
            val name = nameOf(reference)
            return Result.success(
                object : ByteArrayOutputStream() {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        if (failWrites) throw IOException("Simulated write failure")
                        super.write(b, off, len)
                    }
                    override fun close() {
                        files[name] = toByteArray()
                    }
                },
            )
        }
        override suspend fun capabilitiesOf(reference: StorageReference) = FileCapabilities.SAF_TREE
        override suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment> = emptyList()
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

        override suspend fun pruneFinishedHistory(olderThanEpochMs: Long) {
            val live = setOf(OperationStatus.QUEUED, OperationStatus.RUNNING, OperationStatus.PAUSED)
            records.value = records.value.filterNot {
                it.status == OperationStatus.COMPLETED || it.status == OperationStatus.CANCELLED ||
                    (it.status !in live && it.updatedAtEpochMs < olderThanEpochMs)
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
