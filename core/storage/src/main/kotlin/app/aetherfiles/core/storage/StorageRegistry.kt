package app.aetherfiles.core.storage

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import app.aetherfiles.core.database.dao.FavoriteDao
import app.aetherfiles.core.database.dao.RecentAccessDao
import app.aetherfiles.core.database.entity.FavoriteEntity
import app.aetherfiles.core.database.entity.RecentAccessEntity
import app.aetherfiles.core.database.preferences.AppPreferencesRepository
import app.aetherfiles.core.model.FavoriteLocation
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.MediaCategoryRoot
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.mediastore.MediaStoreStorageProvider
import app.aetherfiles.core.storage.saf.SafStorageProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StorageRegistry @Inject constructor(
    @ApplicationContext private val context: Context,
    val localProvider: LocalStorageProvider,
    val safProvider: SafStorageProvider,
    val mediaStoreProvider: MediaStoreStorageProvider,
    private val favoriteDao: FavoriteDao,
    private val recentAccessDao: RecentAccessDao,
    private val preferencesRepository: AppPreferencesRepository,
) {
    private val pruneMutex = Mutex()

    private val providers: Map<String, StorageProvider> = mapOf(
        localProvider.providerId to localProvider,
        safProvider.providerId to safProvider,
        mediaStoreProvider.providerId to mediaStoreProvider,
    )

    fun providerFor(providerId: String): StorageProvider =
        providers[providerId] ?: throw IllegalArgumentException("Unknown storage provider: $providerId")

    fun providerFor(reference: StorageReference): StorageProvider = providerFor(reference.providerId)

    suspend fun listAllLocations(): List<StorageLocation> {
        val local = localProvider.listLocations()
        pruneDisconnectedDeviceData(local, activeSafLocations = null)
        return local
    }

    /**
     * Automatically removes favorites, recent access history, and saved folder filters pointing to
     * revoked SAF trees, while keeping user favorites intact when removable SD/USB media is merely
     * temporarily unmounted.
     */
    suspend fun pruneDisconnectedDeviceData(
        activeLocalLocations: List<StorageLocation>? = null,
        activeSafLocations: List<StorageLocation>? = null,
    ) = withContext(Dispatchers.IO) {
        pruneMutex.withLock {
            val localRoots = (activeLocalLocations ?: localProvider.listLocations())
                .map { runCatching { File(it.rootReference.id).canonicalPath }.getOrDefault(it.rootReference.id) }
            // Only prune SAF entries when the persisted URI grant itself was revoked — never on
            // transient unmount of an SD card or USB drive.
            val persistedSafTrees = runCatching {
                context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
            }.getOrNull() ?: (activeSafLocations ?: safProvider.listLocations())
                .map { it.rootReference.id.substringBefore("||") }
                .toSet()

            fun isSafGrantActive(referenceId: String): Boolean =
                referenceId.substringBefore("||") in persistedSafTrees

            fun isLocationMounted(providerId: String, referenceId: String): Boolean = when (providerId) {
                LocalStorageProvider.PROVIDER_ID -> {
                    val canonical = runCatching { File(referenceId).canonicalPath }.getOrDefault(referenceId)
                    localRoots.isEmpty() || localRoots.any { root ->
                        canonical == root || canonical.startsWith("$root${File.separator}")
                    }
                }
                SafStorageProvider.PROVIDER_ID -> isSafGrantActive(referenceId)
                else -> true
            }

            // Favorites on removable local volumes survive temporary unmount; revoked SAF grants are pruned.
            favoriteDao.getAll().forEach { fav ->
                if (fav.providerId == SafStorageProvider.PROVIDER_ID && !isSafGrantActive(fav.referenceId)) {
                    favoriteDao.deleteByKey(fav.stableKey)
                }
            }
            recentAccessDao.getAll().forEach { recent ->
                if (!isLocationMounted(recent.providerId, recent.referenceId)) {
                    recentAccessDao.deleteByKey(recent.stableKey)
                }
            }
            // Keys are StorageReference.stableKey values: "providerId::id".
            preferencesRepository.pruneFolderFiltersNotMatching { folderKey ->
                val sepIdx = folderKey.indexOf("::")
                if (sepIdx <= 0) true
                else {
                    val providerId = folderKey.substring(0, sepIdx)
                    val refId = folderKey.substring(sepIdx + 2)
                    if (providerId == SafStorageProvider.PROVIDER_ID) isSafGrantActive(refId) else true
                }
            }
        }
    }

    suspend fun listMediaCategoryLocations(): List<StorageLocation> = mediaStoreProvider.listLocations()

    fun mediaRootReference(root: MediaCategoryRoot): StorageReference = mediaStoreProvider.rootReference(root)

    fun observeFavorites(): Flow<List<FavoriteLocation>> =
        favoriteDao.observeAll().map { list -> list.map { it.toDomain() } }

    fun observeIsFavorite(reference: StorageReference): Flow<Boolean> =
        favoriteDao.observeIsFavorite(reference.stableKey)

    suspend fun toggleFavorite(entry: FileEntry): Boolean {
        val key = entry.reference.stableKey
        return if (favoriteDao.isFavorite(key)) {
            favoriteDao.deleteByKey(key)
            false
        } else {
            favoriteDao.upsert(
                FavoriteEntity(
                    stableKey = key,
                    providerId = entry.reference.providerId,
                    referenceId = entry.reference.id,
                    displayPath = entry.reference.displayPath,
                    label = entry.name,
                    isDirectory = entry.isDirectory,
                    addedAtEpochMs = System.currentTimeMillis(),
                ),
            )
            true
        }
    }

    suspend fun removeFavorite(reference: StorageReference) {
        favoriteDao.deleteByKey(reference.stableKey)
    }

    suspend fun recordRecentAccess(entry: FileEntry) {
        recentAccessDao.upsert(
            RecentAccessEntity(
                stableKey = entry.reference.stableKey,
                providerId = entry.reference.providerId,
                referenceId = entry.reference.id,
                displayPath = entry.reference.displayPath,
                name = entry.name,
                isDirectory = entry.isDirectory,
                sizeBytes = entry.sizeBytes,
                mimeType = entry.mimeType,
                lastAccessedEpochMs = System.currentTimeMillis(),
            ),
        )
        recentAccessDao.pruneToLatest(MAX_RECENT_FILES)
    }

    fun observeRecentAccessed(limit: Int = MAX_RECENT_FILES): Flow<List<RecentAccessEntity>> =
        recentAccessDao.observeRecent(limit)

    /** Most recently opened files first (LRU), skipping local files that no longer exist. */
    fun observeRecentFiles(limit: Int = MAX_RECENT_FILES): Flow<List<FileEntry>> =
        recentAccessDao.observeRecent(limit).map { rows ->
            rows.filter { row ->
                row.providerId != LocalStorageProvider.PROVIDER_ID || File(row.referenceId).exists()
            }.map { row ->
                val ext = FileFormatters.extractExtension(row.name, row.isDirectory)
                FileEntry(
                    reference = StorageReference(row.providerId, row.referenceId, row.displayPath),
                    name = row.name,
                    parentReference = null,
                    isDirectory = row.isDirectory,
                    sizeBytes = row.sizeBytes,
                    lastModifiedEpochMs = row.lastAccessedEpochMs,
                    mimeType = row.mimeType,
                    extension = ext,
                    category = FileFormatters.classifyCategory(row.isDirectory, ext, row.mimeType),
                    isHidden = row.name.startsWith("."),
                )
            }
        }.flowOn(Dispatchers.IO)

    /** The item's path on this device, for tools that read files directly; null when it has none. */
    suspend fun localPathOf(reference: StorageReference): String? = withContext(Dispatchers.IO) {
        when (reference.providerId) {
            LocalStorageProvider.PROVIDER_ID -> reference.id
            MediaStoreStorageProvider.PROVIDER_ID -> mediaStoreProvider.filePath(reference)
            else -> null
        }
    }

    fun resolveShareableUri(reference: StorageReference): Uri? = runCatching {
        when (reference.providerId) {
            LocalStorageProvider.PROVIDER_ID -> {
                val file = File(reference.id)
                val canonical = file.canonicalFile
                if (!canonical.isFile) return@runCatching null
                val ownAppData = "/Android/data/${context.packageName}"
                if (canonical.path.contains("$ownAppData/") || canonical.path.endsWith(ownAppData)) {
                    return@runCatching null
                }
                runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", canonical) }
                    .getOrNull()
                    ?: VolumeFileProvider.uriFor(context, canonical)
            }
            SafStorageProvider.PROVIDER_ID -> safProvider.getDocumentContentUri(reference)
            MediaStoreStorageProvider.PROVIDER_ID -> reference.id.toUri()
            else -> null
        }
    }.getOrNull()

    private companion object {
        const val MAX_RECENT_FILES = 5
    }
}

/** The path of a plain local file, which thumbnails can read directly; null for media and SAF items. */
val FileEntry.localFilePath: String?
    get() = reference.id.takeIf { reference.providerId == LocalStorageProvider.PROVIDER_ID }

/** True for items with a file path on this device ([StorageRegistry.localPathOf]); SAF documents have none. */
val StorageReference.hasFilePath: Boolean
    get() = providerId == LocalStorageProvider.PROVIDER_ID || providerId == MediaStoreStorageProvider.PROVIDER_ID
