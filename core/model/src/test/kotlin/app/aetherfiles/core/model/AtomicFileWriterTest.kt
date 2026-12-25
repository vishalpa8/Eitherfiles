package app.aetherfiles.core.model

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class AtomicFileWriterTest {

    private val dir: File = Files.createTempDirectory("atomic").toFile()

    @After
    fun cleanUp() {
        dir.deleteRecursively()
    }

    @Test
    fun write_replacesExistingTargetAndLeavesNoPartFile() {
        val target = File(dir, "notes.txt").apply { writeText("old") }
        AtomicFileWriter.write(target) { part -> part.writeText("new") }
        assertEquals("new", target.readText())
        assertEquals(listOf("notes.txt"), dir.list()!!.toList())
    }

    @Test
    fun write_createsMissingParentFolders() {
        val target = File(dir, "a/b/out.bin")
        AtomicFileWriter.write(target) { part -> part.writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(target.readBytes().contentEquals(byteArrayOf(1, 2, 3)))
    }

    @Test
    fun write_failureKeepsOriginalUntouched() {
        val target = File(dir, "keep.txt").apply { writeText("original") }
        try {
            AtomicFileWriter.write(target) { part ->
                part.writeText("half-written")
                throw IOException("disk full")
            }
            fail("Expected IOException")
        } catch (_: IOException) {
            // expected
        }
        assertEquals("original", target.readText())
        assertEquals(listOf("keep.txt"), dir.list()!!.toList())
    }

    @Test
    fun write_withoutOutputFailsAndDoesNotCreateTarget() {
        val target = File(dir, "never.txt")
        try {
            AtomicFileWriter.write(target) { }
            fail("Expected IOException")
        } catch (_: IOException) {
            // expected
        }
        assertFalse(target.exists())
    }
}
