package app.aetherfiles.core.indexing

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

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
    ): List<FileEntry>? = withContext(Dispatchers.IO) {
        if (!indexer.state.value.isReady) return@withContext null
        if (query.isBlank() && category == null) return@withContext emptyList()
        dao.search(
            query = escapeLike(query.trim().lowercase()),
            category = category?.name,
            includeHidden = includeHidden,
            scopePath = scopePath?.trimEnd('/'),
            limit = limit,
        )
            .filter { File(it.path).exists() }
            .map { it.toFileEntry() }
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
        val dirPaths = rows.filter { it.isDirectory }.map { it.path }
        val counts = HashMap<String, Int>(dirPaths.size)
        dirPaths.chunked(SQL_CHUNK).forEach { chunk ->
            dao.directChildCounts(chunk, includeHidden).forEach { counts[it.parentPath] = it.childCount }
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
        dao.filesInCategory(rootPath, category.name, includeHidden, limit).map { it.toFileEntry() }
    }

    companion object {
        const val DEFAULT_LIMIT = 500
        private const val CATEGORY_LIMIT = 2000
        private const val SQL_CHUNK = 500
    }
}
