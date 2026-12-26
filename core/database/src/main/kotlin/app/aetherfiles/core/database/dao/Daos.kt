package app.aetherfiles.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import app.aetherfiles.core.database.entity.FavoriteEntity
import app.aetherfiles.core.database.entity.OperationItemEntity
import app.aetherfiles.core.database.entity.OperationRecordEntity
import app.aetherfiles.core.database.entity.RecentAccessEntity
import app.aetherfiles.core.database.entity.SafGrantEntity
import app.aetherfiles.core.database.entity.TrashItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface OperationRecordDao {
    @Query("SELECT * FROM operation_records ORDER BY createdAtEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<OperationRecordEntity>>

    @Query("SELECT * FROM operation_records WHERE status IN ('QUEUED', 'RUNNING', 'PAUSED') ORDER BY createdAtEpochMs DESC")
    fun observeActive(): Flow<List<OperationRecordEntity>>

    @Query("SELECT * FROM operation_records WHERE status IN ('QUEUED', 'RUNNING') ORDER BY createdAtEpochMs ASC")
    suspend fun getInFlightRecords(): List<OperationRecordEntity>

    @Query("SELECT * FROM operation_records WHERE id = :id")
    suspend fun getById(id: String): OperationRecordEntity?

    /**
     * Uses SQLite ON CONFLICT DO UPDATE instead of INSERT OR REPLACE, which would DELETE and
     * re-insert the parent row and cascade-delete every child row in `operation_items`.
     */
    @Upsert
    suspend fun upsertRecord(record: OperationRecordEntity)

    @Query(
        """
        UPDATE operation_records
        SET status = :status,
            completedItems = :completedItems,
            totalItems = :totalItems,
            completedBytes = :completedBytes,
            totalBytes = :totalBytes,
            errorMessage = :errorMessage,
            recoveryMessage = :recoveryMessage,
            updatedAtEpochMs = :updatedAtEpochMs
        WHERE id = :id
        """,
    )
    suspend fun updateProgress(
        id: String,
        status: String,
        completedItems: Int,
        totalItems: Int,
        completedBytes: Long,
        totalBytes: Long,
        errorMessage: String?,
        recoveryMessage: String?,
        updatedAtEpochMs: Long,
    )

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItem(item: OperationItemEntity): Long

    @Query("SELECT * FROM operation_items WHERE operationId = :operationId ORDER BY rowId ASC")
    suspend fun getItemsForOperation(operationId: String): List<OperationItemEntity>

    @Query("SELECT * FROM operation_items WHERE operationId = :operationId AND sourceProviderId = :sourceProviderId AND sourceId = :sourceId LIMIT 1")
    suspend fun findItemBySource(
        operationId: String,
        sourceProviderId: String,
        sourceId: String,
    ): OperationItemEntity?

    @Query("DELETE FROM operation_records WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM operation_records WHERE status NOT IN ('QUEUED', 'RUNNING', 'PAUSED')")
    suspend fun clearFinishedHistory()

    /** Drops finished records the user can no longer act on: done or cancelled ones, and old failures. */
    @Query(
        """
        DELETE FROM operation_records
        WHERE status IN ('COMPLETED', 'CANCELLED')
           OR (status NOT IN ('QUEUED', 'RUNNING', 'PAUSED') AND updatedAtEpochMs < :olderThanEpochMs)
        """,
    )
    suspend fun pruneFinishedHistory(olderThanEpochMs: Long)
}

@Dao
interface TrashDao {
    @Query("SELECT * FROM trash_items ORDER BY deletedAtEpochMs DESC")
    fun observeAll(): Flow<List<TrashItemEntity>>

    @Query("SELECT * FROM trash_items ORDER BY deletedAtEpochMs DESC LIMIT :limit")
    fun observePage(limit: Int): Flow<List<TrashItemEntity>>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM trash_items")
    fun observeTotalBytes(): Flow<Long>

    @Query("SELECT COUNT(*) FROM trash_items")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM trash_items ORDER BY deletedAtEpochMs DESC")
    suspend fun getAll(): List<TrashItemEntity>

    @Query("SELECT * FROM trash_items WHERE id = :id")
    suspend fun getById(id: String): TrashItemEntity?

    @Query("SELECT * FROM trash_items WHERE expiresAtEpochMs <= :nowEpochMs")
    suspend fun getExpired(nowEpochMs: Long): List<TrashItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: TrashItemEntity)

    @Query("DELETE FROM trash_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM trash_items WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM trash_items")
    suspend fun deleteAll()
}

@Dao
interface FavoriteDao {
    @Query("SELECT * FROM favorites ORDER BY addedAtEpochMs DESC")
    fun observeAll(): Flow<List<FavoriteEntity>>

    @Query("SELECT * FROM favorites ORDER BY addedAtEpochMs DESC")
    suspend fun getAll(): List<FavoriteEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE stableKey = :stableKey)")
    fun observeIsFavorite(stableKey: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE stableKey = :stableKey)")
    suspend fun isFavorite(stableKey: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: FavoriteEntity)

    @Query("DELETE FROM favorites WHERE stableKey = :stableKey")
    suspend fun deleteByKey(stableKey: String)
}

@Dao
interface RecentAccessDao {
    @Query("SELECT * FROM recent_access ORDER BY lastAccessedEpochMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 24): Flow<List<RecentAccessEntity>>

    @Query("SELECT * FROM recent_access ORDER BY lastAccessedEpochMs DESC")
    suspend fun getAll(): List<RecentAccessEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: RecentAccessEntity)

    @Query("DELETE FROM recent_access WHERE stableKey = :stableKey")
    suspend fun deleteByKey(stableKey: String)

    @Query(
        """
        DELETE FROM recent_access
        WHERE stableKey NOT IN (
            SELECT stableKey FROM recent_access ORDER BY lastAccessedEpochMs DESC LIMIT :keepCount
        )
        """,
    )
    suspend fun pruneToLatest(keepCount: Int = 60)

    @Query("DELETE FROM recent_access")
    suspend fun clearAll()
}

@Dao
interface SafGrantDao {
    @Query("SELECT * FROM saf_grants ORDER BY grantedAtEpochMs DESC")
    fun observeAll(): Flow<List<SafGrantEntity>>

    @Query("SELECT * FROM saf_grants ORDER BY grantedAtEpochMs DESC")
    suspend fun getAll(): List<SafGrantEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: SafGrantEntity)

    @Query("DELETE FROM saf_grants WHERE treeUri = :treeUri")
    suspend fun deleteByUri(treeUri: String)
}
