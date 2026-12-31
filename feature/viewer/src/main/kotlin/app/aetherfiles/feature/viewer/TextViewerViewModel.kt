package app.aetherfiles.feature.viewer

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.model.AtomicFileWriter
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.operations.ToolJobRunner
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject

data class TextViewerUiState(
    val fileName: String = "",
    val extension: String = "",
    val content: String = "",
    val prettyJson: String? = null,
    val usePrettyJson: Boolean = false,
    val isTruncated: Boolean = false,
    val isLoading: Boolean = true,
    val isEditing: Boolean = false,
    val isSaving: Boolean = false,
    val isDirty: Boolean = false,
    val sizeBytes: Long? = null,
    val error: String? = null,
    val message: String? = null,
) {
    val isCodeOrStructured: Boolean
        get() = extension in CODE_EXTENSIONS

    val isJson: Boolean get() = extension == "json"
    val isMarkdown: Boolean get() = extension == "md" || extension == "markdown"

    val displayedText: String
        get() = if (usePrettyJson && prettyJson != null && !isEditing) prettyJson else content

    companion object {
        private val CODE_EXTENSIONS = setOf(
            "json", "xml", "yaml", "yml", "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx",
            "html", "htm", "css", "scss", "c", "h", "cpp", "hpp", "rs", "go", "swift", "rb",
            "php", "sh", "bash", "ps1", "bat", "sql", "toml", "ini", "cfg", "conf", "properties",
            "gradle", "log", "csv", "tsv",
        )
    }
}

