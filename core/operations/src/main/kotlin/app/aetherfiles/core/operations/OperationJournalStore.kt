package app.aetherfiles.core.operations

import app.aetherfiles.core.database.dao.OperationRecordDao
import app.aetherfiles.core.database.dao.TrashDao
import app.aetherfiles.core.database.entity.OperationItemEntity
import app.aetherfiles.core.database.entity.OperationRecordEntity
import app.aetherfiles.core.database.entity.TrashItemEntity
import app.aetherfiles.core.model.OperationItemRecord
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.TrashItem
import app.aetherfiles.core.storage.StorageRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

fun interface ProviderLookup {
    fun providerFor(providerId: String): StorageProvider
}

@Singleton
class RegistryProviderLookup @Inject constructor(
    private val storageRegistry: StorageRegistry,
) : ProviderLookup {
    override fun providerFor(providerId: String): StorageProvider =
        storageRegistry.providerFor(providerId)
}

interface TransferNotificationSink {
    fun onProgress(progress: OperationProgress) = Unit
    fun onFinished(record: OperationJournalRecord) = Unit

    /** The operation ended without a final record (cancelled while queued, or it crashed). */
    fun onRemoved(operationId: String) = Unit
}

object NoOpTransferNotificationSink : TransferNotificationSink

interface OperationJournalStore {
    fun observeRecent(limit: Int = 100): Flow<List<OperationJournalRecord>>

    suspend fun getRecord(id: String): OperationJournalRecord?

    suspend fun getInFlightRecords(): List<OperationJournalRecord>

    suspend fun upsertRecord(record: OperationJournalRecord)

    suspend fun updateProgress(
        operationId: String,
        status: OperationStatus,
        completedItems: Int,
        totalItems: Int,
        completedBytes: Long,
        totalBytes: Long,
        errorMessage: String?,
        recoveryMessage: String? = null,
        updatedAtEpochMs: Long,
    )

    suspend fun upsertItem(item: OperationItemRecord): Long

    suspend fun getItemsForOperation(operationId: String): List<OperationItemRecord>

    suspend fun findItemBySource(
        operationId: String,
        source: StorageReference,
    ): OperationItemRecord?

    suspend fun deleteRecord(operationId: String)

    suspend fun clearFinishedHistory()

    /** Removes completed and cancelled records, and failed ones last touched before [olderThanEpochMs]. */
    suspend fun pruneFinishedHistory(olderThanEpochMs: Long)
}

@Singleton
class RoomOperationJournalStore @Inject constructor(
    private val dao: OperationRecordDao,
) : OperationJournalStore {

    override fun observeRecent(limit: Int): Flow<List<OperationJournalRecord>> =
        dao.observeRecent(limit).map { list -> list.map { it.toDomain() } }

    override suspend fun getRecord(id: String): OperationJournalRecord? =
        dao.getById(id)?.toDomain()

    override suspend fun getInFlightRecords(): List<OperationJournalRecord> =
        dao.getInFlightRecords().map { it.toDomain() }

    override suspend fun upsertRecord(record: OperationJournalRecord) {
        dao.upsertRecord(
            OperationRecordEntity(
                id = record.id,
                type = record.type.name,
                status = record.status.name,
                priority = record.priority.name,
                checksumAlgorithm = record.checksumAlgorithm.name,
                conflictPolicy = record.conflictPolicy.name,
                title = record.title,
                sourceSummary = record.sourceSummary,
                destinationSummary = record.destinationSummary,
                destinationProviderId = record.destinationReference?.providerId,
                destinationId = record.destinationReference?.id,
                destinationDisplayPath = record.destinationReference?.displayPath,
                totalItems = record.totalItems,
                completedItems = record.completedItems,
                totalBytes = record.totalBytes,
                completedBytes = record.completedBytes,
                errorMessage = record.errorMessage,
                recoveryMessage = record.recoveryMessage,
                createdAtEpochMs = record.createdAtEpochMs,
                updatedAtEpochMs = record.updatedAtEpochMs,
            ),
        )
    }

    override suspend fun updateProgress(
        operationId: String,
        status: OperationStatus,
        completedItems: Int,
        totalItems: Int,
        completedBytes: Long,
        totalBytes: Long,
        errorMessage: String?,
        recoveryMessage: String?,
        updatedAtEpochMs: Long,
    ) {
        dao.updateProgress(
            id = operationId,
            status = status.name,
            completedItems = completedItems,
            totalItems = totalItems,
            completedBytes = completedBytes,
            totalBytes = totalBytes,
            errorMessage = errorMessage,
            recoveryMessage = recoveryMessage,
            updatedAtEpochMs = updatedAtEpochMs,
        )
    }

    override suspend fun upsertItem(item: OperationItemRecord): Long = dao.upsertItem(
        OperationItemEntity(
            rowId = item.rowId,
            operationId = item.operationId,
            sourceProviderId = item.sourceReference.providerId,
            sourceId = item.sourceReference.id,
            sourceDisplayPath = item.sourceReference.displayPath,
            destinationProviderId = item.destinationReference?.providerId,
            destinationId = item.destinationReference?.id,
            itemName = item.itemName,
            isDirectory = item.isDirectory,
            expectedBytes = item.expectedBytes,
            completedBytes = item.completedBytes,
            status = item.status.name,
            tempReference = item.tempReference,
            sourceFingerprint = item.sourceFingerprint,
            verifiedChecksum = item.verifiedChecksum,
            retryCount = item.retryCount,
            errorMessage = item.errorMessage,
            updatedAtEpochMs = item.updatedAtEpochMs,
        ),
    )

    override suspend fun getItemsForOperation(operationId: String): List<OperationItemRecord> =
        dao.getItemsForOperation(operationId).map { it.toDomain() }

    override suspend fun findItemBySource(
        operationId: String,
        source: StorageReference,
    ): OperationItemRecord? =
        dao.findItemBySource(operationId, source.providerId, source.id)?.toDomain()

    override suspend fun deleteRecord(operationId: String) {
        dao.deleteById(operationId)
    }

    override suspend fun clearFinishedHistory() {
        dao.clearFinishedHistory()
    }

    override suspend fun pruneFinishedHistory(olderThanEpochMs: Long) {
        dao.pruneFinishedHistory(olderThanEpochMs)
    }
}

