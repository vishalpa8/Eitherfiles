package app.aetherfiles.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FavoriteLocation
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationPriority
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.OperationType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem

@Entity(tableName = "operation_records")
data class OperationRecordEntity(
    @PrimaryKey val id: String,
    val type: String,
    val status: String,
    val priority: String = OperationPriority.NORMAL.name,
    val checksumAlgorithm: String = ChecksumAlgorithm.NONE.name,
    val conflictPolicy: String = ConflictResolution.ASK.name,
    val title: String,
    val sourceSummary: String,
    val destinationSummary: String?,
    val destinationProviderId: String? = null,
    val destinationId: String? = null,
    val destinationDisplayPath: String? = null,
    val totalItems: Int,
    val completedItems: Int,
    val totalBytes: Long,
    val completedBytes: Long,
    val errorMessage: String?,
    val recoveryMessage: String? = null,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    fun toDomain(): OperationJournalRecord = OperationJournalRecord(
        id = id,
        type = runCatching { OperationType.valueOf(type) }.getOrDefault(OperationType.COPY),
        status = runCatching { OperationStatus.valueOf(status) }.getOrDefault(OperationStatus.FAILED),
        priority = runCatching { OperationPriority.valueOf(priority) }.getOrDefault(OperationPriority.NORMAL),
        checksumAlgorithm = runCatching { ChecksumAlgorithm.valueOf(checksumAlgorithm) }.getOrDefault(ChecksumAlgorithm.NONE),
        conflictPolicy = runCatching { ConflictResolution.valueOf(conflictPolicy) }.getOrDefault(ConflictResolution.ASK),
        title = title,
        sourceSummary = sourceSummary,
        destinationSummary = destinationSummary,
        destinationReference = if (destinationProviderId != null && destinationId != null) {
            StorageReference(
                providerId = destinationProviderId,
                id = destinationId,
                displayPath = destinationDisplayPath ?: destinationId,
            )
        } else {
            null
        },
        totalItems = totalItems,
        completedItems = completedItems,
        totalBytes = totalBytes,
        completedBytes = completedBytes,
        errorMessage = errorMessage,
        recoveryMessage = recoveryMessage,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
    )
}

/**
 * Per-item transfer journal row supporting byte-offset resumption, integrity verification,
 * and post-restart recovery.
 */
@Entity(
    tableName = "operation_items",
    foreignKeys = [
        ForeignKey(
            entity = OperationRecordEntity::class,
            parentColumns = ["id"],
            childColumns = ["operationId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("operationId")],
)
data class OperationItemEntity(
    @PrimaryKey(autoGenerate = true) val rowId: Long = 0,
    val operationId: String,
    val sourceProviderId: String,
    val sourceId: String,
    val sourceDisplayPath: String = "",
    val destinationProviderId: String?,
    val destinationId: String?,
    val itemName: String,
    val isDirectory: Boolean = false,
    val expectedBytes: Long,
    val completedBytes: Long,
    val status: String,
    val tempReference: String?,
    val sourceFingerprint: String? = null,
    val verifiedChecksum: String? = null,
    val retryCount: Int = 0,
    val errorMessage: String? = null,
    val updatedAtEpochMs: Long,
) {
    fun toDomain(): OperationItemRecord = OperationItemRecord(
        rowId = rowId,
        operationId = operationId,
        sourceReference = StorageReference(
            providerId = sourceProviderId,
            id = sourceId,
            displayPath = sourceDisplayPath.ifBlank { sourceId },
        ),
        destinationReference = if (destinationProviderId != null && destinationId != null) {
            StorageReference(destinationProviderId, destinationId, destinationId)
        } else {
            null
        },
        itemName = itemName,
        isDirectory = isDirectory,
        expectedBytes = expectedBytes,
        completedBytes = completedBytes,
        status = runCatching { OperationStatus.valueOf(status) }.getOrDefault(OperationStatus.QUEUED),
        tempReference = tempReference,
        sourceFingerprint = sourceFingerprint,
        verifiedChecksum = verifiedChecksum,
        retryCount = retryCount,
        errorMessage = errorMessage,
        updatedAtEpochMs = updatedAtEpochMs,
    )
}

@Entity(tableName = "trash_items")
data class TrashItemEntity(
    @PrimaryKey val id: String,
    val originalProviderId: String,
    val originalId: String,
    val originalDisplayPath: String,
    val originalParentProviderId: String?,
    val originalParentId: String?,
    val originalName: String,
    val trashedLocalPath: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String?,
    val deletedAtEpochMs: Long,
    val expiresAtEpochMs: Long,
) {
    fun toDomain(): TrashItem = TrashItem(
        id = id,
        originalReference = StorageReference(originalProviderId, originalId, originalDisplayPath),
        originalParentReference = if (originalParentProviderId != null && originalParentId != null) {
            StorageReference(originalParentProviderId, originalParentId, originalParentId)
        } else {
            null
        },
        originalName = originalName,
        trashedLocalPath = trashedLocalPath,
        isDirectory = isDirectory,
        sizeBytes = sizeBytes,
        mimeType = mimeType,
        deletedAtEpochMs = deletedAtEpochMs,
        expiresAtEpochMs = expiresAtEpochMs,
    )
}

@Entity(tableName = "favorites")
data class FavoriteEntity(
    @PrimaryKey val stableKey: String,
    val providerId: String,
    val referenceId: String,
    val displayPath: String,
    val label: String,
    val isDirectory: Boolean,
    val addedAtEpochMs: Long,
) {
    fun toDomain(): FavoriteLocation = FavoriteLocation(
        reference = StorageReference(providerId = providerId, id = referenceId, displayPath = displayPath),
        label = label,
        isDirectory = isDirectory,
        addedAtEpochMs = addedAtEpochMs,
    )
}

@Entity(tableName = "recent_access")
data class RecentAccessEntity(
    @PrimaryKey val stableKey: String,
    val providerId: String,
    val referenceId: String,
    val displayPath: String,
    val name: String,
    val isDirectory: Boolean,
    val sizeBytes: Long,
    val mimeType: String?,
    val lastAccessedEpochMs: Long,
)

@Entity(tableName = "saf_grants")
data class SafGrantEntity(
    @PrimaryKey val treeUri: String,
    val label: String,
    val grantedAtEpochMs: Long,
)
