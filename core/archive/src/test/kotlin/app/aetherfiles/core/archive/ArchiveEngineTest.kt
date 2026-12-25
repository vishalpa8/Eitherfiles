package app.aetherfiles.core.archive

import kotlinx.coroutines.test.runTest
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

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
