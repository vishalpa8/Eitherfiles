package app.aetherfiles.core.model

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

object FileFormatters {
    private val sizeUnits = arrayOf("B", "KB", "MB", "GB", "TB")
    private val decimalSeparator: Char
    private val groupingSeparator: Char

    init {
        val symbols = DecimalFormatSymbols.getInstance()
        decimalSeparator = symbols.decimalSeparator
        groupingSeparator = symbols.groupingSeparator
    }
    private val dateTimeFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy · HH:mm", Locale.getDefault())
    private val shortDateFormatter = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.getDefault())

    private val imageExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "avif", "ico")
    private val videoExtensions = setOf("mp4", "mkv", "webm", "mov", "avi", "m4v", "3gp", "flv", "wmv")
    private val audioExtensions = setOf("mp3", "wav", "flac", "aac", "ogg", "m4a", "opus", "wma", "mid")
    private val documentExtensions = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "rtf", "csv",
        "json", "xml", "yaml", "yml", "html", "htm", "kt", "java", "py", "js", "ts", "c", "cpp", "rs", "log",
    )
    private val archiveExtensions = setOf("zip", "7z", "rar", "tar", "gz", "tgz", "bz2", "xz", "zst", "iso")
    private val apkExtensions = setOf("apk", "apks", "xapk", "aab")

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "—"
        if (bytes < 1024L) return "$bytes B"
        val unit = ((63 - java.lang.Long.numberOfLeadingZeros(bytes)) / 10).coerceAtMost(sizeUnits.lastIndex)
        val shift = unit * 10
        var whole = bytes ushr shift
        var tenths = ((bytes - (whole shl shift)) * 10L + (1L shl (shift - 1))) ushr shift
        if (tenths == 10L) {
            whole++
            tenths = 0L
        }
        return buildString(16) {
            appendGrouped(whole)
            if (tenths != 0L) append(decimalSeparator).append(tenths)
            append(' ').append(sizeUnits[unit])
        }
    }

    private fun StringBuilder.appendGrouped(value: Long) {
        val digits = value.toString()
        val lead = digits.length % 3
        digits.forEachIndexed { i, c ->
            if (i > 0 && (i - lead) % 3 == 0) append(groupingSeparator)
            append(c)
        }
    }

    /** "1 item", "12 items": [noun] is singular and takes a plain "s" for any other count. */
    fun count(count: Long, noun: String): String = if (count == 1L) "1 $noun" else "$count ${noun}s"

    fun count(count: Int, noun: String): String = count(count.toLong(), noun)

    /** A selection named after its first item, plus how many others there are. */
    fun selectionTitle(names: List<String>): String = when (names.size) {
        0 -> "Files"
        1 -> names.first()
        else -> "${names.first()} and ${names.size - 1} more"
    }

    fun formatTimestamp(epochMs: Long, includeTime: Boolean = false): String {
        if (epochMs <= 0L) return "Unknown"
        val zoned = Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        return if (includeTime) dateTimeFormatter.format(zoned) else shortDateFormatter.format(zoned)
    }

    fun extractExtension(name: String, isDirectory: Boolean): String {
        if (isDirectory) return ""
        val dot = name.lastIndexOf('.')
        if (dot <= 0 || dot == name.lastIndex) return ""
        return name.substring(dot + 1).lowercase(Locale.ROOT)
    }

    fun classifyCategory(isDirectory: Boolean, extension: String, mimeType: String?): FileCategory {
        if (isDirectory) return FileCategory.FOLDERS
        val ext = extension.lowercase(Locale.ROOT)
        return when {
            ext in imageExtensions || mimeType?.startsWith("image/") == true -> FileCategory.IMAGES
            ext in videoExtensions || mimeType?.startsWith("video/") == true -> FileCategory.VIDEOS
            ext in audioExtensions || mimeType?.startsWith("audio/") == true -> FileCategory.AUDIO
            ext in archiveExtensions -> FileCategory.ARCHIVES
            ext in apkExtensions || mimeType == "application/vnd.android.package-archive" -> FileCategory.APKS
            ext in documentExtensions || mimeType?.startsWith("text/") == true || mimeType == "application/pdf" -> FileCategory.DOCUMENTS
            else -> FileCategory.OTHER
        }
    }

    /** Validates a name the user typed: surrounding spaces are dropped, then [checkFileName] applies. */
    fun validateFileName(raw: String): Result<String> = checkFileName(raw.trim())

    /**
     * Validates a single filename segment exactly as given and rejects traversal or separator
     * characters. Names read from disk go through this one: "a " is a real name there, not "a".
     */
    fun checkFileName(name: String): Result<String> {
        if (name.isBlank()) return Result.failure(IllegalArgumentException("Name cannot be empty."))
        if (name == "." || name == "..") {
            return Result.failure(IllegalArgumentException("Name cannot be '.' or '..'."))
        }
        if (name.contains('/') || name.contains('\\') || name.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("Name contains invalid path characters."))
        }
        // Android file systems cap a name at 255 bytes of UTF-8, so emoji and CJK names hit it well before 255 characters.
        if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
            return Result.failure(IllegalArgumentException("Name is too long. Use a shorter name."))
        }
        return Result.success(name)
    }

    const val MAX_NAME_BYTES = 255

    /**
     * Generates a collision-free name such as `report (1).pdf` or `Photos (2)`.
     */
    fun generateUniqueName(baseName: String, isDirectory: Boolean, existingNames: Set<String>): String =
        generateUniqueName(baseName, isDirectory, existingNames::contains)

    inline fun generateUniqueName(baseName: String, isDirectory: Boolean, isTaken: (String) -> Boolean): String {
        if (!isTaken(baseName)) return baseName
        val dot = if (isDirectory) -1 else baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var counter = 1
        while (true) {
            val candidate = numberedName(stem, counter, ext)
            if (!isTaken(candidate)) return candidate
            counter++
        }
    }

    /** `stem (n).ext`, with the stem shortened so the result fits the 255-byte name limit of ext4, f2fs and FAT. */
    fun numberedName(stem: String, counter: Int, ext: String): String {
        val keptExt = if (ext.utf8Size() > MAX_KEPT_EXTENSION_BYTES) "" else ext
        val keptStem = if (keptExt.isEmpty()) stem + ext else stem
        return fitName(keptStem, " ($counter)$keptExt")
    }

    /** `stem + tail`, cutting whole characters off the end of [stem] until it fits the 255-byte name limit. */
    fun fitName(stem: String, tail: String): String {
        val budget = MAX_NAME_BYTES - tail.utf8Size()
        var end = stem.length
        var size = stem.utf8Size()
        while (size > budget && end > 0) {
            val cp = stem.codePointBefore(end)
            end -= Character.charCount(cp)
            size -= String(Character.toChars(cp)).utf8Size()
        }
        return if (end == stem.length) stem + tail else stem.substring(0, end).trimEnd() + tail
    }

    private fun String.utf8Size(): Int = toByteArray(Charsets.UTF_8).size

    private const val MAX_KEPT_EXTENSION_BYTES = 32

    /**
     * Returns a child of [parent] named [baseName], or `name (n).ext` when that name is taken.
     * Probes the file system directly (no directory listing), so it respects case-insensitive
     * volumes and treats dangling symlinks as taken.
     */
    fun uniqueSibling(parent: File, baseName: String, isDirectory: Boolean): File =
        File(parent, generateUniqueName(baseName, isDirectory) { Files.exists(File(parent, it).toPath(), LinkOption.NOFOLLOW_LINKS) })

    fun sortEntries(entries: List<FileEntry>, sortSpec: SortSpec): List<FileEntry> {
        val comparator = Comparator<FileEntry> { a, b ->
            if (sortSpec.foldersFirst && a.isDirectory != b.isDirectory) {
                return@Comparator if (a.isDirectory) -1 else 1
            }
            val raw = when (sortSpec.field) {
                SortField.NAME -> a.name.compareTo(b.name, ignoreCase = true)
                SortField.SIZE -> a.sizeBytes.compareTo(b.sizeBytes)
                SortField.MODIFIED -> a.lastModifiedEpochMs.compareTo(b.lastModifiedEpochMs)
                SortField.TYPE -> {
                    val extCmp = a.extension.compareTo(b.extension, ignoreCase = true)
                    if (extCmp != 0) extCmp else a.name.compareTo(b.name, ignoreCase = true)
                }
            }
            if (sortSpec.direction == SortDirection.ASCENDING) raw else -raw
        }
        return entries.sortedWith(comparator)
    }

    fun matchesFilter(entry: FileEntry, filter: FilterSpec): Boolean {
        if (!filter.showHidden && entry.isHidden) return false
        if (filter.query.isNotBlank() && !entry.name.contains(filter.query.trim(), ignoreCase = true)) {
            return false
        }
        if (filter.category != null && entry.category != filter.category) return false
        if (!filter.extension.isNullOrBlank()) {
            val wanted = filter.extension.trim().trimStart('.').lowercase(Locale.ROOT)
            if (entry.extension != wanted) return false
        }
        if (filter.minSizeBytes != null && (entry.isDirectory || entry.sizeBytes < filter.minSizeBytes)) {
            return false
        }
        if (filter.maxSizeBytes != null && (entry.isDirectory || entry.sizeBytes > filter.maxSizeBytes)) {
            return false
        }
        if (filter.modifiedAfterEpochMs != null && entry.lastModifiedEpochMs < filter.modifiedAfterEpochMs) {
            return false
        }
        return true
    }
}
