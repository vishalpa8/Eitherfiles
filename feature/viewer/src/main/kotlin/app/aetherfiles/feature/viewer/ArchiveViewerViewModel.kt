package app.aetherfiles.feature.viewer

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.archive.ArchiveEngine
import app.aetherfiles.core.archive.ArchiveEntryInfo
import app.aetherfiles.core.archive.ArchiveException
import app.aetherfiles.core.archive.ArchiveFormat
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.operations.ToolJobRunner
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class ArchiveViewerUiState(
    val fileName: String = "",
    val format: ArchiveFormat? = null,
    val entries: List<ArchiveEntryInfo> = emptyList(),
    val totalUncompressedBytes: Long = 0L,
    val isEncrypted: Boolean = false,
    val needsPassword: Boolean = false,
    val passwordError: String? = null,
    val isLoading: Boolean = true,
    val isListing: Boolean = false,
    val listingBytesRead: Long = 0L,
    val listingTotalBytes: Long = 0L,
    val isTruncated: Boolean = false,
    val isExtracting: Boolean = false,
    val extractProgressText: String? = null,
    val extractedDestination: StorageReference? = null,
    val error: String? = null,
    val message: String? = null,
)

@HiltViewModel
class ArchiveViewerViewModel @Inject constructor(
    private val archiveEngine: ArchiveEngine,
    private val fileIndexer: FileIndexer,
    private val toolJobs: ToolJobRunner,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ArchiveViewerUiState())
    val uiState: StateFlow<ArchiveViewerUiState> = _uiState.asStateFlow()

    private var archiveFile: File? = null
    private var currentPassword: String? = null
    private var inspectJob: Job? = null

    fun load(file: File) {
        if (archiveFile?.absolutePath == file.absolutePath && _uiState.value.entries.isNotEmpty()) return
        archiveFile = file
        currentPassword = null
        _uiState.value = ArchiveViewerUiState(fileName = file.name, isLoading = true)
        inspectInternal(password = null)
    }

    fun submitPassword(password: String) {
        if (password.isEmpty()) return
        currentPassword = password
        _uiState.update { it.copy(isLoading = true, passwordError = null) }
        inspectInternal(password)
    }

    fun extract(toSubfolder: Boolean, passwordOverride: String? = null) {
        val file = archiveFile ?: return
        val parent = file.parentFile ?: return
        val pwd = passwordOverride ?: currentPassword
        if (_uiState.value.isEncrypted && pwd.isNullOrEmpty()) {
            _uiState.update { it.copy(needsPassword = true, passwordError = null) }
            return
        }
        if (_uiState.value.isExtracting) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isExtracting = true,
                    needsPassword = false,
                    extractProgressText = "Extracting…",
                    passwordError = null,
                )
            }
            var destDir = parent
            runCatching {
                toolJobs.run("Extract ${file.name}", changedFolders = listOf(parent)) {
                    if (toSubfolder) {
                        destDir = withContext(Dispatchers.IO) {
                            FileFormatters.uniqueSibling(parent, archiveEngine.defaultExtractFolderName(file.name), isDirectory = true)
                        }
                    }
                    val count = archiveEngine.extract(file, destDir, password = pwd) { progress ->
                        val label = if (progress.totalEntries > 0) {
                            "Extracting ${progress.processedEntries} / ${progress.totalEntries} · ${progress.currentEntry}"
                        } else {
                            "Extracting ${progress.processedEntries} · ${progress.currentEntry}"
                        }
                        _uiState.update { it.copy(extractProgressText = label) }
                    }
                    // Refresh index & browser inside the detached tool job so navigating away still updates listings.
                    fileIndexer.refreshDirectory(parent.absolutePath)
                    changeNotifier.notifyChanged(
                        listOf(StorageReference(LocalStorageProvider.PROVIDER_ID, parent.absolutePath, parent.absolutePath)),
                    )
                    count
                }
            }.onSuccess { count ->
                if (!passwordOverride.isNullOrEmpty()) currentPassword = passwordOverride
                val ref = StorageReference(
                    providerId = LocalStorageProvider.PROVIDER_ID,
                    id = destDir.absolutePath,
                    displayPath = destDir.absolutePath,
                )
                _uiState.update {
                    it.copy(
                        isExtracting = false,
                        extractProgressText = null,
                        extractedDestination = ref,
                        message = "Extracted ${FileFormatters.count(count, "file")} from ${file.name}.",
                    )
                }
            }.onFailure { err ->
                when (err) {
                    is ArchiveException.PasswordRequired -> _uiState.update {
                        it.copy(isExtracting = false, extractProgressText = null, needsPassword = true, passwordError = null)
                    }
                    is ArchiveException.WrongPassword -> _uiState.update {
                        it.copy(isExtracting = false, extractProgressText = null, needsPassword = true, passwordError = "Incorrect password.")
                    }
                    else -> _uiState.update {
                        val reason = when (err) {
                            is ArchiveException.OutOfSpace -> "there isn't enough free space"
                            is ArchiveException.WriteFailed -> "this folder can't be written to"
                            is ArchiveException.SecurityViolation -> "it isn't safe to open"
                            else -> "it may be damaged or in an unsupported format"
                        }
                        it.copy(isExtracting = false, extractProgressText = null, message = "Couldn't extract ${file.name}: $reason.")
                    }
                }
            }
        }
    }

    fun requestPasswordPrompt() {
        _uiState.update { it.copy(needsPassword = true, passwordError = null) }
    }

    fun dismissPasswordPrompt() {
        _uiState.update { it.copy(needsPassword = false, passwordError = null) }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun inspectInternal(password: String?) {
        val file = archiveFile ?: return
        inspectJob?.cancel()
        inspectJob = viewModelScope.launch {
            _uiState.update { it.copy(isListing = true, listingBytesRead = 0L, listingTotalBytes = file.length()) }
            try {
                val info = archiveEngine.inspect(file, password, maxEntries = MAX_LISTED_ENTRIES) { partial ->
                    if (!isActive) return@inspect
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            entries = partial.entries,
                            listingBytesRead = partial.bytesRead,
                            listingTotalBytes = partial.totalBytes,
                        )
                    }
                }
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isListing = false,
                        format = info.format,
                        entries = info.entries,
                        totalUncompressedBytes = info.totalUncompressedBytes,
                        isTruncated = info.isTruncated,
                        isEncrypted = info.isEncrypted,
                        needsPassword = false,
                        passwordError = null,
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Exception) {
                _uiState.update { it.copy(isListing = false) }
                when (err) {
                    is ArchiveException.PasswordRequired -> _uiState.update {
                        it.copy(isLoading = false, isEncrypted = true, needsPassword = true, passwordError = null)
                    }
                    is ArchiveException.WrongPassword -> _uiState.update {
                        it.copy(isLoading = false, isEncrypted = true, needsPassword = true, passwordError = "Incorrect password.")
                    }
                    else -> _uiState.update {
                        it.copy(isLoading = false, error = err.message ?: "Unable to open archive.")
                    }
                }
            }
        }
    }

    companion object {
        const val MAX_LISTED_ENTRIES = 20_000
    }
}
