package app.aetherfiles.core.storage.mediastore

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.core.net.toUri
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.CappedListing
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.MediaCategoryRoot
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * MediaStore-backed provider for Images, Videos, Audio, Documents, Downloads, and Recent Files.
 * Keeps Aether Files useful even when MANAGE_EXTERNAL_STORAGE is declined.
 */
@Singleton
class MediaStoreStorageProvider @Inject constructor(
    @ApplicationContext private val context: Context,
) : StorageProvider {

    override val providerId: String = PROVIDER_ID
    override val providerType: StorageProviderType = StorageProviderType.MEDIA_STORE

    override suspend fun listLocations(): List<StorageLocation> = MediaCategoryRoot.entries.map { root ->
        StorageLocation(
            id = root.id,
            providerId = providerId,
            providerType = StorageProviderType.MEDIA_STORE,
            label = root.label,
            subtitle = "Media library",
            rootReference = rootReference(root),
            totalBytes = null,
            availableBytes = null,
            capabilities = FileCapabilities.READ_ONLY,
        )
    }

    override suspend fun listChildren(
        directory: StorageReference,
        showHidden: Boolean,
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val categoryRoot = MediaCategoryRoot.entries.firstOrNull { it.id == directory.id }
                ?: throw IOException("Unsupported MediaStore container: ${directory.id}")
            // One extra row tells whether the category holds more than is listed.
            val rows = queryCategory(categoryRoot, limit = CATEGORY_LIST_CAP + 1, showHidden = showHidden)
            if (rows.size > CATEGORY_LIST_CAP) CappedListing(rows.take(CATEGORY_LIST_CAP), CATEGORY_LIST_CAP) else rows
        }
    }

    suspend fun queryRecentFiles(limit: Int = 12): List<FileEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val collection = MediaStore.Files.getContentUri("external")
            val selection = "${MediaStore.Files.FileColumns.SIZE} > 0 AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} IS NOT NULL"
            queryCollection(
                collection = collection,
                selection = selection,
                selectionArgs = null,
                parentRef = null,
                limit = limit,
                showHidden = false,
            )
        }.getOrDefault(emptyList())
    }

    override suspend fun stat(reference: StorageReference): Result<FileMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val categoryRoot = MediaCategoryRoot.entries.firstOrNull { it.id == reference.id }
            if (categoryRoot != null) {
                return@runCatching FileMetadata(
                    entry = FileEntry(
                        reference = reference,
                        name = categoryRoot.label,
                        parentReference = null,
                        isDirectory = true,
                        sizeBytes = 0L,
                        lastModifiedEpochMs = 0L,
                        mimeType = null,
                        extension = "",
                        category = app.aetherfiles.core.model.FileCategory.FOLDERS,
                        isHidden = false,
                        capabilities = FileCapabilities.READ_ONLY,
                    ),
                    isReadable = true,
                    isWritable = false,
                    contentUriString = null,
                )
            }
            val uri = reference.id.toUri()
            val projection = arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED,
                MediaStore.MediaColumns.MIME_TYPE,
            )
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                if (!cursor.moveToFirst()) throw IOException("Media item not found.")
                val name = cursor.getString(0) ?: "Media File"
                val size = cursor.getLong(1).coerceAtLeast(0L)
                val modifiedMs = cursor.getLong(2) * 1000L
                val mime = cursor.getString(3)
                val ext = FileFormatters.extractExtension(name, false)
                FileMetadata(
                    entry = FileEntry(
                        reference = reference,
                        name = name,
                        parentReference = null,
                        isDirectory = false,
                        sizeBytes = size,
                        lastModifiedEpochMs = modifiedMs,
                        mimeType = mime,
                        extension = ext,
                        category = FileFormatters.classifyCategory(false, ext, mime),
                        isHidden = name.startsWith('.'),
                        capabilities = MEDIA_CAPABILITIES,
                    ),
                    isReadable = true,
                    isWritable = false,
                    contentUriString = uri.toString(),
                )
            } ?: throw IOException("Unable to inspect media item.")
        }
    }

    override suspend fun exists(reference: StorageReference): Boolean = withContext(Dispatchers.IO) {
        if (MediaCategoryRoot.entries.any { it.id == reference.id }) return@withContext true
        runCatching {
            context.contentResolver.query(
                reference.id.toUri(),
                arrayOf(MediaStore.MediaColumns._ID),
                null,
                null,
                null,
            )?.use { it.moveToFirst() } == true
        }.getOrDefault(false)
    }

    override suspend fun resolveChild(parent: StorageReference, name: String): StorageReference? = null

    override suspend fun createDirectory(parent: StorageReference, name: String): Result<FileEntry> =
        Result.failure(UnsupportedOperationException("Creating folders is not supported inside MediaStore categories."))

    override suspend fun createFile(
        parent: StorageReference,
        name: String,
        mimeType: String,
    ): Result<FileEntry> =
        Result.failure(UnsupportedOperationException("Direct file creation is not supported inside MediaStore categories."))

    override suspend fun rename(reference: StorageReference, newName: String): Result<FileEntry> =
        Result.failure(UnsupportedOperationException("Renaming inside MediaStore views requires local or SAF storage."))

    override suspend fun delete(reference: StorageReference): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val rows = context.contentResolver.delete(reference.id.toUri(), null, null)
            if (rows <= 0) {
                throw SecurityException("Android requires user confirmation or storage access to delete this media item.")
            }
        }
    }

    override suspend fun openInputStream(reference: StorageReference): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.openInputStream(reference.id.toUri())
                    ?: throw IOException("Cannot open media stream for ${reference.id}")
            }
        }

    override suspend fun openOutputStream(
        reference: StorageReference,
        append: Boolean,
    ): Result<OutputStream> =
        Result.failure(UnsupportedOperationException("MediaStore category views are read-only destinations."))

    override suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities =
        if (MediaCategoryRoot.entries.any { it.id == reference.id }) FileCapabilities.READ_ONLY else MEDIA_CAPABILITIES

    override suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment> {
        val root = MediaCategoryRoot.entries.firstOrNull { it.id == reference.id }
        val label = root?.label ?: reference.displayPath
        return listOf(BreadcrumbSegment(label = label, reference = reference))
    }

    /** The item's file path, for readers that open files directly; null for category roots. */
    @Suppress("DEPRECATION") // DATA is the only column holding the path, and it is still filled in.
    fun filePath(reference: StorageReference): String? = runCatching {
        context.contentResolver.query(reference.id.toUri(), arrayOf(MediaStore.MediaColumns.DATA), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    fun rootReference(root: MediaCategoryRoot): StorageReference = StorageReference(
        providerId = providerId,
        id = root.id,
        displayPath = root.label,
    )

    private fun queryCategory(
        root: MediaCategoryRoot,
        limit: Int,
        showHidden: Boolean,
    ): List<FileEntry> {
        val parentRef = rootReference(root)
        return when (root) {
            MediaCategoryRoot.IMAGES -> queryCollection(
                collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                selection = null,
                selectionArgs = null,
                parentRef = parentRef,
                limit = limit,
                showHidden = showHidden,
            )
            MediaCategoryRoot.VIDEOS -> queryCollection(
                collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                selection = null,
                selectionArgs = null,
                parentRef = parentRef,
                limit = limit,
                showHidden = showHidden,
            )
            MediaCategoryRoot.AUDIO -> queryCollection(
                collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                selection = null,
                selectionArgs = null,
                parentRef = parentRef,
                limit = limit,
                showHidden = showHidden,
            )
            MediaCategoryRoot.DOWNLOADS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                queryCollection(
                    collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    selection = null,
                    selectionArgs = null,
                    parentRef = parentRef,
                    limit = limit,
                    showHidden = showHidden,
                )
            } else {
                @Suppress("DEPRECATION")
                queryCollection(
                    collection = MediaStore.Files.getContentUri("external"),
                    selection = "${MediaStore.MediaColumns.DATA} LIKE ?",
                    selectionArgs = arrayOf("%/Download/%"),
                    parentRef = parentRef,
                    limit = limit,
                    showHidden = showHidden,
                )
            }
            MediaCategoryRoot.DOCUMENTS -> {
                val mimeCol = MediaStore.Files.FileColumns.MIME_TYPE
                val exactMimes = arrayOf(
                    "application/pdf",
                    "application/msword",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.ms-excel",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    "application/vnd.ms-powerpoint",
                    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                    "application/vnd.oasis.opendocument.text",
                    "application/vnd.oasis.opendocument.spreadsheet",
                    "application/vnd.oasis.opendocument.presentation",
                    "application/rtf",
                    "application/json",
                    "application/xml",
                    "application/epub+zip",
                )
                val placeholders = exactMimes.joinToString(",") { "?" }
                queryCollection(
                    collection = MediaStore.Files.getContentUri("external"),
                    selection = "$mimeCol LIKE ? OR $mimeCol IN ($placeholders)",
                    selectionArgs = arrayOf("text/%", *exactMimes),
                    parentRef = parentRef,
                    limit = limit,
                    showHidden = showHidden,
                )
            }
        }
    }

    private fun queryCollection(
        collection: Uri,
        selection: String?,
        selectionArgs: Array<String>?,
        parentRef: StorageReference?,
        limit: Int,
        showHidden: Boolean,
    ): List<FileEntry> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
        )
        val clauses = mutableListOf<String>()
        selection?.let { clauses += "($it)" }
        // Exclude directory rows in MediaStore.Files (MIME_TYPE IS NULL or empty directory entries)
        if (collection == MediaStore.Files.getContentUri("external")) {
            clauses += "${MediaStore.Files.FileColumns.MIME_TYPE} IS NOT NULL"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            clauses += "${MediaStore.MediaColumns.IS_PENDING} = 0"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            clauses += "${MediaStore.MediaColumns.IS_TRASHED} = 0"
        }
        // Recycle Bin contents stay out of the media library views even with hidden files shown.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            clauses += "(${MediaStore.MediaColumns.RELATIVE_PATH} IS NULL OR ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '$RECYCLE_BIN_FOLDER_NAME/%')"
        } else {
            @Suppress("DEPRECATION")
            clauses += "(${MediaStore.MediaColumns.DATA} IS NULL OR ${MediaStore.MediaColumns.DATA} NOT LIKE '%/$RECYCLE_BIN_FOLDER_NAME/%')"
        }
        if (!showHidden) {
            clauses += "${MediaStore.MediaColumns.DISPLAY_NAME} NOT LIKE '.%'"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                clauses += "(${MediaStore.MediaColumns.RELATIVE_PATH} IS NULL OR (${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '.%' AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE '%/.%'))"
            } else {
                @Suppress("DEPRECATION")
                clauses += "(${MediaStore.MediaColumns.DATA} IS NULL OR ${MediaStore.MediaColumns.DATA} NOT LIKE '%/.%')"
            }
        }
        val visibleSelection = clauses.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        val entries = mutableListOf<FileEntry>()
        queryNewest(collection, projection, visibleSelection, selectionArgs, limit)?.use { cursor ->
            val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
            val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
            val modIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
            val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)

            while (cursor.moveToNext() && entries.size < limit) {
                val id = cursor.getLong(idIdx)
                val name = cursor.getString(nameIdx) ?: continue
                if (!showHidden && name.startsWith('.')) continue
                val size = cursor.getLong(sizeIdx).coerceAtLeast(0L)
                val modifiedMs = cursor.getLong(modIdx) * 1000L
                val mime = cursor.getString(mimeIdx)
                val itemUri = ContentUris.withAppendedId(collection, id)
                val ext = FileFormatters.extractExtension(name, false)
                entries += FileEntry(
                    reference = StorageReference(
                        providerId = providerId,
                        id = itemUri.toString(),
                        displayPath = "${parentRef?.displayPath ?: "Media"}/$name",
                    ),
                    name = name,
                    parentReference = parentRef,
                    isDirectory = false,
                    sizeBytes = size,
                    lastModifiedEpochMs = modifiedMs,
                    mimeType = mime,
                    extension = ext,
                    category = FileFormatters.classifyCategory(false, ext, mime),
                    isHidden = name.startsWith('.'),
                    capabilities = MEDIA_CAPABILITIES,
                )
            }
        }
        return entries
    }

    /** Newest first, capped inside MediaStore so only [limit] rows are read and sent across. */
    private fun queryNewest(
        collection: Uri,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        limit: Int,
    ): Cursor? {
        val sortOrder = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val args = Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, selectionArgs)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, sortOrder)
                putInt(ContentResolver.QUERY_ARG_LIMIT, limit)
            }
            context.contentResolver.query(collection, projection, args, null)
        } else {
            // Before Android 11 MediaStore ignores QUERY_ARG_LIMIT but accepts LIMIT in the sort order.
            context.contentResolver.query(collection, projection, selection, selectionArgs, "$sortOrder LIMIT $limit")
        }
    }

    companion object {
        const val PROVIDER_ID = "mediastore"
        const val CATEGORY_LIST_CAP = 10_000
        private val MEDIA_CAPABILITIES = FileCapabilities(
            canRead = true,
            canWrite = false,
            canCreateChild = false,
            canDelete = true,
            canRename = false,
            supportsShare = true,
        )
    }
}
