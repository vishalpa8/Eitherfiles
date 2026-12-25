package app.aetherfiles.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRenamePlannerTest {

    private fun file(name: String) = FileEntry(
        reference = StorageReference("local", "/root/$name", "/root/$name"),
        name = name,
        parentReference = null,
        isDirectory = false,
        sizeBytes = 1L,
        lastModifiedEpochMs = 0L,
        mimeType = null,
        extension = FileFormatters.extractExtension(name, false),
        category = FileCategory.OTHER,
        isHidden = false,
    )

    @Test
    fun `numbering pads and keeps extensions`() {
        val entries = (1..10).map { file("IMG_$it.jpg") }
        val plan = BatchRenamePlanner.plan(
            entries,
            BatchRenameRule(find = "IMG_", replace = "Trip ", addNumbers = true),
            entries.map { it.name }.toSet(),
        )
        assertEquals("Trip 1 01.jpg", plan.first().newName)
        assertEquals("Trip 10 10.jpg", plan.last().newName)
        assertTrue(plan.all { it.problem == null })
    }

    @Test
    fun `prefix and suffix wrap the stem only`() {
        val plan = BatchRenamePlanner.plan(
            listOf(file("report.pdf")),
            BatchRenameRule(prefix = "2026 ", suffix = " final"),
            setOf("report.pdf"),
        )
        assertEquals("2026 report final.pdf", plan.single().newName)
        assertNull(plan.single().problem)
    }

    @Test
    fun `collisions are flagged case-insensitively`() {
        val entries = listOf(file("a.txt"), file("b.txt"))
        val plan = BatchRenamePlanner.plan(
            entries,
            BatchRenameRule(find = "a", replace = "C"),
            setOf("a.txt", "b.txt", "c.txt"),
        )
        assertEquals("Already exists in this folder", plan.first().problem)
        assertNull(plan.last().problem)
    }

    @Test
    fun `identical new names are flagged`() {
        val entries = listOf(file("x1.txt"), file("x2.txt"))
        val plan = BatchRenamePlanner.plan(
            entries,
            BatchRenameRule(find = "x", replace = "y").copy(find = "1", replace = "2"),
            entries.map { it.name }.toSet(),
        )
        assertTrue(plan.first().problem != null)
    }
}
