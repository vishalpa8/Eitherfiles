package app.aetherfiles.core.pdf

import java.io.File
import java.io.RandomAccessFile

/**
 * Answers "is this PDF encrypted?" by following the final `startxref` to its trailer (classic xref
 * table or xref stream dictionary) and looking for `/Encrypt`, without parsing the document.
 * Returns null whenever the structure isn't what the spec promises, so callers can fall back to a
 * full parse instead of trusting a guess.
 */
internal object PdfTrailerInspector {
    private const val TAIL_BYTES = 4096
    private const val LINE_WINDOW = 128
    private const val DICT_WINDOW = 16 * 1024
    private const val XREF_ENTRY_BYTES = 20L
    private const val MAX_SUBSECTIONS = 100_000

    fun isEncrypted(file: File): Boolean? = try {
        RandomAccessFile(file, "r").use { raf -> inspect(raf) }
    } catch (_: Exception) {
        null
    }

    private fun inspect(raf: RandomAccessFile): Boolean? {
        val length = raf.length()
        if (length < 32) return null
        val tailStart = (length - TAIL_BYTES).coerceAtLeast(0L)
        val tail = readText(raf, tailStart, (length - tailStart).toInt())
        val marker = tail.lastIndexOf("startxref")
        if (marker < 0) return null
        var i = skipWhitespace(tail, marker + "startxref".length)
        val digitsStart = i
        while (i < tail.length && tail[i].isDigit()) i++
        val offset = tail.substring(digitsStart, i).toLongOrNull() ?: return null
        if (offset !in 0 until length) return null

        val head = readText(raf, offset, LINE_WINDOW)
        return when {
            head.startsWith("xref") -> classicTrailerHasEncrypt(raf, offset + 4, length)
            else -> xrefStreamHasEncrypt(readText(raf, offset, DICT_WINDOW))
        }
    }

    private fun classicTrailerHasEncrypt(raf: RandomAccessFile, start: Long, length: Long): Boolean? {
        var pos = start
        repeat(MAX_SUBSECTIONS) {
            if (pos >= length) return null
            val line = readText(raf, pos, LINE_WINDOW)
            var i = skipWhitespace(line, 0)
            if (line.startsWith("trailer", i)) {
                val dict = readText(raf, pos + i + "trailer".length, DICT_WINDOW)
                return outerDictionary(dict)?.let(::hasEncryptKey)
            }
            val firstStart = i
            while (i < line.length && line[i].isDigit()) i++
            if (i == firstStart) return null
            while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
            val countStart = i
            while (i < line.length && line[i].isDigit()) i++
            val count = line.substring(countStart, i).toLongOrNull() ?: return null
            while (i < line.length && (line[i] == ' ' || line[i] == '\t')) i++
            if (i < line.length && line[i] == '\r') i++
            if (i < line.length && line[i] == '\n') i++
            if (i == 0 || (line[i - 1] != '\n' && line[i - 1] != '\r')) return null
            pos += i + count * XREF_ENTRY_BYTES
        }
        return null
    }

    private fun xrefStreamHasEncrypt(text: String): Boolean? {
        val objIndex = text.indexOf("obj")
        if (objIndex < 0) return null
        val dict = outerDictionary(text.substring(objIndex + 3)) ?: return null
        if (!Regex("/Type\\s*/XRef\\b").containsMatchIn(dict)) return null
        return hasEncryptKey(dict)
    }

    /** Text between the first `<<` and its matching `>>`, or null if it doesn't close in the window. */
    private fun outerDictionary(text: String): String? {
        val open = text.indexOf("<<")
        if (open < 0 || text.substring(0, open).isNotBlank()) return null
        var depth = 0
        var i = open
        while (i < text.length - 1) {
            when {
                text[i] == '%' -> {
                    while (i < text.length && text[i] != '\n' && text[i] != '\r') i++
                }
                text[i] == '(' -> i = skipLiteralString(text, i) ?: return null
                text[i] == '<' && text[i + 1] == '<' -> {
                    depth++
                    i += 2
                }
                text[i] == '>' && text[i + 1] == '>' -> {
                    depth--
                    i += 2
                    if (depth == 0) return text.substring(open + 2, i - 2)
                }
                else -> i++
            }
        }
        return null
    }

    /** Index just past the `)` closing the literal string that starts at [start]. */
    private fun skipLiteralString(text: String, start: Int): Int? {
        var depth = 0
        var i = start
        while (i < text.length) {
            when (text[i]) {
                '\\' -> i++
                '(' -> depth++
                ')' -> if (--depth == 0) return i + 1
            }
            i++
        }
        return null
    }

    private fun hasEncryptKey(dict: String): Boolean? {
        // Bail out to full PdfBox inspection if the trailer contains hex-escaped PDF names or comments.
        if ('#' in dict || '%' in dict) return null
        var from = 0
        while (true) {
            val idx = dict.indexOf("/Encrypt", from)
            if (idx < 0) return false
            val next = dict.getOrNull(idx + "/Encrypt".length)
            if (next == null || next.isWhitespace() || next in PDF_DELIMITERS) return true
            from = idx + 1
        }
    }

    private val PDF_DELIMITERS = charArrayOf('(', ')', '<', '>', '[', ']', '{', '}', '/', '%')

    private fun skipWhitespace(text: String, from: Int): Int {
        var i = from
        while (i < text.length && (text[i].isWhitespace() || text[i] == '\u0000')) i++
        return i
    }

    private fun readText(raf: RandomAccessFile, offset: Long, maxBytes: Int): String {
        val size = minOf(maxBytes.toLong(), raf.length() - offset).toInt().coerceAtLeast(0)
        val bytes = ByteArray(size)
        raf.seek(offset)
        raf.readFully(bytes)
        return String(bytes, Charsets.ISO_8859_1)
    }
}
