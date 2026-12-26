package app.aetherfiles.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import app.aetherfiles.core.database.entity.CategoryUsage
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.database.entity.IndexedFolder
import app.aetherfiles.core.database.entity.IndexedSubfolder

/**
 * Subtree predicates use the range `path >= p || '/' AND path < p || '0'` ('0' sorts right after
 * '/'), which SQLite answers from the primary key instead of scanning the table. Where another
 * column should drive the lookup, folders are matched with `isDirectory != 0` rather than `= 1`
 * so SQLite doesn't pick the isDirectory index instead.
 */
@Dao
interface FileIndexDao {
    @Upsert
    suspend fun upsertAll(rows: List<FileIndexEntity>)

    @Query("DELETE FROM file_index WHERE rootPath NOT IN (:keepRoots)")
    suspend fun deleteRootsNotIn(keepRoots: List<String>): Int

    @Query("DELETE FROM file_index WHERE path = :path OR (path >= :path || '/' AND path < :path || '0')")
    suspend fun deleteSubtree(path: String): Int

    @Query("SELECT * FROM file_index WHERE path = :path")
    suspend fun get(path: String): FileIndexEntity?

    @Query("SELECT * FROM file_index WHERE path IN (:paths) AND isDirectory != 0 ORDER BY length(path) DESC LIMIT 1")
    suspend fun deepestFolderAmong(paths: List<String>): FileIndexEntity?

    @Query("SELECT COUNT(*) FROM file_index")
    suspend fun count(): Int

    /** Root rows are rewritten by every full scan, so their newest generation is the last scan's start. */
    @Query("SELECT MAX(generation) FROM file_index WHERE parentPath = ''")
    suspend fun lastFullScanEpochMs(): Long?

    /** Name search over the whole index; the inner query reads only the compact name index. */
    @Query(
        """
        SELECT * FROM file_index WHERE rowid IN (
            SELECT rowid FROM file_index
            WHERE parentPath != ''
              AND nameLower LIKE '%' || :query || '%' ESCAPE '\'
              AND (:category IS NULL OR category = :category)
              AND (:includeHidden = 1 OR isHidden = 0)
            ORDER BY modifiedEpochMs DESC
            LIMIT :limit
        )
        ORDER BY modifiedEpochMs DESC
        """,
    )
    suspend fun search(
        query: String,
        category: String?,
        includeHidden: Boolean,
        limit: Int,
    ): List<FileIndexEntity>

    @Query(
        """
        SELECT * FROM file_index
        WHERE path >= :scopePath || '/' AND path < :scopePath || '0'
          AND nameLower LIKE '%' || :query || '%' ESCAPE '\'
          AND (:category IS NULL OR category = :category)
          AND (:includeHidden = 1 OR isHidden = 0)
        ORDER BY modifiedEpochMs DESC
        LIMIT :limit
        """,
    )
    suspend fun searchSubtree(
        query: String,
        category: String?,
        includeHidden: Boolean,
        scopePath: String,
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

    /** Indexed subfolders of [parentPath] with their direct child counts, from the parentPath index alone. */
    @Query(
        """
        SELECT d.path AS path, d.syncedMtimeMs AS syncedMtimeMs,
            (SELECT COUNT(*) FROM file_index c
             WHERE c.parentPath = d.path AND (:includeHidden = 1 OR c.isHidden = 0)) AS childCount
        FROM file_index d
        WHERE d.parentPath = :parentPath AND d.isDirectory != 0
        """,
    )
    suspend fun subfolders(parentPath: String, includeHidden: Boolean): List<IndexedSubfolder>

    @Query("SELECT path, syncedMtimeMs FROM file_index WHERE path IN (:paths)")
    suspend fun folders(paths: List<String>): List<IndexedFolder>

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

    @Query(
        """
        UPDATE file_index
        SET sizeBytes = MAX(0, sizeBytes + :sizeDelta),
            itemCount = MAX(0, itemCount + :itemDelta)
        WHERE path IN (:paths)
        """,
    )
    suspend fun addToTotals(paths: List<String>, sizeDelta: Long, itemDelta: Int)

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
        WHERE isDirectory = 0 AND rootPath = :rootPath AND (:includeHidden = 1 OR isHidden = 0)
        GROUP BY category
        ORDER BY totalBytes DESC
        """,
    )
    suspend fun categoryUsage(rootPath: String, includeHidden: Boolean): List<CategoryUsage>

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
        WHERE isDirectory = 0 AND sizeBytes IN (:sizes) AND (:includeHidden = 1 OR isHidden = 0)
        """,
    )
    suspend fun filesWithSizes(sizes: List<Long>, includeHidden: Boolean): List<FileIndexEntity>

    @Query("SELECT * FROM file_index WHERE rootPath = :rootPath AND isDirectory != 0 AND isHidden = 0 AND parentPath != ''")
    suspend fun visibleFolders(rootPath: String): List<FileIndexEntity>

    /** Every folder that directly holds a file, hidden files included. */
    @Query("SELECT DISTINCT parentPath FROM file_index WHERE rootPath = :rootPath AND isDirectory = 0")
    suspend fun foldersWithFiles(rootPath: String): List<String>

    @Query(
        """
        SELECT * FROM file_index
        WHERE rootPath = :rootPath AND isDirectory = 0 AND isHidden = 0 AND sizeBytes = 0
        ORDER BY modifiedEpochMs DESC
        LIMIT :limit
        """,
    )
    suspend fun emptyFiles(rootPath: String, limit: Int): List<FileIndexEntity>
}
