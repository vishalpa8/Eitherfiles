package app.aetherfiles.core.operations

import java.io.IOException

/** Live state of one Recycle Bin job: moving in, restoring, or deleting permanently. */
data class RecycleProgress(
    val id: String,
    val kind: Kind,
    val title: String,
    val completedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val completedItems: Int = 0,
    val totalItems: Int = 0,
) {
    enum class Kind { TRASH, RESTORE, DELETE }

    /** Null while the job is still measuring what it has to do. */
    val fraction: Float?
        get() = when {
            totalBytes > 0L -> (completedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
            totalItems > 0 -> (completedItems.toFloat() / totalItems).coerceIn(0f, 1f)
            else -> null
        }
}

/** Restoring would collide with an item that already has the same name at the destination. */
class RestoreConflictException(
    val existingName: String,
    val destinationLabel: String,
) : IOException("\"$existingName\" already exists in $destinationLabel.")
