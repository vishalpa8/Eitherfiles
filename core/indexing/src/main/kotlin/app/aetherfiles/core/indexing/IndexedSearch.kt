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

    companion object {
        const val DEFAULT_LIMIT = 500
    }
}
