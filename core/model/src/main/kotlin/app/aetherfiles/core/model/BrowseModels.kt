package app.aetherfiles.core.model

enum class SortField(val label: String) {
    NAME("Name"),
    SIZE("Size"),
    MODIFIED("Modified"),
    TYPE("Type"),
}

enum class SortDirection(val label: String) {
    ASCENDING("Ascending"),
    DESCENDING("Descending"),
}

data class SortSpec(
    val field: SortField = SortField.MODIFIED,
    val direction: SortDirection = SortDirection.DESCENDING,
    val foldersFirst: Boolean = true,
)

enum class ViewMode {
    LIST,
    GRID,
}

data class FilterSpec(
    val query: String = "",
    val category: FileCategory? = null,
    val extension: String? = null,
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
    val modifiedAfterEpochMs: Long? = null,
    val showHidden: Boolean = false,
) {
    val isActive: Boolean
        get() = query.isNotBlank() ||
            category != null ||
            !extension.isNullOrBlank() ||
            minSizeBytes != null ||
            maxSizeBytes != null ||
            modifiedAfterEpochMs != null
}

enum class ClipboardMode {
    COPY,
    CUT,
}

data class FileClipboard(
    val mode: ClipboardMode,
    val entries: List<FileEntry>,
)

data class PermissionState(
    val hasAllFilesAccess: Boolean,
    val hasLegacyStoragePermission: Boolean,
    val hasMediaImages: Boolean,
    val hasMediaVideo: Boolean,
    val hasMediaAudio: Boolean,
    val hasNotifications: Boolean,
    val grantedSafTreesCount: Int,
    val androidApiLevel: Int,
) {
    val canBrowseLocalDirectly: Boolean
        get() = if (androidApiLevel >= 30) hasAllFilesAccess else hasLegacyStoragePermission

    val canBrowseMediaStore: Boolean
        get() = canBrowseLocalDirectly || hasMediaImages || hasMediaVideo || hasMediaAudio

    val hasAnyStorageAccess: Boolean
        get() = canBrowseLocalDirectly || canBrowseMediaStore || grantedSafTreesCount > 0
}

data class FavoriteLocation(
    val reference: StorageReference,
    val label: String,
    val isDirectory: Boolean,
    val addedAtEpochMs: Long,
)

data class SavedFolderFilter(
    val folderKey: String,
    val query: String = "",
    val includeSubfolders: Boolean = true,
) {
    val isActive: Boolean
        get() = query.isNotBlank()

    fun toFilterSpec(showHidden: Boolean): FilterSpec = FilterSpec(
        query = query,
        showHidden = showHidden,
    )
}

data class AppPreferences(
    val defaultViewMode: ViewMode = ViewMode.LIST,
    val showHiddenFiles: Boolean = false,
    val defaultSortField: SortField = SortField.MODIFIED,
    val defaultSortDirection: SortDirection = SortDirection.DESCENDING,
    val foldersFirst: Boolean = true,
    val copyBufferSizeKb: Int = 256,
    val checksumAlgorithm: ChecksumAlgorithm = ChecksumAlgorithm.NONE,
    val maxConcurrentTransfers: Int = 2,
    val trashRetentionDays: Int = 30,
)
