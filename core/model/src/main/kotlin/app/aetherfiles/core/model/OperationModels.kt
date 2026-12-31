package app.aetherfiles.core.model

import java.util.UUID

enum class OperationType(val label: String) {
    COPY("Copy"),
    MOVE("Move"),
    DELETE("Delete"),
    TRASH("Move to Recycle Bin"),
    RESTORE("Restore"),
    RENAME("Rename"),
    CREATE_FOLDER("New Folder"),
    CREATE_FILE("New File"),
}

enum class OperationStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    PARTIAL_FAILURE,
    FAILED,
    CANCELLED,
}

enum class OperationPriority(val weight: Int, val label: String) {
    LOW(0, "Low"),
    NORMAL(1, "Normal"),
    HIGH(2, "High"),
}

enum class ChecksumAlgorithm(val jcaName: String?, val label: String) {
    NONE(null, "Off"),
    SHA_256("SHA-256", "SHA-256"),
    SHA_512("SHA-512", "SHA-512"),
}

enum class ConflictResolution {
    ASK,
    REPLACE,
    SKIP,
    KEEP_BOTH,
    RENAME,
}

data class ConflictDecision(
    val resolution: ConflictResolution,
    val customName: String? = null,
    val applyToAll: Boolean = false,
)

data class ConflictPrompt(
    val operationId: String,
    val sourceEntry: FileEntry,
    val existingTarget: FileEntry,
    val promptId: String = UUID.randomUUID().toString(),
)

sealed interface FileOperation {
    data class Copy(
        val sources: List<FileEntry>,
        val destinationDirectory: StorageReference,
        val defaultConflict: ConflictResolution = ConflictResolution.ASK,
        val priority: OperationPriority = OperationPriority.NORMAL,
        val checksumAlgorithm: ChecksumAlgorithm? = null,
    ) : FileOperation

    data class Move(
        val sources: List<FileEntry>,
        val destinationDirectory: StorageReference,
        val defaultConflict: ConflictResolution = ConflictResolution.ASK,
        val priority: OperationPriority = OperationPriority.NORMAL,
        val checksumAlgorithm: ChecksumAlgorithm? = null,
    ) : FileOperation

    data class Delete(
        val targets: List<FileEntry>,
        /** Clean-up of empty items: anything that gained content since it was found is left alone. */
        val onlyIfEmpty: Boolean = false,
    ) : FileOperation

    data class Trash(
        val targets: List<FileEntry>,
    ) : FileOperation

    data class Rename(
        val target: FileEntry,
        val newName: String,
    ) : FileOperation

    data class CreateFolder(
        val parent: StorageReference,
        val name: String,
    ) : FileOperation

    data class CreateFile(
        val parent: StorageReference,
        val name: String,
        val mimeType: String = "text/plain",
    ) : FileOperation
}

data class OperationProgress(
    val operationId: String,
    val type: OperationType,
    val status: OperationStatus,
    val priority: OperationPriority = OperationPriority.NORMAL,
    val checksumAlgorithm: ChecksumAlgorithm = ChecksumAlgorithm.NONE,
    val title: String,
    val currentItemName: String?,
    val completedItems: Int,
    val totalItems: Int,
    val completedBytes: Long,
    val totalBytes: Long,
    val bytesPerSecond: Long,
    val canPause: Boolean = true,
    val errorMessage: String? = null,
    val startedAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    /**
     * Work done so far. Each item also counts as [PER_ITEM_WORK_BYTES] of work: creating, renaming and
     * indexing a file costs time whatever its size, so a folder of thousands of tiny files still moves
     * the bar instead of sitting at 0% until one large file arrives.
     */
    val fraction: Float
        get() {
            if (status == OperationStatus.COMPLETED) return 1f
            val total = totalBytes.coerceAtLeast(0L) + totalItems.coerceAtLeast(0) * PER_ITEM_WORK_BYTES
            if (total <= 0L) return 0f
            val done = completedBytes.coerceAtLeast(0L) + completedItems.coerceAtLeast(0) * PER_ITEM_WORK_BYTES
            return (done.toDouble() / total).toFloat().coerceIn(0f, 1f)
        }

    private companion object {
        const val PER_ITEM_WORK_BYTES = 256L * 1024
    }
}

data class OperationItemFailure(
    val sourceReference: StorageReference,
    val itemName: String,
    val reason: String,
)

data class OperationResult(
    val operationId: String,
    val status: OperationStatus,
    val succeededCount: Int,
    val skippedCount: Int,
    val failedItems: List<OperationItemFailure>,
    val createdReferences: List<StorageReference> = emptyList(),
    val verifiedChecksums: Map<String, String> = emptyMap(),
    val message: String? = null,
    /** Every failure; [failedItems] may list only the first of them. */
    val failedCount: Int = failedItems.size,
)

data class OperationJournalRecord(
    val id: String,
    val type: OperationType,
    val status: OperationStatus,
    val priority: OperationPriority = OperationPriority.NORMAL,
    val checksumAlgorithm: ChecksumAlgorithm = ChecksumAlgorithm.NONE,
    val conflictPolicy: ConflictResolution = ConflictResolution.ASK,
    val title: String,
    val sourceSummary: String,
    val destinationSummary: String?,
    val destinationReference: StorageReference? = null,
    val totalItems: Int,
    val completedItems: Int,
    val totalBytes: Long,
    val completedBytes: Long,
    val errorMessage: String?,
    val recoveryMessage: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    val isResumable: Boolean
        get() = status == OperationStatus.PAUSED && (type == OperationType.COPY || type == OperationType.MOVE)

    val isRetryable: Boolean
        get() = (status == OperationStatus.FAILED || status == OperationStatus.PARTIAL_FAILURE || status == OperationStatus.CANCELLED) &&
            (type == OperationType.COPY || type == OperationType.MOVE)
}

data class OperationItemRecord(
    val rowId: Long = 0L,
    val operationId: String,
    val sourceReference: StorageReference,
    val destinationReference: StorageReference?,
    val itemName: String,
    val isDirectory: Boolean = false,
    val expectedBytes: Long,
    val completedBytes: Long,
    val status: OperationStatus,
    val tempReference: String? = null,
    val sourceFingerprint: String? = null,
    val verifiedChecksum: String? = null,
    val retryCount: Int = 0,
    val errorMessage: String? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
)

data class TrashItem(
    val id: String,
    val originalReference: StorageReference,
    val originalParentReference: StorageReference?,
    val originalName: String,
    val trashedLocalPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String?,
    val deletedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    fun remainingDays(nowEpochMs: Long = System.currentTimeMillis()): Int {
        val diffMs = (expiresAtEpochMs - nowEpochMs).coerceAtLeast(0L)
        if (diffMs == 0L) return 0
        val days = (diffMs - 1L) / 86_400_000L + 1L
        return days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
