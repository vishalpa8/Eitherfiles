package app.aetherfiles.core.operations

import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileOperation
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationResult
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import app.aetherfiles.core.storage.local.LocalRootInfo
import app.aetherfiles.core.storage.local.LocalStorageProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

/** Tries to break the engine: races, extreme names and depths, cancel/pause mid-file, reoccupied restores. */
class EngineAttackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var rootDir: File
    private lateinit var trashDir: File
    private lateinit var local: LocalStorageProvider
    private lateinit var journal: MemoryJournal
    private lateinit var trashStore: MemoryTrash
    private lateinit var engine: FileOperationEngine
    private lateinit var recycleBin: RecycleBinManager

    @Before
    fun setUp() {
        rootDir = tempFolder.newFolder("root")
        trashDir = tempFolder.newFolder("trash")
        local = LocalStorageProvider(
            LocalRootDiscoverer { listOf(LocalRootInfo("root", "Root", rootDir.absolutePath, rootDir, isPrimary = true, isRemovable = false)) },
        )
        journal = MemoryJournal()
        trashStore = MemoryTrash()
        val lookup = ProviderLookup { id -> if (id == LocalStorageProvider.PROVIDER_ID) local else error("Unknown $id") }
        recycleBin = RecycleBinManager(
            trashRootProvider = TrashRootProvider { trashDir },
            trashStore = trashStore,
            providerLookup = lookup,
            retentionDaysProvider = { 30 },
            ioDispatcher = Dispatchers.IO,
        )
        engine = FileOperationEngine(
            providerLookup = lookup,
            journalStore = journal,
            checksumCalculator = ChecksumCalculator(lookup),
            recycleBinManager = recycleBin,
            bufferBytesProvider = { 64 * 1024 },
            defaultChecksumProvider = { ChecksumAlgorithm.NONE },
            ioDispatcher = Dispatchers.IO,
        )
    }

    private fun ref(file: File) = StorageReference(LocalStorageProvider.PROVIDER_ID, file.absolutePath, file.absolutePath)
    private suspend fun entry(file: File): FileEntry = local.stat(ref(file)).getOrThrow().entry
    private fun leftovers(dir: File) = dir.walkTopDown().filter { it.name.startsWith(".aetherpart") }.map { it.name }.toList()

    @Test
    fun `twenty parallel keep-both copies of one file all land under distinct names`() = runBlocking {
        val src = File(rootDir, "photo.jpg").apply { writeBytes(Random(1).nextBytes(256 * 1024)) }
        val dest = File(rootDir, "dest").apply { mkdirs() }
        val source = entry(src)
        val results = (1..20).map {
            async(Dispatchers.IO) {
                engine.execute(FileOperation.Copy(listOf(source), ref(dest), ConflictResolution.KEEP_BOTH))
            }
        }.awaitAll()
        val bad = results.filter { it.status != OperationStatus.COMPLETED }.map { "${it.status}: ${it.message} ${it.failedItems.map { f -> f.reason }}" }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        val files = dest.listFiles()!!.filter { !it.name.startsWith(".") }
        assertEquals("names: ${files.map { it.name }.sorted()}", 20, files.size)
        files.forEach { assertArrayEquals(it.name, src.readBytes(), it.readBytes()) }
        assertTrue(leftovers(dest).isEmpty())
    }

    @Test
    fun `parallel replace copies onto one name leave one complete file`() = runBlocking {
        val sources = (1..8).map { i ->
            File(tempFolder.newFolder("s$i"), "same.bin").apply { writeBytes(ByteArray(512 * 1024) { i.toByte() }) }
        }
        val dest = File(rootDir, "dest").apply { mkdirs() }
        val entries = sources.map { entry(it) }
        entries.map { e ->
            async(Dispatchers.IO) { engine.execute(FileOperation.Copy(listOf(e), ref(dest), ConflictResolution.REPLACE)) }
        }.awaitAll()
        val visible = dest.listFiles()!!.filter { !it.name.startsWith(".") }
        assertTrue("files: ${visible.map { it.name }}", visible.isNotEmpty())
        // Whatever won, every visible file is one whole source, never a mix or a truncated write.
        visible.forEach { f ->
            val bytes = f.readBytes()
            assertEquals(512 * 1024, bytes.size)
            assertTrue(bytes.all { it == bytes[0] })
        }
        assertTrue(leftovers(dest).toString(), leftovers(dest).isEmpty())
    }

    @Test
    fun `keep-both copy of a maximum length name still succeeds`() = runBlocking {
        val longName = "a".repeat(251) + ".txt"
        val src = try {
            File(rootDir, longName).apply { writeText("long") }
        } catch (e: Exception) {
            println("SKIP: host file system refuses 255-char names: ${e.message}")
            return@runBlocking
        }
        val result = engine.execute(FileOperation.Copy(listOf(entry(src)), ref(rootDir), ConflictResolution.KEEP_BOTH))
        assertEquals("${result.message} ${result.failedItems.map { it.reason }}", OperationStatus.COMPLETED, result.status)
        val copies = rootDir.listFiles()!!.filter { it.name.endsWith(".txt") }
        assertEquals(copies.map { it.name.length }.toString(), 2, copies.size)
    }

    @Test
    fun `cancelling in the middle of a big file leaves no partial file and the source intact`() = runBlocking {
        val src = bigFile("big.bin", seed = 7)
        val srcHash = sha256(src)
        val dest = File(rootDir, "dest").apply { mkdirs() }
        val done = CompletableDeferred<OperationResult?>()
        val id = engine.enqueue(FileOperation.Copy(listOf(entry(src)), ref(dest), ConflictResolution.KEEP_BOTH)) { done.complete(it) }
        awaitPartialWrite(dest, done)
        engine.cancelOperation(id)
        withTimeout(60_000) {
            while (journal.getRecord(id) != null || engine.activeOperations.value.any { it.operationId == id }) delay(20)
        }
        assertFalse("a cancelled copy must not report success", done.isCompleted)
        assertTrue("dest: ${dest.list()!!.toList()}", dest.list()!!.isEmpty())
        assertEquals(srcHash, sha256(src))
        assertTrue(journal.getRecord(id) == null)
    }

    @Test
    fun `pause in the middle then resume gives a byte-identical copy`() = runBlocking {
        val src = bigFile("resume.bin", seed = 9)
        val srcHash = sha256(src)
        val dest = File(rootDir, "dest").apply { mkdirs() }
        val done = CompletableDeferred<OperationResult?>()
        val id = engine.enqueue(FileOperation.Copy(listOf(entry(src)), ref(dest), ConflictResolution.KEEP_BOTH)) { done.complete(it) }
        awaitPartialWrite(dest, done)
        engine.pauseOperation(id)
        withTimeout(60_000) {
            while (journal.getRecord(id)?.status != OperationStatus.PAUSED) delay(20)
        }
        assertTrue("paused copy must not be published", !File(dest, "resume.bin").exists())
        val resumed = engine.resumeOperationAndAwait(id)
        assertEquals(resumed.message, OperationStatus.COMPLETED, resumed.status)
        assertEquals(srcHash, sha256(File(dest, "resume.bin")))
        assertTrue(leftovers(dest).isEmpty())
    }

    /** 256 MB written in 1 MB chunks so the test heap stays small and the copy takes long enough to interrupt. */
    private fun bigFile(name: String, seed: Int): File {
        val file = File(rootDir, name)
        val random = Random(seed)
        file.outputStream().buffered().use { out -> repeat(256) { out.write(random.nextBytes(1024 * 1024)) } }
        return file
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private suspend fun awaitPartialWrite(dest: File, done: CompletableDeferred<OperationResult?>) = withTimeout(60_000) {
        while (true) {
            assertFalse("the copy finished before the test could interrupt it", done.isCompleted)
            if (dest.listFiles().orEmpty().any { it.name.startsWith(".aetherpart") && it.length() > 0 }) return@withTimeout
            delay(1)
        }
    }

    @Test
    fun `very deep folder tree copies without stack overflow`() = runBlocking {
        var dir = File(rootDir, "deep")
        val top = dir
        repeat(400) { dir = File(dir, "d") }
        if (!dir.mkdirs()) {
            println("SKIP: host can't create a 400-level tree")
            return@runBlocking
        }
        File(dir, "bottom.txt").writeText("bottom")
        val dest = File(rootDir, "deepdest").apply { mkdirs() }
        val result = engine.execute(FileOperation.Copy(listOf(entry(top)), ref(dest), ConflictResolution.KEEP_BOTH))
        assertEquals("${result.message} ${result.failedItems.take(3).map { it.reason }}", OperationStatus.COMPLETED, result.status)
        assertEquals(1, dest.walkTopDown().count { it.name == "bottom.txt" })
    }

    @Test
    fun `restoring from the bin never overwrites a file that took its place`() = runBlocking {
        val original = File(rootDir, "notes.txt").apply { writeText("old notes") }
        val trashed = engine.execute(FileOperation.Trash(listOf(entry(original))))
        assertEquals(trashed.message, OperationStatus.COMPLETED, trashed.status)
        assertFalse(original.exists())
        File(rootDir, "notes.txt").writeText("new notes")
        val item = trashStore.getAll().single()
        val result = recycleBin.restore(item)
        assertTrue(result.isFailure)
        assertEquals("new notes", File(rootDir, "notes.txt").readText())
        assertEquals(listOf(item.id), trashStore.getAll().map { it.id })
        assertEquals("old notes", File(item.trashedLocalPath).readText())
    }

    @Test
    fun `double-tapping restore on one bin item never loses it`() = runBlocking {
        repeat(200) { round ->
            val name = "tap$round.txt"
            val original = File(rootDir, name).apply { writeText("payload $round") }
            assertEquals(OperationStatus.COMPLETED, engine.execute(FileOperation.Trash(listOf(entry(original)))).status)
            val item = trashStore.getAll().single { it.originalName == name }
            listOf(
                async(Dispatchers.IO) { recycleBin.restore(item) },
                async(Dispatchers.IO) { recycleBin.restore(item) },
            ).awaitAll()
            val restored = File(rootDir, name)
            val inBin = trashStore.getById(item.id) != null && File(item.trashedLocalPath).exists()
            assertTrue("round $round: the item is neither restored nor in the bin", restored.exists() || inBin)
            if (restored.exists()) assertEquals("payload $round", restored.readText())
        }
    }

    @Test
    fun `restoring two bin items with the same name at once keeps both`() = runBlocking {
        repeat(100) { round ->
            val name = "same$round.txt"
            val first = File(rootDir, name).apply { writeText("first") }
            assertEquals(OperationStatus.COMPLETED, engine.execute(FileOperation.Trash(listOf(entry(first)))).status)
            val second = File(rootDir, name).apply { writeText("second") }
            assertEquals(OperationStatus.COMPLETED, engine.execute(FileOperation.Trash(listOf(entry(second)))).status)
            val items = trashStore.getAll().filter { it.originalName == name }
            assertEquals(2, items.size)
            items.map { async(Dispatchers.IO) { recycleBin.restore(it) } }.awaitAll()
            val restored = File(rootDir, name).takeIf { it.exists() }?.readText()
            val stillBinned = items.filter { trashStore.getById(it.id) != null && File(it.trashedLocalPath).exists() }
                .map { File(it.trashedLocalPath).readText() }
            assertEquals("round $round: restored=$restored binned=$stillBinned", setOf("first", "second"), (listOfNotNull(restored) + stillBinned).toSet())
            assertEquals(2, listOfNotNull(restored).size + stillBinned.size)
        }
    }

    @Test
    fun `double-tapping move to recycle bin bins the file once and leaves no broken entries`() = runBlocking {
        repeat(100) { round ->
            val name = "bin$round.txt"
            val file = File(rootDir, name).apply { writeText("data $round") }
            val source = entry(file)
            listOf(
                async(Dispatchers.IO) { engine.execute(FileOperation.Trash(listOf(source))) },
                async(Dispatchers.IO) { engine.execute(FileOperation.Trash(listOf(source))) },
            ).awaitAll()
            val items = trashStore.getAll().filter { it.originalName == name }
            assertEquals("round $round: ${items.map { it.trashedLocalPath }}", 1, items.size)
            assertEquals("data $round", File(items.single().trashedLocalPath).readText())
            assertFalse(file.exists())
        }
        val containers = trashDir.walkTopDown().filter { it.name == "payload" }.count()
        assertEquals(trashStore.getAll().size, containers)
    }

    @Test
    fun `hostile rename targets fail cleanly and keep the file`() = runBlocking {
        val f = File(rootDir, "keep.txt").apply { writeText("keep") }
        val targets = listOf("", "   ", ".", "..", "a/b", "..\\x", "nul\u0000.txt", "x".repeat(300))
        for (t in targets) {
            val result = engine.execute(FileOperation.Rename(entry(f), t))
            assertTrue("'$t' -> ${result.status}", result.status == OperationStatus.FAILED)
            assertEquals("keep", f.readText())
        }
        assertEquals(listOf("keep.txt"), rootDir.list()!!.toList())
    }

    @Test
    fun `case-only rename works and a rename onto an existing name is refused`() = runBlocking {
        val a = File(rootDir, "report.txt").apply { writeText("report") }
        File(rootDir, "other.txt").writeText("other")
        val clash = engine.execute(FileOperation.Rename(entry(a), "other.txt"))
        assertEquals(OperationStatus.FAILED, clash.status)
        assertEquals("other", File(rootDir, "other.txt").readText())
        val caseOnly = engine.execute(FileOperation.Rename(entry(a), "REPORT.txt"))
        assertEquals(caseOnly.message, OperationStatus.COMPLETED, caseOnly.status)
        assertTrue(rootDir.list()!!.contains("REPORT.txt"))
        assertEquals("report", File(rootDir, "REPORT.txt").readText())
    }

    @Test
    fun `move of a folder while files are added to it keeps the late files`() = runBlocking {
        val src = File(rootDir, "album").apply { mkdirs() }
        repeat(300) { File(src, "f$it.bin").writeBytes(ByteArray(64 * 1024) { b -> b.toByte() }) }
        val dest = File(rootDir, "moved").apply { mkdirs() }
        val mover = async(Dispatchers.IO) { engine.execute(FileOperation.Move(listOf(entry(src)), ref(dest), ConflictResolution.KEEP_BOTH)) }
        val added = mutableListOf<String>()
        withContext(Dispatchers.IO) {
            repeat(50) { i ->
                runCatching { File(src, "late$i.txt").apply { writeText("late $i") } }.onSuccess { if (it.exists()) added += it.name }
                delay(2)
            }
        }
        mover.await()
        val survivors = added.filter { File(src, it).exists() || File(dest, "album/$it").exists() }
        assertEquals("lost: ${added - survivors.toSet()}", added.size, survivors.size)
    }

    private class MemoryJournal : OperationJournalStore {
        val records = MutableStateFlow<List<OperationJournalRecord>>(emptyList())
        private val items = mutableListOf<OperationItemRecord>()
        private val lock = Any()

        override fun observeRecent(limit: Int): Flow<List<OperationJournalRecord>> = records
        override suspend fun getRecord(id: String) = records.value.firstOrNull { it.id == id }
        override suspend fun getInFlightRecords() =
            records.value.filter { it.status == OperationStatus.RUNNING || it.status == OperationStatus.QUEUED }
        override suspend fun upsertRecord(record: OperationJournalRecord) = synchronized(lock) {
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
        ) = synchronized(lock) {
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
        override suspend fun upsertItem(item: OperationItemRecord): Long = synchronized(lock) {
            val existing = items.indexOfFirst { it.operationId == item.operationId && it.sourceReference == item.sourceReference }
            if (existing >= 0) items[existing] = item else items.add(item)
            (if (existing >= 0) existing else items.lastIndex).toLong() + 1
        }
        override suspend fun getItemsForOperation(operationId: String) = synchronized(lock) { items.filter { it.operationId == operationId } }
        override suspend fun findItemBySource(operationId: String, source: StorageReference) =
            synchronized(lock) { items.firstOrNull { it.operationId == operationId && it.sourceReference == source } }
        override suspend fun deleteRecord(operationId: String) = synchronized(lock) {
            records.value = records.value.filterNot { it.id == operationId }
            items.removeIf { it.operationId == operationId }
            Unit
        }
        override suspend fun clearFinishedHistory() = Unit
        override suspend fun pruneFinishedHistory(olderThanEpochMs: Long) = Unit
    }

    private class MemoryTrash : TrashStore {
        private val state = MutableStateFlow<List<TrashItem>>(emptyList())
        override fun observeAll(): Flow<List<TrashItem>> = state
        override fun observeCount(): Flow<Int> = state.map { it.size }
        override suspend fun getAll(): List<TrashItem> = state.value
        override suspend fun getById(id: String): TrashItem? = state.value.firstOrNull { it.id == id }
        override suspend fun getExpired(nowEpochMs: Long): List<TrashItem> = emptyList()
        override suspend fun upsert(item: TrashItem) = synchronized(this) { state.value = listOf(item) + state.value.filterNot { it.id == item.id } }
        override suspend fun deleteById(id: String) = synchronized(this) { state.value = state.value.filterNot { it.id == id } }
        override suspend fun deleteAll() = synchronized(this) { state.value = emptyList() }
    }
}
