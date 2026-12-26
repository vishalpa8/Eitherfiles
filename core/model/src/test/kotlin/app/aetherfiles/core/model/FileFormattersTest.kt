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
    fun formatBytes_roundsToOneDecimalAcrossUnitsAndExtremes() {
        val sep = java.text.DecimalFormatSymbols.getInstance().decimalSeparator
        val group = java.text.DecimalFormatSymbols.getInstance().groupingSeparator
        assertEquals("—", FileFormatters.formatBytes(-1L))
        assertEquals("1023 B", FileFormatters.formatBytes(1023L))
        assertEquals("1${sep}1 KB", FileFormatters.formatBytes(1126L))
        assertEquals("2 KB", FileFormatters.formatBytes(2047L))
        assertEquals("1${group}000 KB", FileFormatters.formatBytes(1000L * 1024L))
        assertEquals("1${group}024 KB", FileFormatters.formatBytes(1024L * 1024L - 1L))
        assertEquals("3${sep}7 GB", FileFormatters.formatBytes(3_972_844_749L))
        assertEquals("2 TB", FileFormatters.formatBytes(2L shl 40))
        assertEquals("8${group}388${group}608 TB", FileFormatters.formatBytes(Long.MAX_VALUE))
    }

    @Test
    fun formatBytes_isSafeAcrossThreads() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
        try {
            val symbols = java.text.DecimalFormatSymbols.getInstance()
            val results = (0 until 4_000).map { n ->
                val i = n % 1023 + 1
                pool.submit<Boolean> {
                    val whole = if (i >= 1000) "1${symbols.groupingSeparator}${"%03d".format(i % 1000)}" else "$i"
                    FileFormatters.formatBytes(i * 1_048_576L + 524_288L) == "$whole${symbols.decimalSeparator}5 MB"
                }
            }
            assertTrue(results.all { it.get() })
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun selectionTitle_namesTheFirstItemAndCountsTheRest() {
        assertEquals("Files", FileFormatters.selectionTitle(emptyList()))
        assertEquals("a.jpg", FileFormatters.selectionTitle(listOf("a.jpg")))
        assertEquals("a.jpg and 2 more", FileFormatters.selectionTitle(listOf("a.jpg", "b", "c")))
    }

    @Test
    fun generateUniqueName_predicateOverloadMatchesSetOverload() {
        val existing = setOf("a.txt", "a (1).txt", "a (2).txt")
        assertEquals("a (3).txt", FileFormatters.generateUniqueName("a.txt", false) { it in existing })
        assertEquals(
            FileFormatters.generateUniqueName("a.txt", false, existing),
            FileFormatters.generateUniqueName("a.txt", false) { it in existing },
        )
        assertEquals("v1.0 (1)", FileFormatters.generateUniqueName("v1.0", true) { it == "v1.0" })
        assertEquals(".env (1)", FileFormatters.generateUniqueName(".env", false) { it == ".env" })
    }

    @Test
    fun generateUniqueName_staysWithinTheNameLimit() {
        val bytes = { s: String -> s.toByteArray(Charsets.UTF_8).size }
        val longAscii = "a".repeat(251) + ".txt"
        val next = FileFormatters.generateUniqueName(longAscii, false) { it == longAscii }
        assertTrue(next, next.endsWith(" (1).txt") && bytes(next) <= 255)

        val longEmoji = "😀".repeat(63) + ".jpg"
        val emojiNext = FileFormatters.generateUniqueName(longEmoji, false) { it == longEmoji }
        assertTrue(emojiNext, emojiNext.endsWith(" (1).jpg") && bytes(emojiNext) <= 255)
        assertEquals(emojiNext.length, String(emojiNext.toByteArray(Charsets.UTF_8), Charsets.UTF_8).length)

        val longExt = "x." + "e".repeat(250)
        val extNext = FileFormatters.generateUniqueName(longExt, false) { it == longExt }
        assertTrue(extNext, extNext.endsWith(" (1)") && bytes(extNext) <= 255)

        assertEquals("short (2).txt", FileFormatters.numberedName("short", 2, ".txt"))
        assertEquals("a.pdf", FileFormatters.fitName("a", ".pdf"))
        assertTrue(bytes(FileFormatters.fitName("b".repeat(255), " (pages).pdf")) <= 255)
    }

    @Test
    fun uniqueSibling_probesDiskWithoutListing() {
        val dir = java.nio.file.Files.createTempDirectory("unique").toFile()
        try {
            assertEquals("new.pdf", FileFormatters.uniqueSibling(dir, "new.pdf", isDirectory = false).name)
            java.io.File(dir, "new.pdf").writeText("x")
            java.io.File(dir, "new (1).pdf").writeText("x")
            java.io.File(dir, "Folder").mkdirs()
            assertEquals("new (2).pdf", FileFormatters.uniqueSibling(dir, "new.pdf", isDirectory = false).name)
            assertEquals("Folder (1)", FileFormatters.uniqueSibling(dir, "Folder", isDirectory = true).name)
            assertEquals(dir, FileFormatters.uniqueSibling(dir, "Folder", isDirectory = true).parentFile)
        } finally {
            dir.deleteRecursively()
        }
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
    fun checkFileName_keepsNamesFromDiskExactly() {
        assertEquals("a ", FileFormatters.checkFileName("a ").getOrThrow())
        assertEquals(" lead.txt", FileFormatters.checkFileName(" lead.txt").getOrThrow())
        assertTrue(FileFormatters.checkFileName("   ").isFailure)
        assertTrue(FileFormatters.checkFileName("..").isFailure)
        assertEquals("a", FileFormatters.validateFileName("a ").getOrThrow())
    }

    @Test
    fun validateFileName_measuresTheLimitInUtf8Bytes() {
        assertTrue(FileFormatters.validateFileName("a".repeat(255)).isSuccess)
        assertTrue(FileFormatters.validateFileName("a".repeat(256)).isFailure)
        // 86 CJK characters are 258 bytes in UTF-8.
        assertTrue(FileFormatters.validateFileName("語".repeat(86)).isFailure)
        assertTrue(FileFormatters.validateFileName("語".repeat(85)).isSuccess)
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
