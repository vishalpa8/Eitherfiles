package app.aetherfiles.core.database.entity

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
        Index(value = ["parentPath"]),
        Index(value = ["rootPath"]),
        Index(value = ["sizeBytes"]),
        Index(value = ["category"]),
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
)

data class CategoryUsage(
    val category: String,
    val totalBytes: Long,
    val fileCount: Int,
)

data class DirectChildCount(
    val parentPath: String,
    val childCount: Int,
)
