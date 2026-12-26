package app.aetherfiles.core.indexing

import android.webkit.MimeTypeMap
import app.aetherfiles.core.database.entity.FileIndexEntity
import app.aetherfiles.core.model.FileCapabilities
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider

internal fun localReference(path: String): StorageReference = StorageReference(
    providerId = LocalStorageProvider.PROVIDER_ID,
    id = path,
    displayPath = path,
)

internal fun FileIndexEntity.toFileEntry(): FileEntry {
    val mime = if (isDirectory || extension.isEmpty()) {
        null
    } else {
        runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(extension) }.getOrNull()
    }
    return FileEntry(
        reference = localReference(path),
        name = name,
        parentReference = parentPath.takeIf { it.isNotEmpty() }?.let(::localReference),
        isDirectory = isDirectory,
        sizeBytes = if (isDirectory) 0L else sizeBytes,
        lastModifiedEpochMs = modifiedEpochMs,
        mimeType = mime,
        extension = extension,
        category = runCatching { FileCategory.valueOf(category) }.getOrDefault(FileCategory.OTHER),
        isHidden = isHidden,
        capabilities = FileCapabilities(
            canRead = true,
            canWrite = true,
            canCreateChild = isDirectory,
            canDelete = parentPath.isNotEmpty(),
            canRename = parentPath.isNotEmpty(),
            canCopyNative = false,
            canMoveNative = parentPath.isNotEmpty(),
            supportsAtomicMove = parentPath.isNotEmpty(),
            supportsByteResume = !isDirectory,
            supportsTrash = false,
            supportsShare = !isDirectory,
        ),
    )
}

internal fun escapeLike(query: String): String = buildString {
    query.forEach { ch ->
        if (ch == '%' || ch == '_' || ch == '\\') append('\\')
        append(ch)
    }
}
