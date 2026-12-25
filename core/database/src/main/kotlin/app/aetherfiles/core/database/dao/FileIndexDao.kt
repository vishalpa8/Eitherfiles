package app.aetherfiles.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import app.aetherfiles.core.database.entity.CategoryUsage
import app.aetherfiles.core.database.entity.DirectChildCount
import app.aetherfiles.core.database.entity.FileIndexEntity

@Dao
interface FileIndexDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<FileIndexEntity>)

    @Query("DELETE FROM file_index WHERE rootPath = :rootPath AND generation != :generation")
    suspend fun deleteStaleForRoot(rootPath: String, generation: Long)

    @Query("DELETE FROM file_index WHERE rootPath NOT IN (:keepRoots)")
    suspend fun deleteRootsNotIn(keepRoots: List<String>)

    @Query("DELETE FROM file_index WHERE path = :path OR substr(path, 1, length(:path) + 1) = :path || '/'")
    suspend fun deleteSubtree(path: String)

    @Query("SELECT * FROM file_index WHERE path = :path")
    suspend fun get(path: String): FileIndexEntity?

    @Query("SELECT COUNT(*) FROM file_index")
    suspend fun count(): Int

    @Query("SELECT MAX(generation) FROM file_index")
    suspend fun latestGeneration(): Long?

    @Query(
        """
        SELECT * FROM file_index
        WHERE nameLower LIKE '%' || :query || '%' ESCAPE '\'
          AND (:category IS NULL OR category = :category)
          AND (:includeHidden = 1 OR isHidden = 0)
          AND (:scopePath IS NULL OR substr(path, 1, length(:scopePath) + 1) = :scopePath || '/')
        ORDER BY modifiedEpochMs DESC
        LIMIT :limit
        """,
    )
    suspend fun search(
        query: String,
        category: String?,
        includeHidden: Boolean,
        scopePath: String?,
        limit: Int,
    ): List<FileIndexEntity>

    @Query(
        """
        SELECT * FROM file_index
        WHERE parentPath = :parentPath AND (:includeHidden = 1 OR isHidden = 0)
        ORDER BY sizeBytes DESC
        """,
    )
    suspend fun childrenBySize(parentPath: String, includeHidden: Boolean): List<FileIndexEntity>

    @Query(
        """
        SELECT parentPath, COUNT(*) AS childCount FROM file_index
        WHERE parentPath IN (:parentPaths) AND (:includeHidden = 1 OR isHidden = 0)
        GROUP BY parentPath
        """,
    )
    suspend fun directChildCounts(parentPaths: List<String>, includeHidden: Boolean): List<DirectChildCount>

    @Query(
        """
        SELECT * FROM file_index
        WHERE isDirectory = 0 AND rootPath = :rootPath AND category = :category
          AND (:includeHidden = 1 OR isHidden = 0)
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """,
    )
    suspend fun filesInCategory(rootPath: String, category: String, includeHidden: Boolean, limit: Int): List<FileIndexEntity>

    @Query("SELECT COALESCE(SUM(sizeBytes), 0) FROM file_index WHERE parentPath = :parentPath")
    suspend fun sumChildrenSize(parentPath: String): Long

    @Query("SELECT COALESCE(SUM(itemCount + 1), 0) FROM file_index WHERE parentPath = :parentPath")
    suspend fun sumChildrenItems(parentPath: String): Int

    @Query("UPDATE file_index SET sizeBytes = :sizeBytes, itemCount = :itemCount WHERE path = :path")
    suspend fun updateTotals(path: String, sizeBytes: Long, itemCount: Int)

    @Query(
        """
        SELECT * FROM file_index
        WHERE isDirectory = 0 AND rootPath = :rootPath AND (:includeHidden = 1 OR isHidden = 0)
        ORDER BY sizeBytes DESC
        LIMIT :limit
        """,
    )
    suspend fun largestFiles(rootPath: String, includeHidden: Boolean, limit: Int): List<FileIndexEntity>

    @Query(
        """
        SELECT category, SUM(sizeBytes) AS totalBytes, COUNT(*) AS fileCount FROM file_index
        WHERE isDirectory = 0 AND rootPath = :rootPath
        GROUP BY category
        ORDER BY totalBytes DESC
        """,
    )
    suspend fun categoryUsage(rootPath: String): List<CategoryUsage>

    @Query(
        """
        SELECT sizeBytes FROM file_index
        WHERE isDirectory = 0 AND sizeBytes >= :minSizeBytes AND (:includeHidden = 1 OR isHidden = 0)
        GROUP BY sizeBytes HAVING COUNT(*) > 1
        ORDER BY sizeBytes DESC
        """,
    )
    suspend fun duplicateSizeCandidates(minSizeBytes: Long, includeHidden: Boolean): List<Long>

    @Query(
        """
        SELECT * FROM file_index
        WHERE isDirectory = 0 AND sizeBytes = :sizeBytes AND (:includeHidden = 1 OR isHidden = 0)
        """,
    )
    suspend fun filesWithSize(sizeBytes: Long, includeHidden: Boolean): List<FileIndexEntity>
}
