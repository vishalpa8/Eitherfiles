package app.aetherfiles.core.pdf

import java.io.File

data class PdfInspection(
    val file: File,
    val isEncrypted: Boolean,
    val requiresPassword: Boolean,
    val pageCount: Int,
)

open class PdfException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class PasswordRequired(message: String = "This PDF is password-protected.") : PdfException(message)
    class WrongPassword(message: String = "Incorrect password.") : PdfException(message)
    class AlreadyLocked(message: String = "This PDF is already password-protected.") : PdfException(message)
    class NotLocked(message: String = "This PDF isn't password-protected.") : PdfException(message)
    class InvalidPages(message: String) : PdfException(message)
}

/** Parses 1-based page range strings like `"1-3, 5, 8-10"` into ordered 1-based page numbers. */
object PageRangeParser {
    private const val MAX_OUTPUT_PAGES = 10_000

    fun parse(spec: String, totalPages: Int): List<Int> {
        if (totalPages <= 0) throw PdfException.InvalidPages("This PDF has no pages.")
        val trimmed = spec.trim()
        if (trimmed.isEmpty()) throw PdfException.InvalidPages("Enter page numbers like 1-3, 5.")

        val pages = mutableListOf<Int>()
        for (token in trimmed.split(',')) {
            val part = token.trim()
            if (part.isEmpty()) continue
            if ('-' in part) {
                val bounds = part.split('-')
                if (bounds.size != 2) throw PdfException.InvalidPages("Invalid range \"$part\".")
                val start = bounds[0].trim().toIntOrNull()
                    ?: throw PdfException.InvalidPages("Invalid page number in \"$part\".")
                val end = bounds[1].trim().toIntOrNull()
                    ?: throw PdfException.InvalidPages("Invalid page number in \"$part\".")
                if (start < 1 || end < 1 || start > totalPages || end > totalPages) {
                    throw PdfException.InvalidPages("Pages must be between 1 and $totalPages.")
                }
                val span = kotlin.math.abs(end - start) + 1
                if (pages.size + span > MAX_OUTPUT_PAGES) {
                    throw PdfException.InvalidPages("Too many pages selected (limit $MAX_OUTPUT_PAGES).")
                }
                if (start <= end) {
                    for (p in start..end) pages += p
                } else {
                    for (p in start downTo end) pages += p
                }
            } else {
                val page = part.toIntOrNull()
                    ?: throw PdfException.InvalidPages("Invalid page number \"$part\".")
                if (page < 1 || page > totalPages) {
                    throw PdfException.InvalidPages("Page $page is out of range (1–$totalPages).")
                }
                if (pages.size + 1 > MAX_OUTPUT_PAGES) {
                    throw PdfException.InvalidPages("Too many pages selected (limit $MAX_OUTPUT_PAGES).")
                }
                pages += page
            }
        }
        if (pages.isEmpty()) throw PdfException.InvalidPages("Enter at least one page.")
        return pages
    }
}
