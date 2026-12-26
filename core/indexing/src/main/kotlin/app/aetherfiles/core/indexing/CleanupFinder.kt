package app.aetherfiles.core.indexing

import app.aetherfiles.core.database.dao.FileIndexDao
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class CleanupKind(
    val title: String,
    val description: String,
    /** Permanent for things that hold no data; everything else goes to the Recycle Bin. */
    val deletesPermanently: Boolean,
) {
    EMPTY_FOLDERS(
        title = "Empty folders",
        description = "Folders with nothing in them, including folders that only hold other empty folders.",
        deletesPermanently = true,
    ),
    EMPTY_FILES(
        title = "Empty files",
        description = "Files with no content (0 bytes).",
        deletesPermanently = true,
    ),
    APP_INSTALLERS(
        title = "App installers",
        description = "APK files. Installed apps don't need them; they go to the Recycle Bin.",
        deletesPermanently = false,
    ),
}

/** [SizedEntry.itemCount] is, for an empty folder, how many empty folders it holds. */
data class CleanupGroup(
    val kind: CleanupKind,
    val items: List<SizedEntry>,
) {
    val totalBytes: Long get() = items.sumOf { it.sizeBytes }
}

/**
 * Finds things that can be cleared in one go. Candidates come from the index; each one is checked
 * on disk, and checked again by [stillClearable] right before it is deleted.
 */
@Singleton
class CleanupFinder @Inject constructor(
    private val dao: FileIndexDao,
) {
    suspend fun scan(rootPath: String): List<CleanupGroup> = withContext(Dispatchers.IO) {
        listOf(
            CleanupGroup(CleanupKind.EMPTY_FOLDERS, emptyFolders(rootPath)),
            CleanupGroup(CleanupKind.EMPTY_FILES, emptyFiles(rootPath)),
            CleanupGroup(CleanupKind.APP_INSTALLERS, installers(rootPath)),
        )
    }

    /** The subset of [entries] that is still safe to clear as [kind]. */
    suspend fun stillClearable(kind: CleanupKind, rootPath: String, entries: List<FileEntry>): List<FileEntry> =
        withContext(Dispatchers.IO) {
            entries.filter { entry ->
                val file = File(entry.reference.id)
                !isProtected(rootPath, file.path) && when (kind) {
                    CleanupKind.EMPTY_FOLDERS -> isEmptyTree(file)
                    CleanupKind.EMPTY_FILES -> file.isFile && file.length() == 0L
                    CleanupKind.APP_INSTALLERS -> file.isFile
                }
            }
        }

    private suspend fun emptyFolders(rootPath: String): List<SizedEntry> {
        val folders = dao.visibleFolders(rootPath)
        val holdsFiles = HashSet<String>()
        for (path in dao.foldersWithFiles(rootPath)) {
            var current = path
            while (current.length > rootPath.length && holdsFiles.add(current)) {
                current = current.substringBeforeLast('/')
            }
        }
        val empty = ArrayList<FileEntry>()
        for (row in folders) {
            currentCoroutineContext().ensureActive()
            if (row.path in holdsFiles || isProtected(rootPath, row.path)) continue
            if (isEmptyTree(File(row.path))) empty += row.toFileEntry()
        }
        val emptyPaths = empty.mapTo(HashSet()) { it.reference.id }
        // List only the outermost folder of each empty tree; deleting it clears the ones inside.
        return empty
            .filter { it.reference.id.substringBeforeLast('/') !in emptyPaths }
            .map { top ->
                val prefix = top.reference.id + "/"
                SizedEntry(top, 0L, emptyPaths.count { it.startsWith(prefix) })
            }
            .sortedBy { it.entry.reference.id.lowercase(Locale.ROOT) }
            .take(MAX_ITEMS)
    }

    private suspend fun emptyFiles(rootPath: String): List<SizedEntry> =
        dao.emptyFiles(rootPath, MAX_ITEMS)
            .filter { !isProtected(rootPath, it.path) }
            .filter { File(it.path).let { f -> f.isFile && f.length() == 0L } }
            .map { SizedEntry(it.toFileEntry(), 0L, 0) }

    private suspend fun installers(rootPath: String): List<SizedEntry> =
        dao.filesInCategory(rootPath, FileCategory.APKS.name, includeHidden = false, limit = MAX_ITEMS)
            .filter { !isProtected(rootPath, it.path) && File(it.path).isFile }
            .map { SizedEntry(it.toFileEntry(), it.sizeBytes, 0) }

    /** Android/ belongs to the system and apps; standard top-level folders are expected to exist. */
    private fun isProtected(rootPath: String, path: String): Boolean {
        if (!path.startsWith("$rootPath/")) return true
        val relative = path.removePrefix("$rootPath/")
        val top = relative.substringBefore('/')
        if (top.equals("Android", ignoreCase = true)) return true
        if ('/' !in relative && STANDARD_FOLDERS.any { it.equals(top, ignoreCase = true) }) return true
        return relative.split('/').any { it.startsWith('.') }
    }

    /** True only for a real folder whose whole tree holds nothing but empty, visible folders. */
    private fun isEmptyTree(dir: File, budget: IntArray = intArrayOf(MAX_TREE_ENTRIES)): Boolean {
        if (!dir.isDirectory || Files.isSymbolicLink(dir.toPath())) return false
        val children = dir.listFiles() ?: return false
        for (child in children) {
            if (--budget[0] < 0) return false
            if (child.name.startsWith('.')) return false
            if (!child.isDirectory || Files.isSymbolicLink(child.toPath())) return false
            if (!isEmptyTree(child, budget)) return false
        }
        return true
    }

    private companion object {
        const val MAX_ITEMS = 500
        const val MAX_TREE_ENTRIES = 2_000
        val STANDARD_FOLDERS = listOf(
            "Alarms", "Audiobooks", "DCIM", "Documents", "Download", "Movies", "Music",
            "Notifications", "Pictures", "Podcasts", "Recordings", "Ringtones",
        )
    }
}
