package app.aetherfiles.share

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.feature.viewer.ViewerKind
import app.aetherfiles.feature.viewer.ViewerRouter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import javax.inject.Inject

/** One thing another app handed to us: a file ([uri]) or a piece of shared text. */
data class SharedItem(
    val uri: Uri?,
    val text: String?,
    val name: String,
    val mimeType: String?,
    val sizeBytes: Long?,
)

data class IncomingShareUiState(
    val items: List<SharedItem> = emptyList(),
    val busy: Boolean = false,
    /** Why the file is offered for saving instead of being opened. */
    val note: String? = null,
) {
    val canOpen: Boolean
        get() = items.size == 1 && ViewerRouter.classify(previewEntry(items.first())) != ViewerKind.EXTERNAL
}

sealed interface IncomingShareEvent {
    /** [closeAppOnExit]: the viewer was opened for another app, so leaving it returns there. */
    data class OpenViewer(val entry: FileEntry, val closeAppOnExit: Boolean) : IncomingShareEvent
    data class Message(val text: String) : IncomingShareEvent
    data class ShowFolder(val reference: StorageReference) : IncomingShareEvent
}

/**
 * Handles files other apps send us: "Open with" shows them in the built-in viewers, and the share
 * sheet offers to save them into Downloads.
 */
@HiltViewModel
class IncomingShareViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val storageRegistry: StorageRegistry,
    private val fileChangeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _state = MutableStateFlow(IncomingShareUiState())
    val state: StateFlow<IncomingShareUiState> = _state.asStateFlow()

    private val _events = Channel<IncomingShareEvent>(Channel.BUFFERED)
    val events: Flow<IncomingShareEvent> = _events.receiveAsFlow()

    fun handle(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_VIEW -> {
                val uri = intent.data ?: return
                viewModelScope.launch { openForViewing(uri, intent.type) }
            }
            Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE -> {
                val uris = streamsOf(intent)
                val text = if (uris.isEmpty()) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else null
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                viewModelScope.launch { promptToSave(uris, text, subject, intent.type) }
            }
        }
    }

    fun dismiss() {
        if (_state.value.busy) return
        _state.value = IncomingShareUiState()
    }

    fun saveToDownloads() {
        val items = _state.value.items
        if (items.isEmpty() || _state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            var saved = 0
            var lastError: String? = null
            var folder: StorageReference? = null
            withContext(Dispatchers.IO) {
                for (item in items) {
                    runCatching { saveOne(item) }
                        .onSuccess { savedIn -> saved++; if (savedIn != null) folder = savedIn }
                        .onFailure { lastError = it.message }
                }
            }
            fileChangeNotifier.notifyChanged(listOf(folder))
            _state.value = IncomingShareUiState()
            val failed = items.size - saved
            val message = when {
                failed == 0 && saved == 1 -> "Saved \"${items.first().name}\" to Download."
                failed == 0 -> "Saved $saved files to Download."
                saved == 0 -> "Couldn't save: ${lastError ?: "unknown error"}"
                else -> "Saved $saved of ${items.size} files to Download. $failed failed."
            }
            _events.send(IncomingShareEvent.Message(message))
            folder?.let { _events.send(IncomingShareEvent.ShowFolder(it)) }
        }
    }

    fun openShared() {
        val item = _state.value.items.singleOrNull() ?: return
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val entry = runSuspendCatching { viewable(item) }.getOrNull()
            _state.value = IncomingShareUiState()
            if (entry == null) {
                _events.send(IncomingShareEvent.Message("Couldn't open \"${item.name}\"."))
            } else {
                _events.send(IncomingShareEvent.OpenViewer(entry, closeAppOnExit = false))
            }
        }
    }

    private suspend fun openForViewing(uri: Uri, intentType: String?) {
        if (!isAcceptable(uri)) {
            _events.send(IncomingShareEvent.Message("This file can't be opened here."))
            return
        }
        val item = withContext(Dispatchers.IO) { recognised(describe(uri, intentType)) }
        if (ViewerRouter.classify(previewEntry(item)) == ViewerKind.EXTERNAL) {
            // Generic types like application/octet-stream reach us too; such a file can still be kept.
            _state.value = IncomingShareUiState(items = listOf(item), note = "Aether Files can't show this kind of file, but it can save it.")
            return
        }
        val entry = runSuspendCatching { viewable(item) }.getOrNull()
        if (entry == null) {
            _events.send(IncomingShareEvent.Message("Couldn't open \"${item.name}\"."))
        } else {
            _events.send(IncomingShareEvent.OpenViewer(entry, closeAppOnExit = true))
        }
    }

    private suspend fun promptToSave(uris: List<Uri>, text: String?, subject: String?, intentType: String?) {
        val items = withContext(Dispatchers.IO) {
            if (uris.isNotEmpty()) {
                uris.filter(::isAcceptable).map { describe(it, intentType) }
            } else if (!text.isNullOrEmpty()) {
                val base = subject?.takeIf { it.isNotBlank() }?.let(::sanitize) ?: "Shared text"
                listOf(SharedItem(null, text, "$base.txt", "text/plain", text.toByteArray().size.toLong()))
            } else {
                emptyList()
            }
        }
        if (items.isEmpty()) {
            _events.send(IncomingShareEvent.Message("Nothing to save was shared."))
            return
        }
        _state.value = IncomingShareUiState(items = items)
    }

    private fun streamsOf(intent: Intent): List<Uri> {
        val uris = LinkedHashSet<Uri>()
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(uris::addAll)
        } else {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(uris::add)
        }
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(uris::add)
        }
        return uris.toList()
    }

    /**
     * Only other apps' content. A file:// path or one of our own providers would let a caller get
     * Aether Files to copy out data the caller itself can't read.
     */
    private fun isAcceptable(uri: Uri): Boolean =
        uri.scheme == "content" && uri.authority?.startsWith(context.packageName) == false

    private fun describe(uri: Uri, intentType: String?): SharedItem {
        var name: String? = null
        var size: Long? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val s = c.getColumnIndex(OpenableColumns.SIZE)
                        if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                        if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
                    }
                }
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            ?: intentType?.takeUnless { it.contains('*') }
        var fileName = sanitize(name ?: uri.lastPathSegment ?: "Shared file")
        if (!fileName.contains('.') && mime != null) {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { fileName = "$fileName.$it" }
        }
        return SharedItem(uri, null, fileName, mime, size)
    }

    /** Adds the real extension when the name and type don't say what a file is but its first bytes do. */
    private fun recognised(item: SharedItem): SharedItem {
        if (item.uri == null || ViewerRouter.classify(previewEntry(item)) != ViewerKind.EXTERNAL) return item
        val header = runCatching {
            context.contentResolver.openInputStream(item.uri)?.use { input ->
                val buffer = ByteArray(FileSignatures.HEADER_BYTES)
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
        }.getOrNull() ?: return item
        val ext = FileSignatures.extensionOf(header) ?: return item
        return item.copy(name = sanitize("${item.name}.$ext"))
    }

    private fun openInput(item: SharedItem): InputStream = when {
        item.uri != null -> context.contentResolver.openInputStream(item.uri)
            ?: throw IOException("The sending app didn't provide the file.")
        else -> item.text.orEmpty().byteInputStream()
    }

    /** Video and audio play straight from the sending app; other files are copied so viewers can seek and reopen them. */
    private suspend fun viewable(item: SharedItem): FileEntry {
        val uri = item.uri
        if (uri != null && ViewerRouter.classify(previewEntry(item)) == ViewerKind.MEDIA) {
            return previewEntry(item).copy(reference = StorageReference(ViewerRouter.STREAM_PROVIDER_ID, uri.toString(), item.name))
        }
        return copyToCache(item)
    }

    private suspend fun copyToCache(item: SharedItem): FileEntry = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, INCOMING_DIR)
        dir.deleteRecursively()
        if (!dir.mkdirs() && !dir.isDirectory) throw IOException("Couldn't prepare a temporary folder.")
        val size = item.sizeBytes
        if (size != null && size > dir.usableSpace) {
            throw IOException("There isn't enough free space on this phone to open '${item.name}'. Free up some space and try again.")
        }
        val target = File(dir, item.name)
        try {
            openInput(item).use { input -> target.outputStream().use { input.copyTo(it) } }
        } catch (t: Throwable) {
            // A half-copied file must not stay behind and fill the phone.
            target.delete()
            throw t
        }
        val reference = StorageReference(LocalStorageProvider.PROVIDER_ID, target.absolutePath, item.name)
        storageRegistry.providerFor(reference).stat(reference).getOrThrow().entry
    }

    /** Returns the folder the file landed in when it can be browsed, or null for a MediaStore save. */
    private fun saveOne(item: SharedItem): StorageReference? {
        @Suppress("DEPRECATION")
        val downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (downloads.isDirectory && downloads.canWrite()) {
            val target = reserveName(downloads, item.name)
            try {
                openInput(item).use { input -> target.outputStream().use { input.copyTo(it) } }
            } catch (t: Throwable) {
                target.delete()
                throw t
            }
            return StorageReference(LocalStorageProvider.PROVIDER_ID, downloads.absolutePath, downloads.absolutePath)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw IOException("Allow storage access in Tools & Settings to save files.")
        }
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, item.name)
            put(MediaStore.Downloads.MIME_TYPE, item.mimeType ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Couldn't create \"${item.name}\" in Download.")
        try {
            openInput(item).use { input ->
                (resolver.openOutputStream(uri) ?: throw IOException("Couldn't write \"${item.name}\".")).use { input.copyTo(it) }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
        return null
    }

    /** Claims a free name with an atomic create, so a save never replaces an existing file. */
    private fun reserveName(dir: File, name: String): File {
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var candidate = File(dir, name)
        var counter = 0
        while (!candidate.createNewFile()) {
            counter++
            if (counter > MAX_NAME_ATTEMPTS) throw IOException("Couldn't find a free name for \"$name\".")
            candidate = File(dir, "$stem ($counter)$ext")
        }
        return candidate
    }

    private companion object {
        const val INCOMING_DIR = "incoming"
        const val MAX_NAME_ATTEMPTS = 999
    }
}

private const val MAX_EXTENSION_BYTES = 16

/** Room for a " (999)" suffix and an extension, kept or added from the MIME type, within the 255-byte name limit. */
private val NAME_RESERVE = " (999)" + "e".repeat(MAX_EXTENSION_BYTES)

private fun sanitize(raw: String): String {
    val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().trimStart('.')
    val dot = cleaned.lastIndexOf('.')
    val ext = cleaned.substring(dot.coerceAtLeast(0))
        .takeIf { dot > 0 && it.toByteArray(Charsets.UTF_8).size <= MAX_EXTENSION_BYTES }
        .orEmpty()
    val stem = cleaned.dropLast(ext.length)
    return (FileFormatters.fitName(stem, NAME_RESERVE).removeSuffix(NAME_RESERVE) + ext).ifBlank { "Shared file" }
}

/** An entry good enough for [ViewerRouter] to decide whether a built-in viewer can show [item]. */
private fun previewEntry(item: SharedItem): FileEntry {
    val ext = item.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    val reference = StorageReference(LocalStorageProvider.PROVIDER_ID, item.name, item.name)
    return FileEntry(
        reference = reference,
        name = item.name,
        parentReference = null,
        isDirectory = false,
        sizeBytes = item.sizeBytes ?: 0L,
        lastModifiedEpochMs = 0L,
        mimeType = item.mimeType,
        extension = ext,
        category = FileCategory.OTHER,
        isHidden = false,
    )
}
