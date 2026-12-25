package app.aetherfiles.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.model.AtomicFileWriter
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.charset.Charset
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
    val isDirty: Boolean = false,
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
class TextViewerViewModel @Inject constructor() : ViewModel() {

    private val _uiState = MutableStateFlow(TextViewerUiState())
    val uiState: StateFlow<TextViewerUiState> = _uiState.asStateFlow()

    private var currentFile: File? = null
    private var charset: Charset = Charsets.UTF_8
    private var bom: ByteArray = ByteArray(0)

    fun load(file: File) {
        if (currentFile?.absolutePath == file.absolutePath && !_uiState.value.isLoading) return
        currentFile = file
        val ext = file.extension.lowercase(Locale.ROOT)
        _uiState.value = TextViewerUiState(fileName = file.name, extension = ext, isLoading = true)
        viewModelScope.launch {
            runCatching {
                readBounded(file)
            }.onSuccess { (decoded, truncated) ->
                val text = decoded.text
                charset = decoded.charset
                bom = decoded.bom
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
                        isLoading = false,
                        error = null,
                    )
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
        if (_uiState.value.isTruncated && editing) {
            _uiState.update { it.copy(message = "Large truncated files are read-only.") }
            return
        }
        _uiState.update { it.copy(isEditing = editing) }
    }

    fun updateContent(newContent: String) {
        _uiState.update { it.copy(content = newContent, isDirty = true) }
    }

    fun save() {
        val file = currentFile ?: return
        val text = _uiState.value.content
        val saveCharset = charset
        val saveBom = bom
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    AtomicFileWriter.write(file) { part ->
                        part.outputStream().use { out ->
                            out.write(saveBom)
                            out.write(text.toByteArray(saveCharset))
                        }
                    }
                }
            }.onSuccess {
                val formattedJson = if (_uiState.value.isJson) {
                    withContext(Dispatchers.Default) { formatJsonOrNull(text) }
                } else {
                    null
                }
                _uiState.update {
                    it.copy(
                        prettyJson = formattedJson,
                        isDirty = false,
                        isEditing = false,
                        message = "Saved ${file.name}.",
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(message = err.message ?: "Couldn't save file.") }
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
    }
}
