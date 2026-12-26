package app.aetherfiles.feature.viewer

import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** [isExact] is false when saving [text] back would not reproduce the original bytes (invalid or cut-off input). */
internal class DecodedText(val text: String, val charset: Charset, val bom: ByteArray, val isExact: Boolean = true)

internal object TextDecoding {
    private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    private val UTF32LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)
    private val UTF32BE_BOM = byteArrayOf(0x00, 0x00, 0xFE.toByte(), 0xFF.toByte())
    private val UTF16LE_BOM = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
    private val UTF16BE_BOM = byteArrayOf(0xFE.toByte(), 0xFF.toByte())
    private const val SNIFF_BYTES = 4096

    /**
     * Decodes the first [length] bytes of [bytes]. When [truncated], a multi-byte character or
     * surrogate pair split by the cut is dropped instead of becoming a replacement character.
     */
    fun decode(bytes: ByteArray, length: Int = bytes.size, truncated: Boolean = false): DecodedText {
        val (charset, bom) = detect(bytes, length)
        val start = bom.size
        var end = length
        if (truncated) {
            end = when (charset) {
                Charsets.UTF_8 -> utf8SafeEnd(bytes, start, end)
                Charsets.UTF_32LE, Charsets.UTF_32BE -> end - (end - start) % 4
                else -> utf16SafeEnd(bytes, start, end, charset)
            }
        }
        val count = (end - start).coerceAtLeast(0)
        val text = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
            .decode(ByteBuffer.wrap(bytes, start, count))
            .toString()
        val isExact = !truncated && end == length && roundTrips(text, charset, bytes, start, count)
        return DecodedText(text, charset, bom, isExact)
    }

    private fun roundTrips(text: String, charset: Charset, bytes: ByteArray, start: Int, count: Int): Boolean {
        val encoded = text.toByteArray(charset)
        if (encoded.size != count) return false
        for (i in 0 until count) if (encoded[i] != bytes[start + i]) return false
        return true
    }

    private fun detect(bytes: ByteArray, length: Int): Pair<Charset, ByteArray> {
        fun startsWith(prefix: ByteArray) = length >= prefix.size && prefix.indices.all { bytes[it] == prefix[it] }
        return when {
            startsWith(UTF8_BOM) -> Charsets.UTF_8 to UTF8_BOM
            startsWith(UTF32LE_BOM) -> Charsets.UTF_32LE to UTF32LE_BOM
            startsWith(UTF32BE_BOM) -> Charsets.UTF_32BE to UTF32BE_BOM
            startsWith(UTF16LE_BOM) -> Charsets.UTF_16LE to UTF16LE_BOM
            startsWith(UTF16BE_BOM) -> Charsets.UTF_16BE to UTF16BE_BOM
            else -> sniffUtf16(bytes, length) to ByteArray(0)
        }
    }

    /** BOM-less UTF-16 shows up as NUL bytes in every other position for mostly-Latin text. */
    private fun sniffUtf16(bytes: ByteArray, length: Int): Charset {
        val pairs = minOf(length, SNIFF_BYTES) / 2
        if (pairs < 4) return Charsets.UTF_8
        var evenZeros = 0
        var oddZeros = 0
        for (i in 0 until pairs) {
            if (bytes[2 * i] == 0.toByte()) evenZeros++
            if (bytes[2 * i + 1] == 0.toByte()) oddZeros++
        }
        return when {
            oddZeros * 10 >= pairs * 4 && evenZeros * 20 < pairs -> Charsets.UTF_16LE
            evenZeros * 10 >= pairs * 4 && oddZeros * 20 < pairs -> Charsets.UTF_16BE
            else -> Charsets.UTF_8
        }
    }

    private fun utf8SafeEnd(bytes: ByteArray, start: Int, end: Int): Int {
        if (end <= start) return end
        var lead = end - 1
        while (lead > start && end - lead < 4 && (bytes[lead].toInt() and 0xC0) == 0x80) lead--
        val b = bytes[lead].toInt() and 0xFF
        val needed = when {
            b < 0x80 -> 1
            b and 0xE0 == 0xC0 -> 2
            b and 0xF0 == 0xE0 -> 3
            b and 0xF8 == 0xF0 -> 4
            else -> 1
        }
        return if (lead + needed > end) lead else end
    }

    private fun utf16SafeEnd(bytes: ByteArray, start: Int, end: Int, charset: Charset): Int {
        var safe = end - (end - start) % 2
        if (safe - start >= 2) {
            val hi = bytes[safe - 2].toInt() and 0xFF
            val lo = bytes[safe - 1].toInt() and 0xFF
            val unit = if (charset == Charsets.UTF_16LE) (lo shl 8) or hi else (hi shl 8) or lo
            if (unit in 0xD800..0xDBFF) safe -= 2
        }
        return safe
    }
}

internal object TextLines {
    const val MAX_DISPLAY_LINE_CHARS = 4_000
    const val MAX_HIGHLIGHTS = 1_000

    /** Splits on line breaks and chops very long lines so no single text layout gets huge. */
    fun splitForDisplay(text: String, maxLineChars: Int = MAX_DISPLAY_LINE_CHARS): List<String> {
        val out = ArrayList<String>(text.length / 40 + 1)
        var lineStart = 0
        while (true) {
            val newline = text.indexOf('\n', lineStart)
            val lineEnd = if (newline < 0) text.length else newline
            val contentEnd = if (lineEnd > lineStart && text[lineEnd - 1] == '\r') lineEnd - 1 else lineEnd
            if (contentEnd - lineStart <= maxLineChars) {
                out += text.substring(lineStart, contentEnd)
            } else {
                var chunk = lineStart
                while (chunk < contentEnd) {
                    var chunkEnd = minOf(chunk + maxLineChars, contentEnd)
                    if (chunkEnd < contentEnd && text[chunkEnd - 1].isHighSurrogate()) chunkEnd--
                    out += text.substring(chunk, chunkEnd)
                    chunk = chunkEnd
                }
            }
            if (newline < 0) break
            lineStart = newline + 1
        }
        return out
    }

    /** Case-insensitive match start offsets keyed by line index, stopping after [maxMatches] in total. */
    fun findMatches(lines: List<String>, query: String, maxMatches: Int = MAX_HIGHLIGHTS): Map<Int, IntArray> {
        if (query.isEmpty()) return emptyMap()
        val byLine = HashMap<Int, IntArray>()
        var total = 0
        val starts = ArrayList<Int>()
        for ((index, line) in lines.withIndex()) {
            if (total >= maxMatches) break
            var from = 0
            starts.clear()
            while (total < maxMatches) {
                val idx = line.indexOf(query, from, ignoreCase = true)
                if (idx < 0) break
                starts += idx
                total++
                from = idx + query.length
            }
            if (starts.isNotEmpty()) byLine[index] = starts.toIntArray()
        }
        return byLine
    }
}
