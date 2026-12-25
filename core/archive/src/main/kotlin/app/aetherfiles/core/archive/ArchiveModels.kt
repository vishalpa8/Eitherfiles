package app.aetherfiles.core.archive

import java.io.File

enum class ArchiveFormat(val label: String) {
    ZIP("ZIP"),
    SEVEN_Z("7Z"),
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
)

data class ArchiveProgress(
    val currentEntry: String,
    val processedEntries: Int,
    val totalEntries: Int,
    val bytesProcessed: Long,
)

data class ArchiveSecurityLimits(
    val maxEntries: Int = 50_000,
    val maxTotalBytes: Long = 4L * 1024L * 1024L * 1024L,
    val maxCompressionRatio: Double = 100.0,
    val ratioCheckThresholdBytes: Long = 10L * 1024L * 1024L,
)

open class ArchiveException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class PasswordRequired(message: String = "This archive is password-protected.") : ArchiveException(message)
    class WrongPassword(message: String = "Incorrect password.") : ArchiveException(message)
    class SecurityViolation(message: String) : ArchiveException(message)
    class UnsupportedFormat(message: String) : ArchiveException(message)
}