@HiltViewModel
class TextViewerViewModel @Inject constructor(
    @ApplicationContext context: Context,
    private val toolJobs: ToolJobRunner,
    private val fileIndexer: FileIndexer,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    /** Unsaved edits, kept on disk so they outlive Android ending the app in the background. */
    private val draftDir = File(context.noBackupFilesDir, "text_drafts")
    private var draftJob: Job? = null

    private val _uiState = MutableStateFlow(TextViewerUiState())
    val uiState: StateFlow<TextViewerUiState> = _uiState.asStateFlow()

    private var currentFile: File? = null
    private var charset: Charset = Charsets.UTF_8
    private var bom: ByteArray = ByteArray(0)
    private var isExact: Boolean = false
    private var isWritable: Boolean = true
    private var originalCrlf: Boolean = false
    private var loadJob: Job? = null

    /** Size and time of the file as loaded or last saved, to notice another app changing it meanwhile. */
    private var loadedStamp: Pair<Long, Long>? = null

    fun load(file: File) {
        val currentStamp = stampOf(file)
        if (currentFile?.absolutePath == file.absolutePath && !_uiState.value.isLoading && loadedStamp == currentStamp) return
        // Unsaved edits are never replaced by a reload, even when another app changed the file meanwhile.
        if (currentFile?.absolutePath == file.absolutePath && _uiState.value.isDirty) return
        currentFile = file
        isExact = false
        loadedStamp = null
        loadJob?.cancel()
        draftJob?.cancel()
        val ext = file.extension.lowercase(Locale.ROOT)
        _uiState.value = TextViewerUiState(fileName = file.name, extension = ext, isLoading = true)
        loadJob = viewModelScope.launch {
            runCatching {
                val (read, stamp, writable) = withContext(Dispatchers.IO) {
                    val s = stampOf(file)
                    val w = file.canWrite() && (file.parentFile?.canWrite() != false)
                    Triple(readBounded(file), s, w)
                }
                Triple(read, stamp, writable)
            }.onSuccess { (read, stamp, writable) ->
                val draft = withContext(Dispatchers.IO) { takeDraft(file, stamp) }
                val (decoded, truncated) = read
                val text = decoded.text
                charset = decoded.charset
                bom = decoded.bom
                isExact = decoded.isExact
                isWritable = writable
                originalCrlf = "\r\n" in text
                loadedStamp = stamp
                val formattedJson = if (ext == "json" && !truncated) {
                    withContext(Dispatchers.Default) { formatJsonOrNull(text) }
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        content = text,
                        prettyJson = formattedJson,
                        usePrettyJson = formattedJson != null,
                        isTruncated = truncated,
                        sizeBytes = stamp.first,
                        isLoading = false,
                        error = null,
                    )
                }
                if (draft != null && draft != text && readOnlyReason() == null) {
                    _uiState.update {
                        it.copy(content = draft, isDirty = true, isEditing = true, message = "Restored your unsaved changes.")
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isLoading = false, error = err.message ?: "Unable to read file.")
                }
            }
        }
    }

    fun togglePrettyJson() {
        _uiState.update { it.copy(usePrettyJson = !it.usePrettyJson) }
    }

    fun setEditing(editing: Boolean) {
        if (editing) {
            readOnlyReason()?.let { reason ->
                _uiState.update { it.copy(message = reason) }
                return
            }
        }
        _uiState.update { it.copy(isEditing = editing) }
    }

    private fun readOnlyReason(): String? = when {
        _uiState.value.isLoading -> "Wait until the file finishes loading."
        _uiState.value.isTruncated -> "Large truncated files are read-only."
        !isWritable -> "This file is read-only and can't be modified."
        !_uiState.value.isEditing && !_uiState.value.isDirty && _uiState.value.content.length > MAX_EDIT_CHARS ->
            "Files this large open read-only so the editor stays responsive."
        !isExact -> "This file has characters that can't be saved back exactly, so it's read-only."
        else -> null
    }

    fun updateContent(newContent: String) {
        _uiState.update { it.copy(content = newContent, isDirty = true) }
        val file = currentFile ?: return
        val base = loadedStamp ?: return
        draftJob?.cancel()
        draftJob = viewModelScope.launch(Dispatchers.IO) {
            delay(DRAFT_DELAY_MS)
            runCatching { writeDraft(file, base, newContent) }
        }
    }

    /** The user chose to throw the edits away, so they don't come back next time. */
    fun discardChanges() {
        draftJob?.cancel()
        val file = currentFile ?: return
        // Not in the scope: leaving the screen right after cancels it.
        runCatching { draftFileFor(file).delete() }
        _uiState.update { it.copy(isDirty = false) }
    }

    private fun draftFileFor(file: File): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(file.absolutePath.toByteArray(Charsets.UTF_8))
        return File(draftDir, digest.take(16).joinToString("") { "%02x".format(it) } + ".json")
    }

    private fun writeDraft(file: File, base: Pair<Long, Long>, text: String) {
        draftDir.mkdirs()
        val json = JSONObject()
            .put("path", file.absolutePath)
            .put("length", base.first)
            .put("modified", base.second)
            .put("text", text)
        AtomicFileWriter.write(draftFileFor(file)) { part -> part.writeText(json.toString()) }
    }

    /**
     * The unsaved edits for [file], if they were made to the version on disk now. Edits to a version
     * another app has since replaced can't be saved without losing that app's changes, so they're dropped.
     */
    private fun takeDraft(file: File, stamp: Pair<Long, Long>): String? {
        val now = System.currentTimeMillis()
        draftDir.listFiles()?.forEach { if (now - it.lastModified() > DRAFT_MAX_AGE_MS) it.delete() }
        val draftFile = draftFileFor(file)
        if (!draftFile.isFile) return null
        val json = runCatching { JSONObject(draftFile.readText()) }.getOrNull()
        val matches = json != null &&
            json.optString("path") == file.absolutePath &&
            json.optLong("length", -1) == stamp.first &&
            json.optLong("modified", -1) == stamp.second
        if (!matches) {
            draftFile.delete()
            return null
        }
        return json.optString("text")
    }

    fun save() {
        val file = currentFile ?: return
        readOnlyReason()?.let { reason ->
            _uiState.update { it.copy(message = reason) }
            return
        }
        if (_uiState.value.isSaving) return
        _uiState.update { it.copy(isSaving = true) }
        val text = _uiState.value.content
        val outputText = if (originalCrlf && "\r\n" !in text && '\n' in text) {
            text.replace("\n", "\r\n")
        } else {
            text
        }
        val saveCharset = charset
        val saveBom = bom
        val expectedStamp = loadedStamp
        viewModelScope.launch {
            runCatching {
                toolJobs.run("Save ${file.name}", lockKey = file.absolutePath) {
                    withContext(Dispatchers.IO) {
                        if (expectedStamp != null && stampOf(file) != expectedStamp) {
                            throw IOException("${file.name} was changed by another app after you opened it. Reopen it to edit the new version.")
                        }
                        AtomicFileWriter.write(file) { part ->
                            part.outputStream().use { out ->
                                out.write(saveBom)
                                out.write(outputText.toByteArray(saveCharset))
                            }
                        }
                        val newStamp = stampOf(file)
                        file.parentFile?.absolutePath?.let { parentPath ->
                            fileIndexer.refreshDirectory(parentPath)
                            changeNotifier.notifyChanged(
                                listOf(StorageReference(LocalStorageProvider.PROVIDER_ID, parentPath, parentPath)),
                            )
                        }
                        newStamp
                    }
                }
            }.onSuccess { newStamp ->
                loadedStamp = newStamp
                val stillDirty = _uiState.value.content != text
                draftJob?.cancel()
                val latest = _uiState.value.content
                draftJob = viewModelScope.launch(Dispatchers.IO) {
                    runCatching { if (stillDirty) writeDraft(file, newStamp, latest) else draftFileFor(file).delete() }
                }
                val formattedJson = if (_uiState.value.isJson && !stillDirty) {
                    withContext(Dispatchers.Default) { formatJsonOrNull(text) }
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        prettyJson = formattedJson ?: it.prettyJson,
                        isSaving = false,
                        sizeBytes = newStamp.first,
                        isDirty = stillDirty,
                        isEditing = if (stillDirty) it.isEditing else false,
                        message = "Saved ${file.name}.",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isSaving = false, message = err.message ?: "Couldn't save file.") }
            }
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private suspend fun readBounded(file: File): Pair<DecodedText, Boolean> = withContext(Dispatchers.IO) {
        val length = file.length()
        val truncated = length > MAX_READ_BYTES
        val target = minOf(length, MAX_READ_BYTES.toLong()).toInt().coerceAtLeast(0)
        val buf = ByteArray(target)
        var off = 0
        file.inputStream().use { input ->
            while (off < target) {
                val n = input.read(buf, off, target - off)
                if (n < 0) break
                off += n
            }
        }
        TextDecoding.decode(buf, off, truncated) to truncated
    }

    private fun stampOf(file: File): Pair<Long, Long> = file.length() to file.lastModified()

    private fun formatJsonOrNull(raw: String): String? = runCatching {
        val trimmed = raw.trim()
        when {
            trimmed.startsWith("{") -> JSONObject(trimmed).toString(2)
            trimmed.startsWith("[") -> JSONArray(trimmed).toString(2)
            else -> null
        }
    }.getOrNull()

    companion object {
        private const val MAX_READ_BYTES = 2 * 1024 * 1024
        private const val DRAFT_DELAY_MS = 500L
        private const val DRAFT_MAX_AGE_MS = 14L * 24 * 60 * 60 * 1000

        /** One text field lays out its whole text on every keystroke, so bigger files would stall typing. */
        private const val MAX_EDIT_CHARS = 256 * 1024
    }
}
