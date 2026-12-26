package app.aetherfiles.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One row per indexed local file or folder. For folders, [sizeBytes] and [itemCount] hold the
 * recursive totals of everything beneath them, so storage analysis needs no extra scanning.
 */
@Entity(
    tableName = "file_index",
    indices = [
        Index(value = ["parentPath", "sizeBytes", "isHidden"]),
        Index(value = ["rootPath", "isDirectory", "sizeBytes"]),
        Index(value = ["rootPath", "isDirectory", "category", "sizeBytes"]),
        Index(value = ["isDirectory", "sizeBytes", "isHidden"]),
        Index(value = ["nameLower", "category", "isHidden", "modifiedEpochMs"]),
    ],
)
data class FileIndexEntity(
    @PrimaryKey val path: String,
    val parentPath: String,
    val rootPath: String,
    val name: String,
    val nameLower: String,
    val extension: String,
    val category: String,
    val isDirectory: Boolean,
    val isHidden: Boolean,
    val sizeBytes: Long,
    val itemCount: Int,
    val modifiedEpochMs: Long,
    val generation: Long,
    /**
     * Folders only: the folder's mtime when its children were last read into the index, or
     * [UNSYNCED] when that read may have raced a change. While a folder's mtime still equals this,
     * its direct children are exactly the indexed ones.
     */
    @ColumnInfo(defaultValue = "0") val syncedMtimeMs: Long = UNSYNCED,
) {
    companion object {
        const val UNSYNCED = 0L

        /** Covers the coarsest common timestamp granularity (FAT's 2 s) plus clock jitter. */
        private const val SETTLE_MS = 3_000L

        /**
         * The [syncedMtimeMs] to record for a folder whose mtime was [mtimeMs] before it was listed
         * at [listedAtMs]. A change right after a listing can keep the same coarse mtime, and a
         * future-dated mtime can't be trusted to have settled, so both are recorded as unsynced.
         */
        fun syncedMtime(mtimeMs: Long, listedAtMs: Long): Long =
            if (mtimeMs > 0L && listedAtMs - mtimeMs >= SETTLE_MS) mtimeMs else UNSYNCED

        fun isListingCurrent(syncedMtimeMs: Long, mtimeMs: Long): Boolean =
            syncedMtimeMs > 0L && syncedMtimeMs == mtimeMs
    }
}

data class CategoryUsage(
    val category: String,
    val totalBytes: Long,
    val fileCount: Int,
)

data class IndexedFolder(
    val path: String,
    val syncedMtimeMs: Long,
)

data class IndexedSubfolder(
    val path: String,
    val syncedMtimeMs: Long,
    val childCount: Int,
)
