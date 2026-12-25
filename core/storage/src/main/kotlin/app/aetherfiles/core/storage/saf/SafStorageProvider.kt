package app.aetherfiles.core.storage.saf

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import app.aetherfiles.core.database.dao.SafGrantDao
import app.aetherfiles.core.database.entity.SafGrantEntity
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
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
        runCatching {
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
        val persistedSet = context.contentResolver.persistedUriPermissions
            .map { it.uri.toString() }
            .toSet()

        val saved = safGrantDao.getAll()
        val locations = mutableListOf<StorageLocation>()

        for (grant in saved) {
            if (grant.treeUri !in persistedSet) {
                safGrantDao.deleteByUri(grant.treeUri)
                continue
            }
            val uri = grant.treeUri.toUri()
            val rootDoc = DocumentFile.fromTreeUri(context, uri)
            if (rootDoc == null || !rootDoc.exists() || !rootDoc.canRead()) {
                safGrantDao.deleteByUri(grant.treeUri)
                continue
            }
            locations += toStorageLocation(uri, rootDoc, grant.label)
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
                if (!showHidden && name.startsWith('.')) continue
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
            val parentDoc = resolveDocument(parent) ?: return@withContext null
            val child = parentDoc.findFile(name) ?: return@withContext null
            val treePrefix = extractTreeUri(parent.id)
            encodeReference(treePrefix, child.uri, "${parent.displayPath}/$name")
        }

    override suspend fun createDirectory(parent: StorageReference, name: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.validateFileName(name).getOrThrow()
                val parentDoc = resolveDocument(parent)
                    ?: throw SecurityException("Parent SAF folder is no longer accessible.")
                if (parentDoc.findFile(validated) != null) {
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
            val validated = FileFormatters.validateFileName(name).getOrThrow()
            val parentDoc = resolveDocument(parent)
                ?: throw SecurityException("Parent SAF folder is no longer accessible.")
            val created = parentDoc.createFile(mimeType, validated)
                ?: throw IOException("Storage provider failed to create file '$validated'.")
            toFileEntry(created, extractTreeUri(parent.id), parent)
        }
    }

    override suspend fun rename(reference: StorageReference, newName: String): Result<FileEntry> =
        withContext(Dispatchers.IO) {
            runCatching {
                val validated = FileFormatters.validateFileName(newName).getOrThrow()
                val doc = resolveDocument(reference)
                    ?: throw SecurityException("Document is no longer accessible.")
                if (!doc.renameTo(validated)) {
                    throw IOException("Storage provider declined rename to '$validated'.")
                }
                toFileEntry(doc, extractTreeUri(reference.id), parent = null)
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
            context.contentResolver.openOutputStream(uri, mode)
                ?: context.contentResolver.openOutputStream(uri, "w")
                ?: throw IOException("Cannot open output stream for $uri")
        }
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
        return DocumentFile.fromTreeUri(context, docUri)
            ?: DocumentFile.fromSingleUri(context, docUri)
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
    }
}