interface TrashStore {
    fun observeAll(): Flow<List<TrashItem>>
    fun observePage(limit: Int): Flow<List<TrashItem>> = observeAll().map { it.take(limit) }
    fun observeTotalBytes(): Flow<Long> = observeAll().map { list -> list.sumOf { it.sizeBytes } }
    fun observeCount(): Flow<Int>
    suspend fun getAll(): List<TrashItem>
    suspend fun getById(id: String): TrashItem?
    suspend fun getExpired(nowEpochMs: Long): List<TrashItem>
    suspend fun upsert(item: TrashItem)
    suspend fun deleteById(id: String)
    suspend fun deleteByIds(ids: List<String>) = ids.forEach { deleteById(it) }
    suspend fun deleteAll()
}

@Singleton
class RoomTrashStore @Inject constructor(
    private val dao: TrashDao,
) : TrashStore {
    override fun observeAll(): Flow<List<TrashItem>> =
        dao.observeAll().map { list -> list.map { it.toDomain() } }

    override fun observePage(limit: Int): Flow<List<TrashItem>> =
        dao.observePage(limit).map { list -> list.map { it.toDomain() } }

    override fun observeTotalBytes(): Flow<Long> = dao.observeTotalBytes()

    override fun observeCount(): Flow<Int> = dao.observeCount()

    override suspend fun getAll(): List<TrashItem> = dao.getAll().map { it.toDomain() }

    override suspend fun getById(id: String): TrashItem? = dao.getById(id)?.toDomain()

    override suspend fun getExpired(nowEpochMs: Long): List<TrashItem> =
        dao.getExpired(nowEpochMs).map { it.toDomain() }

    override suspend fun upsert(item: TrashItem) {
        dao.upsert(
            TrashItemEntity(
                id = item.id,
                originalProviderId = item.originalReference.providerId,
                originalId = item.originalReference.id,
                originalDisplayPath = item.originalReference.displayPath,
                originalParentProviderId = item.originalParentReference?.providerId,
                originalParentId = item.originalParentReference?.id,
                originalName = item.originalName,
                trashedLocalPath = item.trashedLocalPath,
                isDirectory = item.isDirectory,
                sizeBytes = item.sizeBytes,
                mimeType = item.mimeType,
                deletedAtEpochMs = item.deletedAtEpochMs,
                expiresAtEpochMs = item.expiresAtEpochMs,
            ),
        )
    }

    override suspend fun deleteById(id: String) = dao.deleteById(id)

    // Chunked: SQLite on older Android allows at most 999 bound arguments per statement.
    override suspend fun deleteByIds(ids: List<String>) = ids.chunked(500).forEach { dao.deleteByIds(it) }

    override suspend fun deleteAll() = dao.deleteAll()
}
