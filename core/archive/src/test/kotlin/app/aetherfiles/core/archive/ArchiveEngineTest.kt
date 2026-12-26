package app.aetherfiles.core.archive

import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.random.Random

class ArchiveEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val engine = ArchiveEngine()

    @Test
    fun `zip compress and extract roundtrip preserves files and folders`() = runTest {
        val srcDir = tempFolder.newFolder("src")
        val sub = File(srcDir, "nested").apply { mkdirs() }
        val f1 = File(srcDir, "hello.txt").apply { writeText("Hello Aether!") }
        val f2 = File(sub, "data.json").apply { writeText("""{"ok":true}""") }

        val zipFile = File(tempFolder.root, "bundle.zip")
        engine.compressToZip(listOf(f1, sub), zipFile)
        assertTrue(zipFile.exists())

        val inspection = engine.inspect(zipFile)
        assertEquals(ArchiveFormat.ZIP, inspection.format)
        assertEquals(2, inspection.entries.count { !it.isDirectory })

        val outDir = tempFolder.newFolder("out")
        val extracted = engine.extract(zipFile, outDir)
        assertEquals(2, extracted)
        assertEquals("Hello Aether!", File(outDir, "hello.txt").readText())
        assertEquals("""{"ok":true}""", File(outDir, "nested/data.json").readText())
    }

    @Test
    fun `encrypted zip requires password and rejects wrong password`() = runTest {
        val f = tempFolder.newFile("secret.txt").apply { writeText("top secret") }
        val zipFile = File(tempFolder.root, "locked.zip")
        engine.compressToZip(listOf(f), zipFile, password = "correct-horse")

        val outDir = tempFolder.newFolder("out_enc")
        try {
            engine.extract(zipFile, outDir, password = null)
            fail("Expected PasswordRequired")
        } catch (_: ArchiveException.PasswordRequired) {
            // expected
        }

        try {
            engine.extract(zipFile, outDir, password = "wrong")
            fail("Expected WrongPassword")
        } catch (_: ArchiveException.WrongPassword) {
            // expected
        }

        val extracted = engine.extract(zipFile, outDir, password = "correct-horse")
        assertEquals(1, extracted)
        assertEquals("top secret", File(outDir, "secret.txt").readText())
    }

    @Test
    fun `zip slip traversal entry is blocked`() = runTest {
        val evilZip = File(tempFolder.root, "evil.zip")
        ZipOutputStream(evilZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("../../pwned.txt"))
            zos.write("bad".toByteArray())
            zos.closeEntry()
        }

        val outDir = tempFolder.newFolder("safe_out")
        try {
            engine.extract(evilZip, outDir)
            fail("Expected SecurityViolation for Zip Slip")
        } catch (e: ArchiveException.SecurityViolation) {
            assertTrue(e.message!!.contains("unsafe path", ignoreCase = true))
        }
    }

    @Test
    fun `archive bomb exceeding total byte limit is blocked`() = runTest {
        val payload = ByteArray(128 * 1024) { 0x41 }
        val bombZip = File(tempFolder.root, "bomb.zip")
        ZipOutputStream(bombZip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("big.bin"))
            zos.write(payload)
            zos.closeEntry()
        }

        val outDir = tempFolder.newFolder("bomb_out")
        try {
            engine.extract(
                bombZip,
                outDir,
                limits = ArchiveSecurityLimits(maxTotalBytes = 32 * 1024),
            )
            fail("Expected SecurityViolation for archive bomb")
        } catch (e: ArchiveException.SecurityViolation) {
            assertTrue(e.message!!.contains("bomb", ignoreCase = true))
        }
    }

    @Test
    fun `highly compressible archive extracts under default limits`() = runTest {
        val zip = zerosZip("sparse.zip", 40)
        val outDir = tempFolder.newFolder("sparse_out")
        assertEquals(1, engine.extract(zip, outDir))
        assertEquals(40L * 1024 * 1024, File(outDir, "zeros.bin").length())
    }

    @Test
    fun `extraction stops before filling the storage and removes the partial file`() = runTest {
        val zip = zerosZip("full.zip", 40)
        val outDir = tempFolder.newFolder("full_out")
        try {
            engine.extract(zip, outDir, limits = ArchiveSecurityLimits(minFreeBytes = Long.MAX_VALUE))
            fail("Expected OutOfSpace")
        } catch (_: ArchiveException.OutOfSpace) {
            // expected
        }
        assertFalse(File(outDir, "zeros.bin").exists())
    }

    private fun zerosZip(name: String, megabytes: Int): File {
        val zip = File(tempFolder.root, name)
        val chunk = ByteArray(1024 * 1024)
        ZipOutputStream(zip.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("zeros.bin"))
            repeat(megabytes) { zos.write(chunk) }
            zos.closeEntry()
        }
        return zip
    }

    @Test
    fun `zip round trip is byte identical and readable by strict streaming readers`() = runTest {
        val srcDir = tempFolder.newFolder("bytes")
        val random = Random(42)
        val photo = File(srcDir, "photo.jpg").apply { writeBytes(random.nextBytes(300_000)) }
        val text = File(srcDir, "notes/readme.txt").apply {
            parentFile?.mkdirs()
            writeText("line\n".repeat(20_000))
        }
        val blob = File(srcDir, "notes/deep/blob.bin").apply {
            parentFile?.mkdirs()
            writeBytes(random.nextBytes(700_000))
        }
        val empty = File(srcDir, "notes/empty.txt").apply { writeBytes(ByteArray(0)) }
        File(srcDir, "notes/emptyDir").mkdirs()

        val zip = File(tempFolder.newFolder("zipOut"), "bundle.zip")
        engine.compressToZip(listOf(photo, File(srcDir, "notes")), zip)

        val streamed = mutableMapOf<String, ByteArray>()
        ZipInputStream(zip.inputStream()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                streamed[e.name] = zis.readBytes()
            }
        }
        assertArrayEquals(photo.readBytes(), streamed["photo.jpg"])
        assertArrayEquals(text.readBytes(), streamed["notes/readme.txt"])
        assertArrayEquals(blob.readBytes(), streamed["notes/deep/blob.bin"])
        assertArrayEquals(ByteArray(0), streamed["notes/empty.txt"])
        assertTrue("notes/emptyDir/" in streamed)

        java.util.zip.ZipFile(zip).use { jdk ->
            assertEquals(ZipEntry.STORED, jdk.getEntry("photo.jpg").method)
            assertEquals(ZipEntry.DEFLATED, jdk.getEntry("notes/readme.txt").method)
            assertEquals(photo.lastModified() / 2000, jdk.getEntry("photo.jpg").time / 2000)
        }

        val outDir = tempFolder.newFolder("bytesOut")
        assertEquals(4, engine.extract(zip, outDir))
        assertArrayEquals(photo.readBytes(), File(outDir, "photo.jpg").readBytes())
        assertArrayEquals(blob.readBytes(), File(outDir, "notes/deep/blob.bin").readBytes())
        assertTrue(File(outDir, "notes/emptyDir").isDirectory)
    }

    @Test
    fun `aes zip is standard AES-256 and decrypts byte identical`() = runTest {
        val srcDir = tempFolder.newFolder("aesSrc")
        val random = Random(7)
        val photo = File(srcDir, "img.png").apply { writeBytes(random.nextBytes(200_000)) }
        val doc = File(srcDir, "doc.txt").apply { writeText("confidential ".repeat(5_000)) }
        val zip = File(tempFolder.root, "aes.zip")
        engine.compressToZip(listOf(photo, doc), zip, password = "s3cret")

        val reader = net.lingala.zip4j.ZipFile(zip, "s3cret".toCharArray())
        reader.use { z ->
            assertTrue(z.isEncrypted)
            z.fileHeaders.forEach { h ->
                assertEquals(net.lingala.zip4j.model.enums.EncryptionMethod.AES, h.encryptionMethod)
                assertEquals(net.lingala.zip4j.model.enums.AesKeyStrength.KEY_STRENGTH_256, h.aesExtraDataRecord.aesKeyStrength)
            }
            val outDir = tempFolder.newFolder("aesOut")
            z.extractAll(outDir.absolutePath)
            assertArrayEquals(photo.readBytes(), File(outDir, "img.png").readBytes())
            assertArrayEquals(doc.readBytes(), File(outDir, "doc.txt").readBytes())
        }

        val viaEngine = tempFolder.newFolder("aesEngineOut")
        assertEquals(2, engine.extract(zip, viaEngine, password = "s3cret"))
        assertArrayEquals(photo.readBytes(), File(viaEngine, "img.png").readBytes())
    }

    @Test
    fun `cancelling compression leaves no partial output and keeps the existing archive`() = runTest {
        val srcDir = tempFolder.newFolder("bigSrc")
        val big = File(srcDir, "big.bin").apply { writeBytes(Random(1).nextBytes(24 * 1024 * 1024)) }
        val outDir = tempFolder.newFolder("bigOut")
        val zip = File(outDir, "big.zip").apply { writeText("previous archive") }

        var progressCalls = 0
        val job = launch {
            val self = coroutineContext.job
            engine.compressToZip(listOf(big), zip) {
                progressCalls++
                self.cancel()
            }
        }
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(progressCalls >= 1)
        assertEquals(listOf("big.zip"), outDir.list()!!.toList())
        assertEquals("previous archive", zip.readText())
    }

    @Test
    fun `extract never overwrites existing files and accepts dot root entries`() = runTest {
        val tar = File(tempFolder.root, "dot.tar")
        TarArchiveOutputStream(tar.outputStream()).use { out ->
            out.putArchiveEntry(TarArchiveEntry("./"))
            out.closeArchiveEntry()
            val bytes = "from archive".toByteArray()
            out.putArchiveEntry(TarArchiveEntry("./keep.txt").apply { size = bytes.size.toLong() })
            out.write(bytes)
            out.closeArchiveEntry()
        }
        val outDir = tempFolder.newFolder("conflict")
        File(outDir, "keep.txt").writeText("user data")

        assertEquals(1, engine.extract(tar, outDir))
        assertEquals("user data", File(outDir, "keep.txt").readText())
        assertEquals("from archive", File(outDir, "keep (1).txt").readText())
    }

    @Test
    fun `extraction progress is throttled and ends with a final report`() = runTest {
        val zip = File(tempFolder.root, "many.zip")
        ZipOutputStream(zip.outputStream()).use { zos ->
            repeat(3_000) { i ->
                zos.putNextEntry(ZipEntry("d${i % 10}/f$i.txt"))
                zos.write("entry $i".toByteArray())
                zos.closeEntry()
            }
        }
        val reports = mutableListOf<ArchiveProgress>()
        val outDir = tempFolder.newFolder("manyOut")
        assertEquals(3_000, engine.extract(zip, outDir) { reports += it })
        assertTrue("expected throttled progress, got ${reports.size}", reports.size in 1..200)
        assertEquals(3_000, reports.last().processedEntries)
        assertEquals("entry 2999", File(outDir, "d9/f2999.txt").readText())
    }

    @Test
    fun `tar listing honours the entry cap and streams partial results`() = runTest {
        val tarGz = File(tempFolder.root, "listing.tar.gz")
        TarArchiveOutputStream(GzipCompressorOutputStream(tarGz.outputStream())).use { tar ->
            repeat(500) { i ->
                val data = "file $i".toByteArray()
                tar.putArchiveEntry(TarArchiveEntry("items/$i.txt").apply { size = data.size.toLong() })
                tar.write(data)
                tar.closeArchiveEntry()
            }
        }
        val partials = mutableListOf<ArchiveListingProgress>()
        val capped = engine.inspect(tarGz, maxEntries = 120) { partials += it }
        assertEquals(120, capped.entries.size)
        assertTrue(capped.isTruncated)
        assertTrue(partials.isNotEmpty())
        assertTrue(partials.all { it.totalBytes == tarGz.length() && it.bytesRead in 1..it.totalBytes })

        val full = engine.inspect(tarGz)
        assertEquals(500, full.entries.size)
        assertFalse(full.isTruncated)
    }

    @Test
    fun `tar gz extract works`() = runTest {
        val tarGz = File(tempFolder.root, "sample.tar.gz")
        val content = "tarball content".toByteArray()
        TarArchiveOutputStream(GzipCompressorOutputStream(tarGz.outputStream())).use { tar ->
            val entry = TarArchiveEntry("dir/note.txt").apply { size = content.size.toLong() }
            tar.putArchiveEntry(entry)
            tar.write(content)
            tar.closeArchiveEntry()
        }

        val outDir = tempFolder.newFolder("tar_out")
        val count = engine.extract(tarGz, outDir)
        assertEquals(1, count)
        assertEquals("tarball content", File(outDir, "dir/note.txt").readText())
    }
}
