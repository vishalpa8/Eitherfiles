package app.aetherfiles.core.model

import java.text.DecimalFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.log10
import kotlin.math.pow

object FileFormatters {
    private val sizeUnits = arrayOf("B", "KB", "MB", "GB", "TB")
    private val sizeFormat = DecimalFormat("#,##0.#")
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
        val digitGroups = (log10(bytes.toDouble()) / log10(1024.0)).toInt()
            .coerceIn(0, sizeUnits.lastIndex)
        val value = bytes / 1024.0.pow(digitGroups.toDouble())
        return "${sizeFormat.format(value)} ${sizeUnits[digitGroups]}"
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

    /**
     * Validates a single filename segment and rejects traversal or separator characters.
     */
    fun validateFileName(raw: String): Result<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Name cannot be empty."))
        if (trimmed == "." || trimmed == "..") {
            return Result.failure(IllegalArgumentException("Name cannot be '.' or '..'."))
        }
        if (trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("Name contains invalid path characters."))
        }
        return Result.success(trimmed)
    }

    /**
     * Generates a collision-free name such as `report (1).pdf` or `Photos (2)`.
     */
    fun generateUniqueName(baseName: String, isDirectory: Boolean, existingNames: Set<String>): String {
        if (baseName !in existingNames) return baseName
        val (stem, ext) = if (!isDirectory && baseName.contains('.') && baseName.lastIndexOf('.') > 0) {
            val idx = baseName.lastIndexOf('.')
            baseName.substring(0, idx) to baseName.substring(idx)
        } else {
            baseName to ""
        }
        var counter = 1
        while (true) {
            val candidate = "$stem ($counter)$ext"
            if (candidate !in existingNames) return candidate
            counter++
        }
    }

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
