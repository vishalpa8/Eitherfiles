package app.aetherfiles.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileFormattersTest {

    @Test
    fun formatBytes_handlesBoundariesCleanly() {
        assertEquals("0 B", FileFormatters.formatBytes(0L))
        assertEquals("512 B", FileFormatters.formatBytes(512L))
        assertEquals("1 KB", FileFormatters.formatBytes(1024L))
        assertEquals("1.5 MB", FileFormatters.formatBytes(1024L * 1024L + 512L * 1024L))
    }

    @Test
    fun validateFileName_rejectsTraversalAndControlCharacters() {
        assertTrue(FileFormatters.validateFileName("").isFailure)
        assertTrue(FileFormatters.validateFileName("   ").isFailure)
        assertTrue(FileFormatters.validateFileName(".").isFailure)
        assertTrue(FileFormatters.validateFileName("..").isFailure)
        assertTrue(FileFormatters.validateFileName("foo/bar").isFailure)
        assertTrue(FileFormatters.validateFileName("foo\\bar").isFailure)
        assertTrue(FileFormatters.validateFileName("bad\u0000name").isFailure)

        assertEquals("résumé_2026.pdf", FileFormatters.validateFileName("  résumé_2026.pdf  ").getOrThrow())
        assertEquals("日本語ファイル.txt", FileFormatters.validateFileName("日本語ファイル.txt").getOrThrow())
    }

    @Test
    fun generateUniqueName_incrementsCleanlyWithoutBreakingExtensions() {
        val existing = setOf("report.pdf", "report (1).pdf", "archive.tar.gz", "Photos")
        assertEquals("report (2).pdf", FileFormatters.generateUniqueName("report.pdf", false, existing))
        assertEquals("archive.tar (1).gz", FileFormatters.generateUniqueName("archive.tar.gz", false, existing))
        assertEquals("Photos (1)", FileFormatters.generateUniqueName("Photos", true, existing))
        assertEquals("fresh.txt", FileFormatters.generateUniqueName("fresh.txt", false, existing))
    }

    @Test
    fun sortEntries_keepsFoldersFirstAndRespectsFieldAndDirection() {
        val entries = listOf(
            sampleEntry("zeta.txt", isDir = false, size = 100),
            sampleEntry("Docs", isDir = true, size = 0),
            sampleEntry("alpha.pdf", isDir = false, size = 500),
            sampleEntry("Archive", isDir = true, size = 0),
        )

        val byNameAsc = FileFormatters.sortEntries(entries, SortSpec(SortField.NAME, SortDirection.ASCENDING, foldersFirst = true))
        assertEquals(listOf("Archive", "Docs", "alpha.pdf", "zeta.txt"), byNameAsc.map { it.name })

        val bySizeDesc = FileFormatters.sortEntries(entries, SortSpec(SortField.SIZE, SortDirection.DESCENDING, foldersFirst = false))
        assertEquals("alpha.pdf", bySizeDesc.first().name)
    }

    @Test
    fun matchesFilter_evaluatesQueryCategoryExtensionSizeAndHidden() {
        val hiddenDoc = sampleEntry(".secret.pdf", isDir = false, size = 2048, isHidden = true)
        val normalPdf = sampleEntry("Invoice_2026.pdf", isDir = false, size = 4096, isHidden = false)

        assertFalse(FileFormatters.matchesFilter(hiddenDoc, FilterSpec(showHidden = false)))
        assertTrue(FileFormatters.matchesFilter(hiddenDoc, FilterSpec(showHidden = true, extension = "pdf")))
        assertTrue(
            FileFormatters.matchesFilter(
                normalPdf,
                FilterSpec(query = "invoice", category = FileCategory.DOCUMENTS, minSizeBytes = 1024),
            ),
        )
        assertFalse(
            FileFormatters.matchesFilter(
                normalPdf,
                FilterSpec(minSizeBytes = 10_000),
            ),
        )
    }

    private fun sampleEntry(
        name: String,
        isDir: Boolean,
        size: Long,
        isHidden: Boolean = false,
    ): FileEntry {
        val ext = FileFormatters.extractExtension(name, isDir)
        return FileEntry(
            reference = StorageReference("local", "/tmp/$name", "/tmp/$name"),
            name = name,
            parentReference = StorageReference("local", "/tmp", "/tmp"),
            isDirectory = isDir,
            sizeBytes = size,
            lastModifiedEpochMs = 1_700_000_000_000L,
            mimeType = if (ext == "pdf") "application/pdf" else null,
            extension = ext,
            category = FileFormatters.classifyCategory(isDir, ext, if (ext == "pdf") "application/pdf" else null),
            isHidden = isHidden,
        )
    }
}
