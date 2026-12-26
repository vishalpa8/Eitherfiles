package app.aetherfiles.feature.viewer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextContentTest {

    @Test
    fun `utf8 cut inside a multibyte character drops the partial character`() {
        val full = "abc€".toByteArray(Charsets.UTF_8)
        for (cut in 4 until full.size) {
            val decoded = TextDecoding.decode(full, cut, truncated = true)
            assertEquals("abc", decoded.text)
            assertFalse(decoded.text.contains('\uFFFD'))
        }
        assertEquals("abc€", TextDecoding.decode(full, full.size, truncated = true).text)
    }

    @Test
    fun `only text that saves back to the same bytes counts as exact`() {
        assertTrue(TextDecoding.decode("plain text €".toByteArray(Charsets.UTF_8)).isExact)
        assertTrue(TextDecoding.decode(ByteArray(0)).isExact)
        // "café" saved as Windows-1252 is not valid UTF-8; editing it would rewrite the é.
        val latin1 = byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte())
        assertFalse(TextDecoding.decode(latin1).isExact)
        val full = "abc".toByteArray(Charsets.UTF_8)
        assertFalse(TextDecoding.decode(full, full.size, truncated = true).isExact)
    }

    @Test
    fun `utf8 cut inside a four byte emoji keeps preceding text`() {
        val full = "hi😀".toByteArray(Charsets.UTF_8)
        assertEquals("hi", TextDecoding.decode(full, full.size - 1, truncated = true).text)
        assertEquals("hi😀", TextDecoding.decode(full).text)
    }

    @Test
    fun `boms select the charset and are stripped`() {
        val utf8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "héllo".toByteArray(Charsets.UTF_8)
        TextDecoding.decode(utf8).let {
            assertEquals("héllo", it.text)
            assertEquals(Charsets.UTF_8, it.charset)
            assertEquals(3, it.bom.size)
        }

        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Grüße".toByteArray(Charsets.UTF_16LE)
        TextDecoding.decode(le).let {
            assertEquals("Grüße", it.text)
            assertEquals(Charsets.UTF_16LE, it.charset)
            assertArrayEquals(byteArrayOf(0xFF.toByte(), 0xFE.toByte()), it.bom)
        }

        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Grüße".toByteArray(Charsets.UTF_16BE)
        assertEquals("Grüße", TextDecoding.decode(be).text)
    }

    @Test
    fun `bomless utf16 is detected and cuts keep code units and surrogates whole`() {
        val text = "plain ascii log line 😀"
        val le = text.toByteArray(Charsets.UTF_16LE)
        assertEquals(Charsets.UTF_16LE, TextDecoding.decode(le).charset)
        assertEquals(text, TextDecoding.decode(le).text)

        assertEquals(text.dropLast(2), TextDecoding.decode(le, le.size - 1, truncated = true).text)
        assertEquals(text.dropLast(2), TextDecoding.decode(le, le.size - 2, truncated = true).text)
    }

    @Test
    fun `plain utf8 stays utf8`() {
        val decoded = TextDecoding.decode("{\"ok\": true}".toByteArray())
        assertEquals(Charsets.UTF_8, decoded.charset)
        assertEquals(0, decoded.bom.size)
    }

    @Test
    fun `lines split on lf and crlf and very long lines are chunked`() {
        assertEquals(listOf("a", "b", "", "c"), TextLines.splitForDisplay("a\r\nb\n\nc"))
        assertEquals(listOf("x", ""), TextLines.splitForDisplay("x\n"))
        assertEquals(listOf(""), TextLines.splitForDisplay(""))

        val long = "y".repeat(10_001)
        val chunks = TextLines.splitForDisplay(long, maxLineChars = 4_000)
        assertEquals(listOf(4_000, 4_000, 2_001), chunks.map { it.length })
        assertEquals(long, chunks.joinToString(""))
    }

    @Test
    fun `chunking never splits a surrogate pair`() {
        val text = "a".repeat(3) + "😀" + "b"
        val chunks = TextLines.splitForDisplay(text, maxLineChars = 4)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.none { it.isNotEmpty() && it.last().isHighSurrogate() })
    }

    @Test
    fun `hostile bytes always open read-only instead of being rewritten on save`() {
        val binary = kotlin.random.Random(3).nextBytes(8192)
        assertFalse(TextDecoding.decode(binary).isExact)

        val loneSurrogate = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x3D, 0xD8.toByte(), 0x41, 0x00)
        assertFalse(TextDecoding.decode(loneSurrogate).isExact)

        val overlong = byteArrayOf(0x61, 0xC0.toByte(), 0x80.toByte(), 0x62)
        assertFalse(TextDecoding.decode(overlong).isExact)

        val oddUtf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41, 0x00, 0x42)
        assertFalse(TextDecoding.decode(oddUtf16).isExact)

        val cutBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte())
        assertFalse(TextDecoding.decode(cutBom).isExact)
    }

    @Test
    fun `valid but odd text stays exact so saving keeps every byte`() {
        val withNul = "a\u0000b\r\nc\rd".toByteArray(Charsets.UTF_8)
        TextDecoding.decode(withNul).let { assertTrue(it.isExact); assertEquals("a\u0000b\r\nc\rd", it.text) }

        val bomOnly = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        TextDecoding.decode(bomOnly).let { assertTrue(it.isExact); assertEquals("", it.text); assertEquals(3, it.bom.size) }

        val mixed = "English, Ελληνικά, 日本語, עברית, 🇮🇳".toByteArray(Charsets.UTF_8)
        assertTrue(TextDecoding.decode(mixed).isExact)
    }

    @Test
    fun `find is case insensitive per line and capped`() {
        val lines = listOf("Foo foo", "bar", "FOO")
        val matches = TextLines.findMatches(lines, "foo")
        assertArrayEquals(intArrayOf(0, 4), matches[0])
        assertEquals(null, matches[1])
        assertArrayEquals(intArrayOf(0), matches[2])

        val many = List(100) { "aaaa" }
        val capped = TextLines.findMatches(many, "a", maxMatches = 10)
        assertEquals(10, capped.values.sumOf { it.size })
        assertTrue(TextLines.findMatches(lines, "").isEmpty())
    }
}
