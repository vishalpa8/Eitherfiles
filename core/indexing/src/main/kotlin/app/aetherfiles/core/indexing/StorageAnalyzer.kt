package app.aetherfiles.core.indexing

import android.os.StatFs
import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class AnalyzedVolume(
    val path: String,
    val label: String,
    val totalBytes: Long,
    val freeBytes: Long,
    val indexedBytes: Long,
)

data class SizedEntry(
    val entry: FileEntry,
    val sizeBytes: Long,
    val itemCount: Int,
)

data class CategoryShare(
    val category: FileCategory,
    val totalBytes: Long,
    val fileCount: Int,
)

@Singleton
class StorageAnalyzer @Inject constructor(
    private val dao: FileIndexDao,
    private val rootDiscoverer: LocalRootDiscoverer,
    private val indexer: FileIndexer,
) {
    suspend fun volumes(): List<AnalyzedVolume> = withContext(Dispatchers.IO) {
        rootDiscoverer.discoverRoots().mapNotNull { root ->
            val path = root.directory.absolutePath
            val (total, free) = runCatching {
                val stat = StatFs(path)
                stat.totalBytes to stat.availableBytes
            }.getOrDefault(root.directory.totalSpace to root.directory.usableSpace)
            if (total <= 0L) return@mapNotNull null
            val used = (total - free).coerceAtLeast(0L)
            val rawIndexed = dao.get(path)?.sizeBytes ?: 0L
            AnalyzedVolume(
                path = path,
                label = root.label,
                totalBytes = total,
                freeBytes = free.coerceIn(0L, total),
                indexedBytes = rawIndexed.coerceIn(0L, used),
            )
        }
    }

    suspend fun children(path: String, includeHidden: Boolean): List<SizedEntry> = withContext(Dispatchers.IO) {
        indexer.withoutVanished(dao.childrenBySize(path, includeHidden))
            .map { SizedEntry(it.toFileEntry(), it.sizeBytes, it.itemCount) }
    }

    suspend fun largestFiles(rootPath: String, includeHidden: Boolean, limit: Int = 100): List<SizedEntry> =
        withContext(Dispatchers.IO) {
            indexer.withoutVanished(dao.largestFiles(rootPath, includeHidden, limit))
                .map { SizedEntry(it.toFileEntry(), it.sizeBytes, 0) }
        }

    suspend fun categories(rootPath: String, includeHidden: Boolean = false): List<CategoryShare> =
        withContext(Dispatchers.IO) {
            dao.categoryUsage(rootPath, includeHidden).map {
                CategoryShare(
                    category = runCatching { FileCategory.valueOf(it.category) }.getOrDefault(FileCategory.OTHER),
                    totalBytes = it.totalBytes,
                    fileCount = it.fileCount,
                )
            }
        }
}
