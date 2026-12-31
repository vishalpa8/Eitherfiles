package app.aetherfiles.core.storage.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.concurrent.thread

class DiagnosticsFileTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun log(maxEntries: Int = 200, maxBytes: Long = 256 * 1024L): Pair<DiagnosticsFile, File> {
        val file = File(temp.root, "nested/dir/diagnostics.log")
        return DiagnosticsFile(file, maxEntries, maxBytes) to file
    }

    @Test
    fun entriesReadBackNewestFirst() {
        val (log, _) = log()
        log.add(DiagnosticEntry(1L, "crash", "first"))
        log.add(DiagnosticEntry(2L, "operation", "second", "detail"))
        assertEquals(
            listOf(DiagnosticEntry(2L, "operation", "second", "detail"), DiagnosticEntry(1L, "crash", "first")),
            log.read(),
        )
    }

    @Test
    fun anEmptyOrMissingLogReadsAsNothing() {
        val (log, file) = log()
        assertTrue(log.read().isEmpty())
        log.add(DiagnosticEntry(1L, "crash", "x"))
        log.clear()
        assertFalse(file.exists())
        assertTrue(log.read().isEmpty())
    }

    @Test
    fun tabsNewlinesAndBackslashesSurvive() {
        val (log, _) = log()
        val tricky = DiagnosticEntry(5L, "crash", "a\tb\\c\nd\re", "at x\n\tat y\\z")
        log.add(tricky)
        assertEquals(listOf(tricky), log.read())
        // One entry stays one line, whatever it contains.
        assertEquals(1, File(temp.root, "nested/dir/diagnostics.log").readLines().size)
    }

    @Test
    fun aLineCutOffByACrashIsSkipped() {
        val (log, file) = log()
        log.add(DiagnosticEntry(1L, "crash", "kept"))
        file.appendText("2\tcrash\tcut off mid-esc\\")
        file.appendText("\n3\tonly two fields\n")
        file.appendText("not-a-number\tcrash\tx\ty\n")
        file.appendText("4\tcrash\tbad escape \\q\t\n")
        log.add(DiagnosticEntry(5L, "operation", "also kept"))
        assertEquals(listOf("also kept", "kept"), log.read().map { it.message })
    }

    @Test
    fun onlyTheNewestEntriesAreShown() {
        val (log, _) = log(maxEntries = 3)
        (1..10).forEach { log.add(DiagnosticEntry(it.toLong(), "operation", "e$it")) }
        assertEquals(listOf("e10", "e9", "e8"), log.read().map { it.message })
    }

    @Test
    fun theFileIsCutDownOnceItOutgrowsItsLimit() {
        val (log, file) = log(maxBytes = 4_000L)
        repeat(200) { log.add(DiagnosticEntry(it.toLong(), "operation", "entry number $it with some text")) }
        assertTrue("file is ${file.length()} bytes", file.length() <= 4_000L)
        val entries = log.read()
        assertEquals("entry number 199 with some text", entries.first().message)
        // Newest first and in order, with nothing invented or repeated.
        assertEquals(entries.map { it.timeMs }.sortedDescending(), entries.map { it.timeMs })
        assertEquals(entries.size, entries.map { it.timeMs }.toSet().size)
        assertFalse(File(file.parentFile, file.name + ".tmp").exists())
    }

    @Test
    fun longTextIsShortenedRatherThanFillingTheLog() {
        val (log, _) = log()
        log.add(DiagnosticEntry(1L, "crash", "m".repeat(5_000), "d".repeat(50_000)))
        val entry = log.read().single()
        assertEquals(DiagnosticsFile.MAX_MESSAGE_CHARS, entry.message.length)
        assertEquals(DiagnosticsFile.MAX_DETAIL_CHARS, entry.detail.length)
    }

    @Test
    fun writersOnSeveralThreadsDoNotCorruptTheLog() {
        val (log, _) = log(maxBytes = 20_000L)
        val threads = (1..8).map { t ->
            thread { repeat(100) { log.add(DiagnosticEntry(t * 1_000L + it, "operation", "thread $t entry $it")) } }
        }
        threads.forEach { it.join() }
        val entries = log.read()
        assertTrue(entries.isNotEmpty())
        assertTrue(entries.all { it.message.startsWith("thread ") })
    }

    @Test
    fun theReportFitsItsLimitAndSaysWhatWasLeftOut() {
        val entries = (1..100).map { DiagnosticEntry(it.toLong(), "operation", "failure $it", "x".repeat(500)) }
        val report = DiagnosticsLog.formatReport("Header\n", entries, maxChars = 5_000)
        assertTrue(report.length <= 5_100)
        assertTrue(report.startsWith("Header\n"))
        assertTrue(report.contains("failure 1"))
        assertTrue(report.contains("older entries left out"))
        assertEquals("Header\n\nNo problems recorded.\n", DiagnosticsLog.formatReport("Header\n", emptyList(), 5_000))
    }
}
