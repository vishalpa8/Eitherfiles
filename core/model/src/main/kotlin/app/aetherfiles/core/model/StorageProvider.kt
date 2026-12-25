package app.aetherfiles.core.model

import java.io.InputStream
import java.io.OutputStream

/**
 * Capability-driven storage abstraction implemented by Local, SAF, MediaStore, and future
 * network/vault/cloud backends.
 */
interface StorageProvider {
    val providerId: String
    val providerType: StorageProviderType

    suspend fun listLocations(): List<StorageLocation>

    suspend fun listChildren(
        directory: StorageReference,
        showHidden: Boolean = false,
    ): Result<List<FileEntry>>

    suspend fun stat(reference: StorageReference): Result<FileMetadata>

    suspend fun exists(reference: StorageReference): Boolean

    suspend fun resolveChild(parent: StorageReference, name: String): StorageReference?

    suspend fun createDirectory(parent: StorageReference, name: String): Result<FileEntry>

    suspend fun createFile(
        parent: StorageReference,
        name: String,
        mimeType: String = "application/octet-stream",
    ): Result<FileEntry>

    suspend fun rename(reference: StorageReference, newName: String): Result<FileEntry>

    suspend fun delete(reference: StorageReference): Result<Unit>

    suspend fun openInputStream(reference: StorageReference): Result<InputStream>

    suspend fun openOutputStream(
        reference: StorageReference,
        append: Boolean = false,
    ): Result<OutputStream>

    /**
     * Attempts a provider-native move (e.g., atomic same-volume rename).
     * Returns null when native move is unsupported and the engine should use verified streaming move.
     */
    suspend fun moveNative(
        source: StorageReference,
        targetParent: StorageReference,
        targetName: String,
        replace: Boolean = false,
    ): Result<FileEntry>? = null

    suspend fun capabilitiesOf(reference: StorageReference): FileCapabilities

    suspend fun getBreadcrumbs(reference: StorageReference): List<BreadcrumbSegment>
}
