package app.aetherfiles.core.indexing

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class IndexedSearchResult(
    val entries: List<FileEntry>,
    val isTruncated: Boolean,
)

/** Instant name search over the file index. Returns null when the index can't answer yet. */
@Singleton
class IndexedSearch @Inject constructor(
    private val dao: FileIndexDao,
    private val indexer: FileIndexer,
) {
    suspend fun search(
        query: String,
        category: FileCategory?,
        includeHidden: Boolean,
        scopePath: String? = null,
        limit: Int = DEFAULT_LIMIT,
    ): List<FileEntry>? = searchWithStatus(query, category, includeHidden, scopePath, limit)?.entries

    suspend fun searchWithStatus(
        query: String,
        category: FileCategory?,
        includeHidden: Boolean,
        scopePath: String? = null,
        limit: Int = DEFAULT_LIMIT,
    ): IndexedSearchResult? = withContext(Dispatchers.IO) {
        if (!indexer.state.value.isReady) return@withContext null
        if (query.isBlank() && category == null) return@withContext IndexedSearchResult(emptyList(), isTruncated = false)
        val pattern = escapeLike(query.trim().lowercase(Locale.ROOT))
        val scope = scopePath?.trimEnd('/')
        // When searching inside an explicitly opened hidden folder, don't filter out all its descendants.
        val effectiveIncludeHidden = includeHidden || (scope != null && isInsideHiddenPath(scope))
        val fetchLimit = limit + 1
        val rows = if (scope == null) {
            dao.search(pattern, category?.name, effectiveIncludeHidden, fetchLimit)
        } else {
            dao.searchSubtree(pattern, category?.name, effectiveIncludeHidden, scope, fetchLimit)
        }
        val hitLimit = rows.size > limit
        val surviving = indexer.withoutVanished(rows).take(limit).map { it.toFileEntry() }
        IndexedSearchResult(entries = surviving, isTruncated = hitLimit)
    }

    /**
     * A folder's children as last indexed, for showing a folder instantly before the live listing
     * arrives. Returns null when the folder isn't indexed.
     */
    suspend fun children(path: String, includeHidden: Boolean): List<FileEntry>? = withContext(Dispatchers.IO) {
        if (!indexer.state.value.isReady) return@withContext null
        val folder = dao.get(path) ?: return@withContext null
        if (!folder.isDirectory) return@withContext null
        val rows = dao.childrenBySize(path, includeHidden)
        val counts = if (rows.any { it.isDirectory }) {
            dao.subfolders(path, includeHidden).associate { it.path to it.childCount }
        } else {
            emptyMap()
        }
        rows.map { row ->
            val entry = row.toFileEntry()
            if (row.isDirectory) entry.copy(childCount = counts[row.path] ?: 0) else entry
        }
    }

    /** Files of one [category] under [rootPath], largest first. */
    suspend fun filesInCategory(
        rootPath: String,
        category: FileCategory,
        includeHidden: Boolean,
        limit: Int = CATEGORY_LIMIT,
    ): List<FileEntry> = withContext(Dispatchers.IO) {
        indexer.withoutVanished(dao.filesInCategory(rootPath, category.name, includeHidden, limit)).map { it.toFileEntry() }
    }

    private fun isInsideHiddenPath(path: String): Boolean =
        path.split('/').any { it.startsWith('.') && it != "." && it != ".." }

    companion object {
        const val DEFAULT_LIMIT = 500
        private const val CATEGORY_LIMIT = 2000
    }
}
