package app.aetherfiles.core.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class PageRangeParserTest {

    @Test
    fun `parses single pages, ranges, and reversed ranges`() {
        assertEquals(listOf(1, 2, 3, 5, 8, 7), PageRangeParser.parse("1-3, 5, 8-7", totalPages = 10))
    }

    @Test
    fun `rejects out of range pages`() {
        try {
            PageRangeParser.parse("1-12", totalPages = 10)
            fail("Expected InvalidPages")
        } catch (_: PdfException.InvalidPages) {
            // expected
        }
    }

    @Test
    fun `rejects blank input`() {
        try {
            PageRangeParser.parse("   ", totalPages = 5)
            fail("Expected InvalidPages")
        } catch (_: PdfException.InvalidPages) {
            // expected
        }
    }

    @Test
    fun `rejects range that expands past page cap`() {
        val hugeSpec = List(200) { "1-100" }.joinToString(",")
        try {
            PageRangeParser.parse(hugeSpec, totalPages = 100)
            fail("Expected InvalidPages")
        } catch (_: PdfException.InvalidPages) {
            // expected
        }
    }
}
