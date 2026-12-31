package app.aetherfiles.core.archive

import java.io.File

enum class ArchiveFormat(val label: String) {
    ZIP("ZIP"),
    SEVEN_Z("7Z"),
    RAR("RAR"),
    TAR("TAR"),
    TAR_GZ("TAR.GZ"),
    TAR_BZ2("TAR.BZ2"),
    TAR_XZ("TAR.XZ"),
    TAR_ZST("TAR.ZST"),
    GZIP("GZIP"),
    BZIP2("BZIP2"),
    XZ("XZ"),
    ZSTD("ZSTD"),
}

data class ArchiveEntryInfo(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val uncompressedBytes: Long,
    val compressedBytes: Long,
    val isEncrypted: Boolean,
    val lastModifiedEpochMs: Long,
)

data class ArchiveInspection(
    val file: File,
    val format: ArchiveFormat,
    val entries: List<ArchiveEntryInfo>,
    val isEncrypted: Boolean,
    val totalUncompressedBytes: Long,
    /** True when listing stopped at the entry cap, so [entries] and the totals are lower bounds. */
    val isTruncated: Boolean = false,
)

/** Incremental listing snapshot for archives that must be decompressed to enumerate (tar.*). */
data class ArchiveListingProgress(
    val entries: List<ArchiveEntryInfo>,
    val bytesRead: Long,
    val totalBytes: Long,
)

data class ArchiveProgress(
    val currentEntry: String,
    val processedEntries: Int,
    val totalEntries: Int,
    val bytesProcessed: Long,
    val totalBytes: Long = -1L,
)

/**
 * What a bomb really threatens is a full disk, so extraction stops while [minFreeBytes] are still
 * free. The other limits only catch archives no real backup or project produces.
 */
data class ArchiveSecurityLimits(
    val maxEntries: Int = 1_000_000,
    val maxTotalBytes: Long = Long.MAX_VALUE,
    val maxCompressionRatio: Double = 1_000.0,
    val ratioCheckThresholdBytes: Long = 64L * 1024L * 1024L,
    val minFreeBytes: Long = 256L * 1024L * 1024L,
)

open class ArchiveException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class PasswordRequired(message: String = "This archive is password-protected.") : ArchiveException(message)
    class WrongPassword(message: String = "Incorrect password.") : ArchiveException(message)
    class SecurityViolation(message: String) : ArchiveException(message)
    class UnsupportedFormat(message: String) : ArchiveException(message)
    class OutOfSpace(message: String = "There isn't enough free space.", cause: Throwable? = null) :
        ArchiveException(message, cause)

    /** The archive itself couldn't be read: empty, truncated, or not really in its format. */
    class Damaged(cause: Throwable? = null) : ArchiveException("The archive is damaged or incomplete.", cause)

    /** The destination refused a write (permission, removed card); the archive may be fine. */
    class WriteFailed(name: String, cause: Throwable) : ArchiveException("Couldn't write $name: ${cause.message}", cause)
}
