package app.aetherfiles.feature.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.pdf.PdfEngine
import app.aetherfiles.core.pdf.PdfException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

data class PdfViewerUiState(
    val fileName: String = "",
    val pageCount: Int = 0,
    val isLoading: Boolean = true,
    val isEncrypted: Boolean = false,
    val needsPassword: Boolean = false,
    val passwordError: String? = null,
    val isBusy: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val renderVersion: Int = 0,
)

@HiltViewModel
class PdfViewerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val pdfEngine: PdfEngine,
    private val fileIndexer: FileIndexer,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfViewerUiState())
    val uiState: StateFlow<PdfViewerUiState> = _uiState.asStateFlow()

    private val rendererMutex = Mutex()
    private var sourceFile: File? = null
    private var tempUnlockedFile: File? = null
    private var currentPassword: String = ""
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    fun load(file: File) {
        if (sourceFile?.absolutePath == file.absolutePath && renderer != null) return
        sourceFile = file
        currentPassword = ""
        _uiState.value = PdfViewerUiState(fileName = file.name, isLoading = true)
        viewModelScope.launch { openInternal(password = "") }
    }

    fun submitPassword(password: String) {
        if (password.isEmpty()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, passwordError = null) }
            openInternal(password)
        }
    }

    fun lock(password: String, inPlace: Boolean) {
        val file = sourceFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            runCatching {
                pdfEngine.lockPdf(file, password, inPlace)
            }.onSuccess { out ->
                file.parentFile?.absolutePath?.let(fileIndexer::refreshDirectory)
                if (inPlace) {
                    currentPassword = password
                    openInternal(password)
                    _uiState.update { it.copy(isBusy = false, message = "PDF locked.") }
                } else {
                    _uiState.update { it.copy(isBusy = false, message = "Saved locked copy as \"${out.name}\".") }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, message = err.message ?: "Couldn't lock PDF.") }
            }
        }
    }

    fun unlock(password: String, inPlace: Boolean) {
        val file = sourceFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            runCatching {
                pdfEngine.unlockPdf(file, password, inPlace)
            }.onSuccess { out ->
                file.parentFile?.absolutePath?.let(fileIndexer::refreshDirectory)
                if (inPlace) {
                    currentPassword = ""
                    openInternal("")
                    _uiState.update { it.copy(isBusy = false, message = "PDF unlocked.") }
                } else {
                    _uiState.update { it.copy(isBusy = false, message = "Saved unlocked copy as \"${out.name}\".") }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, message = err.message ?: "Couldn't unlock PDF.") }
            }
        }
    }

    fun split(pageSpec: String) {
        val file = sourceFile ?: return
        val parent = file.parentFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val existing = parent.list()?.toSet().orEmpty()
            val stem = file.name.removeSuffix(".pdf").removeSuffix(".PDF")
            val destName = FileFormatters.generateUniqueName("$stem (pages).pdf", false, existing)
            val dest = File(parent, destName)
            runCatching {
                pdfEngine.splitPdf(file, pageSpec, dest, currentPassword)
            }.onSuccess { out ->
                parent.absolutePath.let(fileIndexer::refreshDirectory)
                _uiState.update { it.copy(isBusy = false, message = "Saved \"${out.name}\".") }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, message = err.message ?: "Couldn't extract pages.") }
            }
        }
    }

    fun rotateAll(degrees: Int) {
        val file = sourceFile ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            runCatching {
                pdfEngine.rotatePages(file, degrees, pageIndicesOneBased = null, inPlace = true, password = currentPassword)
            }.onSuccess {
                file.parentFile?.absolutePath?.let(fileIndexer::refreshDirectory)
                openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = "Rotated pages $degrees°.") }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, message = err.message ?: "Couldn't rotate pages.") }
            }
        }
    }

    fun reorder(orderSpec: String) {
        val file = sourceFile ?: return
        val total = _uiState.value.pageCount
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            runCatching {
                val order = app.aetherfiles.core.pdf.PageRangeParser.parse(orderSpec, total)
                pdfEngine.reorderPages(file, order, inPlace = true, password = currentPassword)
            }.onSuccess {
                file.parentFile?.absolutePath?.let(fileIndexer::refreshDirectory)
                openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = "Updated page order.") }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, message = err.message ?: "Couldn't reorder pages.") }
            }
        }
    }

    suspend fun renderPage(index: Int, targetWidthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        rendererMutex.withLock {
            val r = renderer ?: return@withContext null
            if (index !in 0 until r.pageCount) return@withContext null
            runCatching {
                r.openPage(index).use { page ->
                    val width = targetWidthPx.coerceIn(480, 1800)
                    val height = ((page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)) * width)
                        .toInt().coerceIn(200, 3200)
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            }.getOrNull()
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private suspend fun openInternal(password: String) = withContext(Dispatchers.IO) {
        val file = sourceFile ?: return@withContext
        closeRenderer()
        try {
            val inspection = pdfEngine.inspect(file)
            if (inspection.requiresPassword && password.isEmpty()) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isEncrypted = true,
                        needsPassword = true,
                        passwordError = null,
                    )
                }
                return@withContext
            }

            val fileToRender: File = if (inspection.isEncrypted) {
                val tmpDir = File(context.cacheDir, "pdf_view").apply { mkdirs() }
                val tmp = File(tmpDir, "view_${System.nanoTime()}.pdf")
                pdfEngine.decryptToTempFile(file, password, tmp)
                tempUnlockedFile = tmp
                currentPassword = password
                tmp
            } else {
                file
            }

            rendererMutex.withLock {
                val descriptor = ParcelFileDescriptor.open(fileToRender, ParcelFileDescriptor.MODE_READ_ONLY)
                val pdfRenderer = PdfRenderer(descriptor)
                pfd = descriptor
                renderer = pdfRenderer
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        isEncrypted = inspection.isEncrypted,
                        needsPassword = false,
                        passwordError = null,
                        pageCount = pdfRenderer.pageCount,
                        error = null,
                        renderVersion = it.renderVersion + 1,
                    )
                }
            }
        } catch (_: PdfException.WrongPassword) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isEncrypted = true,
                    needsPassword = true,
                    passwordError = "Incorrect password.",
                )
            }
        } catch (e: Exception) {
            _uiState.update {
                it.copy(
                    isLoading = false,
                    error = e.message ?: "Unable to open this PDF.",
                )
            }
        }
    }

    private suspend fun closeRenderer() {
        rendererMutex.withLock {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            renderer = null
            pfd = null
        }
        tempUnlockedFile?.delete()
        tempUnlockedFile = null
    }

    override fun onCleared() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        tempUnlockedFile?.delete()
        super.onCleared()
    }
}
