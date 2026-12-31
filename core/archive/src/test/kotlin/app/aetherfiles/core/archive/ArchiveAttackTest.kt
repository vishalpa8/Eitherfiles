package app.aetherfiles.core.archive

import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.minutes
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Hostile and malformed archives: each must either extract correctly or fail cleanly, never write outside. */
class ArchiveAttackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val engine = ArchiveEngine()

    @Test
    fun `duplicate zip entries keep their own content`() = runTest {
        val zip = rawZip("dups.zip", "a.txt" to "first", "a.txt" to "second")
        val out = tempFolder.newFolder("dups_out")
        assertEquals(2, engine.extract(zip, out))
        val contents = out.listFiles()!!.map { it.readText() }.sorted()
        assertEquals(listOf("first", "second"), contents)
    }

    @Test
    fun `compressing two sources with the same name keeps both`() = runTest {
        val a = File(tempFolder.newFolder("one"), "same.txt").apply { writeText("from one") }
        val b = File(tempFolder.newFolder("two"), "same.txt").apply { writeText("from two") }
        val zip = File(tempFolder.root, "same.zip")
        engine.compressToZip(listOf(a, b), zip)
        val out = tempFolder.newFolder("same_out")
        assertEquals(2, engine.extract(zip, out))
        assertEquals(listOf("from one", "from two"), out.listFiles()!!.map { it.readText() }.sorted())
    }

    @Test
    fun `archive file and folder with the same name both survive`() = runTest {
        val zip = rawZip("clash.zip", "docs" to "a file called docs", "docs/readme.txt" to "inside docs")
        val out = tempFolder.newFolder("clash_out")
        assertEquals(2, engine.extract(zip, out))
        val all = out.walkTopDown().filter { it.isFile }.map { it.readText() }.sorted().toList()
        assertEquals(listOf("a file called docs", "inside docs"), all)
    }

    @Test
    fun `existing file in the destination doesn't block an archive folder of that name`() = runTest {
        val zip = rawZip("folder.zip", "photos/1.txt" to "one")
        val out = tempFolder.newFolder("existing_out")
        File(out, "photos").writeText("user's own file")
        assertEquals(1, engine.extract(zip, out))
        assertEquals("user's own file", File(out, "photos").readText())
        assertEquals(listOf("one"), out.walkTopDown().filter { it.isFile && it.name == "1.txt" }.map { it.readText() }.toList())
    }

    @Test
    fun `traversal in every spelling stays inside the destination`() = runTest {
        val names = listOf("../../evil1.txt", "..\\..\\evil2.txt", "a/../../evil3.txt", "./../evil4.txt")
        for ((i, name) in names.withIndex()) {
            val zip = rawZip("t$i.zip", name to "x")
            val out = tempFolder.newFolder("t_out$i")
            try {
                engine.extract(zip, out)
                fail("$name was extracted")
            } catch (_: ArchiveException.SecurityViolation) {
            }
        }
        assertTrue(tempFolder.root.walkTopDown().none { it.name.startsWith("evil") })
    }

    @Test
    fun `absolute and dotted paths are contained`() = runTest {
        val zip = rawZip("abs.zip", "/abs/evil.txt" to "x", "a/../b.txt" to "y", "./c.txt" to "z")
        val out = tempFolder.newFolder("abs_out")
        assertEquals(3, engine.extract(zip, out))
        assertEquals("x", File(out, "abs/evil.txt").readText())
        assertEquals("y", File(out, "b.txt").readText())
        assertEquals("z", File(out, "c.txt").readText())
    }

    @Test
    fun `tar symlink then a file through it never escapes`() = runTest {
        val tar = File(tempFolder.root, "link.tar")
        val outside = tempFolder.newFolder("outside")
        TarArchiveOutputStream(tar.outputStream()).use { t ->
            t.putArchiveEntry(TarArchiveEntry("link", TarArchiveEntry.LF_SYMLINK).apply { linkName = outside.absolutePath })
            t.closeArchiveEntry()
            val data = "pwned".toByteArray()
            t.putArchiveEntry(TarArchiveEntry("link/escaped.txt").apply { size = data.size.toLong() })
            t.write(data)
            t.closeArchiveEntry()
        }
        val out = tempFolder.newFolder("link_out")
        engine.extract(tar, out)
        assertFalse(File(outside, "escaped.txt").exists())
    }

    @Test
    fun `7z traversal is blocked`() = runTest {
        val sz = File(tempFolder.root, "evil.7z")
        SevenZOutputFile(sz).use { out ->
            val entry = out.createArchiveEntry(tempFolder.newFile("src.txt").apply { writeText("x") }, "../../evil7z.txt")
            out.putArchiveEntry(entry)
            out.write("x".toByteArray())
            out.closeArchiveEntry()
        }
        val out = tempFolder.newFolder("sz_out")
        try {
            engine.extract(sz, out)
            fail("7z traversal extracted")
        } catch (_: ArchiveException) {
        }
        assertTrue(tempFolder.root.walkTopDown().none { it.name == "evil7z.txt" })
    }

    @Test
    fun `empty, garbage and truncated archives fail with an archive error and leave nothing behind`() = runTest {
        val good = rawZip("good.zip", "big.bin" to "A".repeat(200_000), "small.txt" to "s")
        val goodTgz = File(tempFolder.root, "good.tar.gz").also { f ->
            TarArchiveOutputStream(GzipCompressorOutputStream(f.outputStream())).use { t ->
                val data = ByteArray(300_000) { (it % 7).toByte() }
                t.putArchiveEntry(TarArchiveEntry("data.bin").apply { size = data.size.toLong() })
                t.write(data)
                t.closeArchiveEntry()
            }
        }
        val cases = mapOf(
            "empty.zip" to ByteArray(0),
            "empty.7z" to ByteArray(0),
            "empty.tar.gz" to ByteArray(0),
            "empty.gz" to ByteArray(0),
            "garbage.zip" to ByteArray(4096) { (it * 31).toByte() },
            "garbage.7z" to ByteArray(4096) { (it * 31).toByte() },
            "garbage.tar.xz" to ByteArray(4096) { (it * 31).toByte() },
            "half.zip" to good.readBytes().copyOf(good.length().toInt() / 2),
            "half.tar.gz" to goodTgz.readBytes().copyOf(goodTgz.length().toInt() / 2),
        )
        val failures = mutableListOf<String>()
        for ((name, bytes) in cases) {
            val f = File(tempFolder.root, name).apply { writeBytes(bytes) }
            val out = tempFolder.newFolder("bad_$name")
            for (op in listOf("inspect", "extract")) {
                try {
                    if (op == "inspect") engine.inspect(f) else engine.extract(f, out)
                    if (op == "extract") failures += "$name: extract succeeded with ${out.walkTopDown().count { it.isFile }} files"
                } catch (e: ArchiveException) {
                    // expected
                } catch (e: Throwable) {
                    failures += "$name $op: ${e.javaClass.simpleName}: ${e.message}"
                }
            }
            val leftovers = out.walkTopDown().filter { it.isFile }.map { "${it.name}=${it.length()}" }.toList()
            if (leftovers.isNotEmpty()) failures += "$name left $leftovers"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun `an entry name the file system refuses doesn't abort the rest`() = runTest {
        val zip = rawZip("long.zip", "ok1.txt" to "1", "${"n".repeat(300)}.txt" to "long", "ok2.txt" to "2")
        val out = tempFolder.newFolder("long_out")
        engine.extract(zip, out)
        assertEquals("1", File(out, "ok1.txt").readText())
        assertEquals("2", File(out, "ok2.txt").readText())
    }

    @Test
    fun `zip with a huge declared entry count but no entries is handled`() = runTest {
        val zip = rawZip("ok.zip", "a.txt" to "a")
        // Patch the end-of-central-directory entry counts to 65535.
        RandomAccessFile(zip, "rw").use { raf ->
            val len = raf.length()
            raf.seek(len - 22 + 8)
            raf.write(byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte()))
        }
        val out = tempFolder.newFolder("eocd_out")
        try {
            engine.inspect(zip)
            engine.extract(zip, out)
        } catch (_: ArchiveException) {
        }
    }

    @Test
    fun `a damaged stored entry is refused instead of extracted corrupt`() = runTest {
        val payload = "PHOTO-BYTES-".repeat(50).toByteArray()
        val zip = File(tempFolder.root, "bitrot.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(
                ZipEntry("photo.jpg").apply {
                    method = ZipEntry.STORED
                    size = payload.size.toLong()
                    crc = java.util.zip.CRC32().apply { update(payload) }.value
                },
            )
            z.write(payload)
            z.closeEntry()
        }
        val bytes = zip.readBytes()
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("PHOTO-BYTES-") + 100
        bytes[at] = (bytes[at].toInt() xor 0x01).toByte()
        zip.writeBytes(bytes)

        val out = tempFolder.newFolder("bitrot_out")
        try {
            engine.extract(zip, out)
            fail("A damaged entry must not extract")
        } catch (_: ArchiveException) {
        }
        assertFalse(File(out, "photo.jpg").exists())
    }

    @Test
    fun `50 thousand entries list and extract within limits`() = runTest(timeout = 5.minutes) {
        val zip = File(tempFolder.root, "many.zip")
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            repeat(50_000) { i ->
                z.putNextEntry(ZipEntry("d${i % 100}/f$i"))
                z.closeEntry()
            }
        }
        val listed = engine.inspect(zip, maxEntries = 20_000)
        assertEquals(20_000, listed.entries.size)
        assertTrue(listed.isTruncated)
        val started = System.nanoTime()
        val out = tempFolder.newFolder("many_out")
        assertEquals(50_000, engine.extract(zip, out))
        val seconds = (System.nanoTime() - started) / 1e9
        println("50k entries extracted in %.1f s".format(seconds))
    }

    /** Written with Commons Compress, which (unlike java.util.zip) allows duplicate and hostile names. */
    private fun rawZip(name: String, vararg entries: Pair<String, String>): File {
        val zip = File(tempFolder.root, name)
        ZipArchiveOutputStream(zip).use { z ->
            for ((entryName, text) in entries) {
                z.putArchiveEntry(ZipArchiveEntry(entryName))
                z.write(text.toByteArray())
                z.closeArchiveEntry()
            }
        }
        return zip
    }
}
