package app.aetherfiles.core.model

enum class StorageProviderType {
    LOCAL,
    SAF,
    MEDIA_STORE,
    REMOVABLE,
    SMB,
    SFTP,
    WEBDAV,
    VAULT,
    CLOUD,
}

/**
 * Provider-owned handle for any file or directory across local, SAF, MediaStore, or remote backends.
 * Never assume [id] is a physical POSIX path.
 */
data class StorageReference(
    val providerId: String,
    val id: String,
    val displayPath: String = id,
) {
    val stableKey: String get() = "$providerId::$id"
}

data class FileCapabilities(
    val canRead: Boolean = true,
    val canWrite: Boolean = false,
    val canCreateChild: Boolean = false,
    val canDelete: Boolean = false,
    val canRename: Boolean = false,
    val canCopyNative: Boolean = false,
    val canMoveNative: Boolean = false,
    val supportsAtomicMove: Boolean = false,
    val supportsByteResume: Boolean = false,
    val supportsTrash: Boolean = false,
    val supportsShare: Boolean = true,
) {
    companion object {
        val READ_ONLY = FileCapabilities(
            canRead = true,
            canWrite = false,
            canCreateChild = false,
            canDelete = false,
            canRename = false,
            supportsShare = true,
        )

        val FULL_LOCAL = FileCapabilities(
            canRead = true,
            canWrite = true,
            canCreateChild = true,
            canDelete = true,
            canRename = true,
            canCopyNative = false,
            canMoveNative = true,
            supportsAtomicMove = true,
            supportsByteResume = true,
            supportsTrash = false,
            supportsShare = true,
        )

        val SAF_TREE = FileCapabilities(
            canRead = true,
            canWrite = true,
            canCreateChild = true,
            canDelete = true,
            canRename = true,
            canCopyNative = false,
            canMoveNative = false,
            supportsAtomicMove = false,
            supportsByteResume = false,
            supportsTrash = false,
            supportsShare = true,
        )
    }
}

enum class FileCategory(val label: String) {
    FOLDERS("Folders"),
    IMAGES("Images"),
    VIDEOS("Videos"),
    AUDIO("Audio"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    APKS("Apps"),
    OTHER("Other"),
}

enum class MediaCategoryRoot(val id: String, val label: String) {
    IMAGES("media_images", "Images"),
    VIDEOS("media_videos", "Videos"),
    AUDIO("media_audio", "Audio"),
    DOCUMENTS("media_documents", "Documents"),
    DOWNLOADS("media_downloads", "Downloads"),
}

data class FileEntry(
    val reference: StorageReference,
    val name: String,
    val parentReference: StorageReference?,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val lastModifiedEpochMs: Long,
    val mimeType: String?,
    val extension: String,
    val category: FileCategory,
    val isHidden: Boolean,
    val childCount: Int? = null,
    val capabilities: FileCapabilities = FileCapabilities.READ_ONLY,
)

data class FileMetadata(
    val entry: FileEntry,
    val createdEpochMs: Long? = null,
    val isReadable: Boolean = true,
    val isWritable: Boolean = false,
    val isSymbolicLink: Boolean = false,
    val canonicalPath: String? = null,
    val contentUriString: String? = null,
    val sha256: String? = null,
)

data class StorageLocation(
    val id: String,
    val providerId: String,
    val providerType: StorageProviderType,
    val label: String,
    val subtitle: String,
    val rootReference: StorageReference,
    val totalBytes: Long?,
    val availableBytes: Long?,
    val isRemovable: Boolean = false,
    val isPrimary: Boolean = false,
    val capabilities: FileCapabilities,
) {
    val usedBytes: Long?
        get() = if (totalBytes != null && availableBytes != null) {
            (totalBytes - availableBytes).coerceAtLeast(0L)
        } else {
            null
        }

    val usedFraction: Float
        get() {
            val total = totalBytes ?: return 0f
            val used = usedBytes ?: return 0f
            return if (total > 0L) (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
        }
}

data class BreadcrumbSegment(
    val label: String,
    val reference: StorageReference,
)
