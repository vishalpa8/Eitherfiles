package app.aetherfiles.core.indexing

import android.os.StatFs
import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.local.LocalRootDiscoverer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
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
) {
    suspend fun volumes(): List<AnalyzedVolume> = withContext(Dispatchers.IO) {
        rootDiscoverer.discoverRoots().map { root ->
            val path = root.directory.absolutePath
            val (total, free) = runCatching {
                val stat = StatFs(path)
                stat.totalBytes to stat.availableBytes
            }.getOrDefault(root.directory.totalSpace to root.directory.usableSpace)
            AnalyzedVolume(
                path = path,
                label = root.label,
                totalBytes = total,
                freeBytes = free,
                indexedBytes = dao.get(path)?.sizeBytes ?: 0L,
            )
        }
    }

    suspend fun children(path: String, includeHidden: Boolean): List<SizedEntry> = withContext(Dispatchers.IO) {
        dao.childrenBySize(path, includeHidden)
            .filter { File(it.path).exists() }
            .map { SizedEntry(it.toFileEntry(), it.sizeBytes, it.itemCount) }
    }

    suspend fun largestFiles(rootPath: String, includeHidden: Boolean, limit: Int = 100): List<SizedEntry> =
        withContext(Dispatchers.IO) {
            dao.largestFiles(rootPath, includeHidden, limit)
                .filter { File(it.path).exists() }
                .map { SizedEntry(it.toFileEntry(), it.sizeBytes, 0) }
        }

    suspend fun categories(rootPath: String): List<CategoryShare> = withContext(Dispatchers.IO) {
        dao.categoryUsage(rootPath).map {
            CategoryShare(
                category = runCatching { FileCategory.valueOf(it.category) }.getOrDefault(FileCategory.OTHER),
                totalBytes = it.totalBytes,
                fileCount = it.fileCount,
            )
        }
    }
}
