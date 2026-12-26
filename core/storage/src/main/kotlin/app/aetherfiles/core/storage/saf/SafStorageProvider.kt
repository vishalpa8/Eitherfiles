package app.aetherfiles.core.storage.saf

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import app.aetherfiles.core.database.dao.SafGrantDao
import app.aetherfiles.core.database.entity.SafGrantEntity
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.RECYCLE_BIN_FOLDER_NAME
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProvider
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Storage Access Framework (SAF) provider.
 * Uses provider-owned content URIs exclusively — never assumes POSIX paths or seekable streams.
 */
@Singleton
class SafStorageProvider @Inject constructor(
    @ApplicationContext private val context: Context,
    private val safGrantDao: SafGrantDao,
) : StorageProvider {

    override val providerId: String = PROVIDER_ID
    override val providerType: StorageProviderType = StorageProviderType.SAF

    suspend fun registerTreeGrant(treeUri: Uri): Result<StorageLocation> = withContext(Dispatchers.IO) {
        runSuspendCatching {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            runCatching {
                context.contentResolver.takePersistableUriPermission(treeUri, flags)
            }.onFailure {
                // Fall back to read-only persistable permission if provider declines write.
                context.contentResolver.takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: throw IOException("Unable to resolve selected folder.")
            val label = rootDoc.name?.takeIf { it.isNotBlank() } ?: "Connected Folder"
            safGrantDao.upsert(
                SafGrantEntity(
                    treeUri = treeUri.toString(),
                    label = label,
                    grantedAtEpochMs = System.currentTimeMillis(),
                ),
            )
            toStorageLocation(treeUri, rootDoc, label)
        }
    }

    suspend fun revokeTreeGrant(treeUriString: String) = withContext(Dispatchers.IO) {
        val uri = treeUriString.toUri()
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        safGrantDao.deleteByUri(treeUriString)
    }

    override suspend fun listLocations(): List<StorageLocation> = withContext(Dispatchers.IO) {
        val persistedSet = runCatching {
            context.contentResolver.persistedUriPermissions.map { it.uri.toString() }.toSet()
        }.getOrNull() ?: return@withContext emptyList()

        val saved = safGrantDao.getAll()
        val locations = mutableListOf<StorageLocation>()

        for (grant in saved) {
            if (grant.treeUri !in persistedSet) {
                safGrantDao.deleteByUri(grant.treeUri)
                continue
            }
            // Isolate per-grant resolution so one crashed/uninstalled document provider never hides all others.
            runCatching {
                val uri = grant.treeUri.toUri()
                val rootDoc = DocumentFile.fromTreeUri(context, uri)
                // An unmounted SD card or USB drive is unreadable for now only; the grant still holds,
                // so keep it and show the folder again once the volume is back.
                if (rootDoc != null && rootDoc.exists() && rootDoc.canRead()) {
                    locations += toStorageLocation(uri, rootDoc, grant.label)
                }
            }
        }
        locations
    }

    override suspend fun listChildren(
        directory: StorageReference,
        showHidden: Boolean,
    ): Result<List<FileEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val doc = resolveDocument(directory)
                ?: throw SecurityException("Folder access was revoked or unavailable.")
            if (!doc.canRead()) throw SecurityException("Permission denied for ${directory.displayPath}")
            queryChildren(doc.uri, extractTreeUri(directory.id), directory, showHidden)
        }
    }

    /**
     * Lists a folder with one provider query. DocumentFile would make several more per child (name,
     * type, size, date and write flags each cost a round trip to the provider).
     */
    private fun queryChildren(
        parentUri: Uri,
        treeUri: String,
        parent: StorageReference,
        showHidden: Boolean,
    ): List<FileEntry> {
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            parentUri,
            DocumentsContract.getDocumentId(parentUri),
        )
        val grantAllowsWrite = context.checkCallingOrSelfUriPermission(
            parentUri,
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        val projection = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
        val entries = mutableListOf<FileEntry>()
        context.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val documentId = cursor.getString(0) ?: continue
                val name = cursor.getString(1) ?: continue
                if (name == RECYCLE_BIN_FOLDER_NAME || (!showHidden && name.startsWith('.'))) continue
                val rawType = cursor.getString(2)
                val isDir = rawType == Document.MIME_TYPE_DIR
                val mime = if (isDir) null else rawType
                val writable = grantAllowsWrite && isWritable(rawType, cursor.getInt(5))
                val ext = FileFormatters.extractExtension(name, isDir)
                val displayPath = "${parent.displayPath}/$name"
                entries += FileEntry(
                    reference = encodeReference(
                        treeUri,
                        DocumentsContract.buildDocumentUriUsingTree(parentUri, documentId),
                        displayPath,
                    ),
                    name = name,
                    parentReference = parent,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else cursor.getLong(3).coerceAtLeast(0L),
                    lastModifiedEpochMs = cursor.getLong(4),
                    mimeType = mime,
                    extension = ext,
                    category = FileFormatters.classifyCategory(isDir, ext, mime),
                    isHidden = name.startsWith('.'),
                    capabilities = if (writable) FileCapabilities.SAF_TREE else FileCapabilities.READ_ONLY,
                )
            }
        } ?: throw IOException("Storage provider could not list ${parent.displayPath}.")
        return entries
    }

    /** DocumentFile.canWrite's rule for a document the tree grant lets us write to. */
    private fun isWritable(rawType: String?, flags: Int): Boolean {
        if (rawType.isNullOrEmpty()) return false
        return (flags and Document.FLAG_SUPPORTS_DELETE) != 0 ||
            (rawType == Document.MIME_TYPE_DIR && (flags and Document.FLAG_DIR_SUPPORTS_CREATE) != 0) ||
            (flags and Document.FLAG_SUPPORTS_WRITE) != 0
    }

    override suspend fun stat(reference: StorageReference): Result<FileMetadata> = withContext(Dispatchers.IO) {
        runCatching {
            val doc = resolveDocument(reference)
                ?: throw IOException("Document not found or permission revoked.")
            val treePrefix = extractTreeUri(reference.id)
            FileMetadata(
                entry = toFileEntry(doc, treePrefix, parent = null),
                isReadable = doc.canRead(),
                isWritable = doc.canWrite(),
                contentUriString = doc.uri.toString(),
            )
        }
    }

    override suspend fun exists(reference: StorageReference): Boolean = withContext(Dispatchers.IO) {
        resolveDocument(reference)?.exists() == true
    }

    override suspend fun resolveChild(parent: StorageReference, name: String): StorageReference? =
        withContext(Dispatchers.IO) {
            val validated = FileFormatters.checkFileName(name).getOrNull() ?: return@withContext null
            val parentDoc = resolveDocument(parent) ?: return@withContext null
            val childUri = runCatching { findChildUri(parentDoc.uri, validated) }.getOrNull() ?: return@withContext null
            encodeReference(extractTreeUri(parent.id), childUri, "${parent.displayPath}/$validated")
        }

    /**
     * Finds a child by exact name with one query. DocumentFile.findFile asks the provider for every
     * child's name separately, which is thousands of round trips in a large folder.
     */
    private fun findChildUri(parentUri: Uri, name: String): Uri? {
        externalStorageChild(parentUri, name)?.let { return it.getOrThrow() }
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            parentUri,
            DocumentsContract.getDocumentId(parentUri),
        )
        val projection = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME)
        val cursor = context.contentResolver.query(childrenUri, projection, null, null, null)
            ?: throw IOException("Storage provider could not list the folder.")
        cursor.use {
            while (it.moveToNext()) {
                if (it.getString(1) == name) {
                    val documentId = it.getString(0) ?: continue
                    return DocumentsContract.buildDocumentUriUsingTree(parentUri, documentId)
                }
            }
        }
        return null
    }

    /**
     * Android's own storage provider (SD cards, USB drives) names documents "root:relative/path", so a
     * child is one direct query instead of a listing of the whole folder; copying thousands of files
     * into one folder would otherwise read that folder once per file. Null for any other provider;
     * otherwise the child's URI, or a null value when nothing has that name.
     */
    private fun externalStorageChild(parentUri: Uri, name: String): Result<Uri?>? {
        if (parentUri.authority != EXTERNAL_STORAGE_AUTHORITY) return null
        val parentId = runCatching { DocumentsContract.getDocumentId(parentUri) }.getOrNull() ?: return null
        if (':' !in parentId) return null
        val childId = if (parentId.endsWith(':')) "$parentId$name" else "$parentId/$name"
        val childUri = DocumentsContract.buildDocumentUriUsingTree(parentUri, childId)
        return try {
            val resolved = context.contentResolver.query(childUri, arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val returnedId = cursor.getString(0)
                        if (!returnedId.isNullOrEmpty()) {
                            DocumentsContract.buildDocumentUriUsingTree(parentUri, returnedId)
                        } else {
                            childUri
                        }
                    } else {
                        null
                    }
                }
            Result.success(resolved)
        } catch (sec: SecurityException) {
            Result.failure(sec)
        } catch (_: Exception) {
            Result.success(null)
        }
    }

    override suspend fun createDirectory(parent: StorageReference, name: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.checkFileName(name).getOrThrow()
                val parentDoc = resolveDocument(parent)
                    ?: throw SecurityException("Parent SAF folder is no longer accessible.")
                if (findChildUri(parentDoc.uri, validated) != null) {
                    throw IOException("A folder named '$validated' already exists.")
                }
                val created = parentDoc.createDirectory(validated)
                    ?: throw IOException("Storage provider failed to create folder '$validated'.")
                toFileEntry(created, extractTreeUri(parent.id), parent)
            }
        }

    override suspend fun createFile(
        parent: StorageReference,
        name: String,
        mimeType: String,
    ): Result<FileEntry> = withContext(Dispatchers.IO) {
        runCatching {
            val validated = FileFormatters.checkFileName(name).getOrThrow()
            val parentDoc = resolveDocument(parent)
                ?: throw SecurityException("Parent SAF folder is no longer accessible.")
            if (findChildUri(parentDoc.uri, validated) != null) {
                throw IOException("A file named '$validated' already exists.")
            }
            val effectiveMime = inferMimeType(validated, mimeType)
            val created = parentDoc.createFile(effectiveMime, validated)
                ?: throw IOException("Storage provider failed to create file '$validated'.")
            // Providers may add an extension for the MIME type, but "name (1)" means the name was taken.
            val actual = created.name
            if (actual != null && actual != validated && !actual.startsWith("$validated.")) {
                created.delete()
                throw IOException("A file named '$validated' already exists.")
            }
            toFileEntry(created, extractTreeUri(parent.id), parent)
        }
    }

    private fun inferMimeType(name: String, requested: String): String {
        if (requested.isNotBlank() && requested != "application/octet-stream") return requested
        val ext = FileFormatters.extractExtension(name, isDirectory = false)
        if (ext.isNotEmpty()) {
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return requested.ifBlank { "application/octet-stream" }
    }

    override suspend fun rename(reference: StorageReference, newName: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.checkFileName(newName).getOrThrow()
                val doc = resolveDocument(reference)
                    ?: throw SecurityException("Document is no longer accessible.")
                val oldName = doc.name
                val parentPath = reference.displayPath.substringBeforeLast('/', missingDelimiterValue = "")
                if (oldName == validated) {
                    val entry = toFileEntry(doc, extractTreeUri(reference.id), parent = null)
                    val displayPath = if (parentPath.isEmpty()) entry.name else "$parentPath/${entry.name}"
                    return@runCatching entry.copy(reference = entry.reference.copy(displayPath = displayPath))
                }
                if (!doc.renameTo(validated)) {
                    throw IOException("Storage provider declined rename to '$validated'.")
                }
                // Android's own storage provider renames to "name (1)" instead of failing when the name is taken.
                val actual = doc.name
                if (actual != null && actual != validated && !actual.equals(validated, ignoreCase = true)) {
                    if (oldName != null) doc.renameTo(oldName)
                    throw IOException("An item named '$validated' already exists.")
                }
                val entry = toFileEntry(doc, extractTreeUri(reference.id), parent = null)
                val displayPath = if (parentPath.isEmpty()) entry.name else "$parentPath/${entry.name}"
                entry.copy(reference = entry.reference.copy(displayPath = displayPath))
            }
        }

    override suspend fun delete(reference: StorageReference): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val doc = resolveDocument(reference)
                ?: throw SecurityException("Document is no longer accessible.")
            if (!doc.delete()) {
                throw IOException("Storage provider failed to delete '${doc.name ?: reference.displayPath}'.")
            }
        }
    }

    override suspend fun openInputStream(reference: StorageReference): Result<InputStream> =
        withContext(Dispatchers.IO) {
            runCatching {
                val uri = extractDocumentUri(reference.id)
                context.contentResolver.openInputStream(uri)
                    ?: throw IOException("Cannot open input stream for $uri")
            }
        }

    override suspend fun openOutputStream(
        reference: StorageReference,
        append: Boolean,
    ): Result<OutputStream> = withContext(Dispatchers.IO) {
        runCatching {
            val uri = extractDocumentUri(reference.id)
            val mode = if (append) "wa" else "wt"
            val primary = try {
                context.contentResolver.openOutputStream(uri, mode)
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                // Some providers reject "wt". Plain "w" may not truncate, so only use it on an empty document.
                if (append || !isEmptyDocument(uri)) throw e
                null
            }
            val fallback = if (primary == null && !append && isEmptyDocument(uri)) {
                context.contentResolver.openOutputStream(uri, "w")
            } else {
                null
            }
            primary ?: fallback ?: throw IOException("Cannot open output stream for $uri")
        }
    }

    private fun isEmptyDocument(uri: Uri): Boolean {
        val fromQuery = runCatching {
            context.contentResolver.query(uri, arrayOf(Document.COLUMN_SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) == 0L else null
            }
        }.getOrNull()
        if (fromQuery != null) return fromQuery
        return runCatching {
            context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length == 0L }
        }.getOrNull() == true
    }

    override suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities =
        withContext(Dispatchers.IO) {
            val doc = resolveDocument(reference)
            if (doc == null) return@withContext FileCapabilities.READ_ONLY
            val writable = doc.canWrite()
            FileCapabilities(
                canRead = doc.canRead(),
                canWrite = writable,
                canCreateChild = doc.isDirectory && writable,
                canDelete = writable,
                canRename = writable,
                canCopyNative = false,
                canMoveNative = false,
                supportsAtomicMove = false,
                supportsByteResume = false,
                supportsTrash = false,
                supportsShare = true,
            )
        }

    override suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment> =
        withContext(Dispatchers.IO) {
            val treeUriStr = extractTreeUri(reference.id)
            val rootDoc = DocumentFile.fromTreeUri(context, treeUriStr.toUri())
            val rootLabel = rootDoc?.name?.takeIf { it.isNotBlank() } ?: "SAF Folder"
            val rootRef = encodeReference(treeUriStr, rootDoc?.uri ?: treeUriStr.toUri(), rootLabel)
            if (reference.id == rootRef.id) {
                listOf(BreadcrumbSegment(rootLabel, rootRef))
            } else {
                val leafLabel = reference.displayPath.substringAfterLast('/').ifBlank { "Folder" }
                listOf(
                    BreadcrumbSegment(rootLabel, rootRef),
                    BreadcrumbSegment(leafLabel, reference),
                )
            }
        }

    fun getDocumentContentUri(reference: StorageReference): Uri = extractDocumentUri(reference.id)

    private fun toStorageLocation(treeUri: Uri, rootDoc: DocumentFile, label: String): StorageLocation {
        val writable = rootDoc.canWrite()
        return StorageLocation(
            id = "saf_${treeUri.toString().hashCode()}",
            providerId = providerId,
            providerType = StorageProviderType.SAF,
            label = label,
            subtitle = "SAF connected folder",
            rootReference = encodeReference(treeUri.toString(), rootDoc.uri, label),
            totalBytes = null,
            availableBytes = null,
            isRemovable = false,
            isPrimary = false,
            capabilities = if (writable) FileCapabilities.SAF_TREE else FileCapabilities.READ_ONLY,
        )
    }

    private fun toFileEntry(
        doc: DocumentFile,
        treeUri: String,
        parent: StorageReference?,
    ): FileEntry {
        val name = doc.name ?: "Unnamed"
        val isDir = doc.isDirectory
        val ext = FileFormatters.extractExtension(name, isDir)
        val mime = doc.type
        val displayPath = if (parent != null) "${parent.displayPath}/$name" else name
        val writable = doc.canWrite()
        return FileEntry(
            reference = encodeReference(treeUri, doc.uri, displayPath),
            name = name,
            parentReference = parent,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else doc.length().coerceAtLeast(0L),
            lastModifiedEpochMs = doc.lastModified(),
            mimeType = mime,
            extension = ext,
            category = FileFormatters.classifyCategory(isDir, ext, mime),
            isHidden = name.startsWith('.'),
            capabilities = if (writable) FileCapabilities.SAF_TREE else FileCapabilities.READ_ONLY,
        )
    }

    private fun resolveDocument(reference: StorageReference): DocumentFile? {
        val docUri = extractDocumentUri(reference.id)
        return runCatching { DocumentFile.fromTreeUri(context, docUri) }.getOrNull()
            ?: runCatching { DocumentFile.fromSingleUri(context, docUri) }.getOrNull()
    }

    fun rootReferenceFor(treeUri: String, label: String): StorageReference {
        val docUri = runCatching { DocumentFile.fromTreeUri(context, treeUri.toUri())?.uri }.getOrNull()
            ?: treeUri.toUri()
        return encodeReference(treeUri, docUri, label)
    }

    private fun encodeReference(treeUri: String, docUri: Uri, displayPath: String): StorageReference =
        StorageReference(
            providerId = providerId,
            id = "$treeUri$SEP$docUri",
            displayPath = displayPath,
        )

    private fun extractTreeUri(encoded: String): String = encoded.substringBefore(SEP)

    private fun extractDocumentUri(encoded: String): Uri =
        encoded.substringAfter(SEP, missingDelimiterValue = encoded).toUri()

    companion object {
        const val PROVIDER_ID = "saf"
        private const val SEP = "||"
        private const val EXTERNAL_STORAGE_AUTHORITY = "com.android.externalstorage.documents"
    }
}
