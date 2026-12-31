package app.aetherfiles.core.archive

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** RAR4 and RAR5 archives made with RAR 6.24 and 7.30, read through the native UnRAR bridge. */
@RunWith(AndroidJUnit4::class)
class RarArchiveDeviceTest {
    private val engine = ArchiveEngine()
    private lateinit var root: File

    @Before
    fun setUp() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        root = File(target.cacheDir, "rar-test-${System.nanoTime()}").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun fixture(name: String, dir: File = root, as_: String = name): File {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        dir.mkdirs()
        val out = File(dir, as_)
        assets.open("rar/$name").use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private fun dest(name: String = "out") = File(root, name)

    private fun filesUnder(dir: File): List<String> =
        dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).path.replace('\\', '/') }.sorted().toList()

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try {
            block()
        } catch (t: Throwable) {
            if (t is T) return t
            throw AssertionError("expected ${T::class.java.simpleName} but got $t", t)
        }
        fail("expected ${T::class.java.simpleName}")
        throw IllegalStateException()
    }

    private val expectedDocs = listOf("docs/naïve-文件.txt", "docs/nested/deep.txt", "docs/readme.txt")

    private fun checkDocs(out: File) {
        assertEquals("hello rar\n", File(out, "docs/readme.txt").readText())
        assertEquals("unicode name\n", File(out, "docs/naïve-文件.txt").readText())
        assertEquals("deep\n", File(out, "docs/nested/deep.txt").readText())
    }

    @Test
    fun rar5ListsAndExtractsFoldersFilesAndUnicodeNames() = runBlocking<Unit> {
        val archive = fixture("rar5.rar")
        val listing = engine.inspect(archive)
        assertEquals(ArchiveFormat.RAR, listing.format)
        assertFalse(listing.isEncrypted)
        val files = listing.entries.filterNot { it.isDirectory }.map { it.path }.sorted()
        assertEquals(expectedDocs, files)
        assertTrue(listing.entries.any { it.isDirectory && it.path == "emptydir" })
        assertEquals(10L, listing.entries.first { it.path == "docs/readme.txt" }.uncompressedBytes)
        assertTrue(listing.entries.first { it.path == "docs/readme.txt" }.lastModifiedEpochMs > 1_700_000_000_000L)

        val out = dest()
        assertEquals(3, engine.extract(archive, out))
        checkDocs(out)
        assertTrue(File(out, "emptydir").isDirectory)
    }

    @Test
    fun rar4ListsAndExtracts() = runBlocking<Unit> {
        val archive = fixture("rar4.rar")
        assertEquals(expectedDocs, engine.inspect(archive).entries.filterNot { it.isDirectory }.map { it.path }.sorted())
        val out = dest()
        assertEquals(3, engine.extract(archive, out))
        checkDocs(out)
    }

    @Test
    fun solidArchivesExtractEveryFileIntact() = runBlocking<Unit> {
        val out = dest()
        assertEquals(4, engine.extract(fixture("rar5-solid.rar"), out))
        checkDocs(out)
        assertEquals(61_440L, File(out, "big.bin").length())
    }

    @Test
    fun extractingTwiceKeepsTheFirstCopy() = runBlocking<Unit> {
        val archive = fixture("rar5.rar")
        val out = dest()
        engine.extract(archive, out)
        File(out, "docs/readme.txt").writeText("mine")
        engine.extract(archive, out)
        assertEquals("mine", File(out, "docs/readme.txt").readText())
        assertEquals("hello rar\n", File(out, "docs/readme (1).txt").readText())
    }

    @Test
    fun encryptedDataNeedsTheRightPasswordAndLeavesNothingBehindOtherwise() = runBlocking<Unit> {
        for (name in listOf("rar5-password.rar", "rar4-password.rar")) {
            val archive = fixture(name)
            val listing = engine.inspect(archive)
            assertTrue(name, listing.isEncrypted)
            assertEquals(name, expectedDocs, listing.entries.filterNot { it.isDirectory }.map { it.path }.sorted())

            val none = dest("$name-none")
            assertThrows<ArchiveException.PasswordRequired> { runBlocking { engine.extract(archive, none) } }
            assertEquals(name, emptyList<String>(), filesUnder(none))

            val wrong = dest("$name-wrong")
            assertThrows<ArchiveException.WrongPassword> { runBlocking { engine.extract(archive, wrong, password = "nope") } }
            assertEquals(name, emptyList<String>(), filesUnder(wrong))

            val right = dest("$name-right")
            assertEquals(name, 3, engine.extract(archive, right, password = "secret"))
            checkDocs(right)
        }
    }

    @Test
    fun encryptedNamesNeedThePasswordEvenToList() = runBlocking<Unit> {
        val archive = fixture("rar5-headers.rar")
        assertThrows<ArchiveException.PasswordRequired> { runBlocking { engine.inspect(archive) } }
        assertThrows<ArchiveException.WrongPassword> { runBlocking { engine.inspect(archive, password = "nope") } }
        val listing = engine.inspect(archive, password = "secret")
        assertTrue(listing.isEncrypted)
        assertEquals(expectedDocs, listing.entries.filterNot { it.isDirectory }.map { it.path }.sorted())
        val out = dest()
        assertEquals(3, engine.extract(archive, out, password = "secret"))
        checkDocs(out)
    }

    @Test
    fun multiPartArchivesJoinTheirParts() = runBlocking<Unit> {
        val dir = File(root, "parts")
        val first = fixture("rar5-split.part1.rar", dir)
        listOf(2, 3, 4).forEach { fixture("rar5-split.part$it.rar", dir) }
        val listing = engine.inspect(first)
        assertEquals(listOf("big.bin"), listing.entries.map { it.path })
        assertEquals(61_440L, listing.totalUncompressedBytes)
        val out = dest()
        assertEquals(1, engine.extract(first, out))
        assertEquals(61_440L, File(out, "big.bin").length())

        val later = assertThrows<ArchiveException> { runBlocking { engine.inspect(File(dir, "rar5-split.part2.rar")) } }
        assertTrue(later.message, later.message!!.contains("first part"))
    }

    @Test
    fun aMissingPartIsNamedAndNoHalfFileIsLeft() = runBlocking<Unit> {
        val dir = File(root, "parts")
        val first = fixture("rar5-split.part1.rar", dir)
        fixture("rar5-split.part2.rar", dir)
        val out = dest()
        val e = assertThrows<ArchiveException> { runBlocking { engine.extract(first, out) } }
        assertTrue(e.message, e.message!!.contains("rar5-split.part3.rar") && e.message!!.contains("missing"))
        assertEquals(emptyList<String>(), filesUnder(out))
    }

    @Test
    fun linksAreNeverCreated() = runBlocking<Unit> {
        val archive = fixture("rar5-symlink.rar")
        val out = dest()
        assertEquals(1, engine.extract(archive, out))
        assertEquals(listOf("docs/readme.txt"), filesUnder(out))
        assertFalse(File(out, "link-abs").exists())
        assertFalse(File(out, "link-rel").exists())
    }

    @Test
    fun aNameLeadingOutOfTheFolderIsBlocked() = runBlocking<Unit> {
        val archive = fixture("rar4-traversal.rar")
        val parent = File(root, "parent").apply { mkdirs() }
        val out = File(parent, "out")
        assertThrows<ArchiveException.SecurityViolation> { runBlocking { engine.extract(archive, out) } }
        assertFalse(File(parent, "evil.txt").exists())
        assertFalse(File(root, "evil.txt").exists())
    }

    @Test
    fun anArchiveBombIsStoppedAndItsFileRemoved() = runBlocking<Unit> {
        val out = dest()
        val e = assertThrows<ArchiveException.SecurityViolation> { runBlocking { engine.extract(fixture("rar5-bomb.rar"), out) } }
        assertTrue(e.message, e.message!!.contains("bomb"))
        assertEquals(emptyList<String>(), filesUnder(out))
    }

    @Test
    fun damagedArchivesFailCleanly() = runBlocking<Unit> {
        for (name in listOf("rar5-truncated.rar", "rar5-corrupt.rar")) {
            val out = dest(name)
            assertThrows<ArchiveException> { runBlocking { engine.extract(fixture(name), out) } }
            assertFalse(name, File(out, "big.bin").exists())
        }
        assertThrows<ArchiveException.Damaged> { runBlocking { engine.inspect(fixture("fake.rar")) } }
        val empty = File(root, "empty.rar").apply { writeBytes(ByteArray(0)) }
        assertThrows<ArchiveException.Damaged> { runBlocking { engine.inspect(empty) } }
    }

    /** The 200 MB file in the bomb fixture, with the ratio check off so only cancelling can stop it. */
    private val longRunning = ArchiveSecurityLimits(maxCompressionRatio = Double.MAX_VALUE)

    @Test
    fun cancellingStopsTheExtractionAndRemovesThePartialFile() = runBlocking<Unit> {
        val archive = fixture("rar5-bomb.rar")
        val out = dest()
        val started = CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            engine.extract(archive, out, limits = longRunning, onProgress = { if (it.bytesProcessed > 0) started.complete(Unit) })
        }
        withTimeout(60_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(emptyList<String>(), filesUnder(out))
    }

    @Test
    fun cancellationIsReportedAsCancellation() {
        val archive = fixture("rar5-bomb.rar")
        val out = dest()
        var caught: Throwable? = null
        runBlocking {
            val job = launch(Dispatchers.IO) {
                try {
                    engine.extract(archive, out, limits = longRunning, onProgress = { if (it.bytesProcessed > 0) throw CancellationException("stop") })
                } catch (t: Throwable) {
                    caught = t
                }
            }
            job.join()
        }
        assertTrue("$caught", caught is CancellationException)
        assertEquals(emptyList<String>(), filesUnder(out))
    }

    @Test
    fun archivesInFoldersWithUnicodeNamesOpen() = runBlocking<Unit> {
        val dir = File(root, "Ünïcødé 文件 folder")
        val archive = fixture("rar5.rar", dir, as_ = "архив ü.rar")
        assertEquals(expectedDocs, engine.inspect(archive).entries.filterNot { it.isDirectory }.map { it.path }.sorted())
        val out = File(dir, "out ü")
        assertEquals(3, engine.extract(archive, out))
        checkDocs(out)
    }

    @Test
    fun severalArchivesAtOnceAllSucceed() = runBlocking<Unit> {
        val archives = listOf("rar5.rar", "rar4.rar", "rar5-solid.rar", "rar5-password.rar").map { fixture(it) }
        val results = archives.mapIndexed { i, a ->
            async(Dispatchers.IO) {
                engine.inspect(a)
                engine.extract(a, dest("parallel-$i"), password = "secret")
            }
        }.awaitAll()
        assertEquals(listOf(3, 3, 4, 3), results)
    }

    @Test
    fun theNameDecidesTheFormat() {
        assertEquals(ArchiveFormat.RAR, engine.detectFormat("Backup.RAR"))
        assertEquals(ArchiveFormat.RAR, engine.detectFormat("movie.part1.rar"))
        assertEquals("movie.part1", engine.defaultExtractFolderName("movie.part1.rar"))
    }
}
