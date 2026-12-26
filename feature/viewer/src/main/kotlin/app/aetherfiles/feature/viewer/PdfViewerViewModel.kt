package app.aetherfiles.feature.viewer

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aetherfiles.core.indexing.FileIndexer
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.operations.ToolJobRunner
import app.aetherfiles.core.pdf.PdfEngine
import app.aetherfiles.core.pdf.PdfException
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
    private val pdfEngine: PdfEngine,
    private val fileIndexer: FileIndexer,
    private val toolJobs: ToolJobRunner,
    private val changeNotifier: FileChangeNotifier,
) : ViewModel() {

    private val _uiState = MutableStateFlow(PdfViewerUiState())
    val uiState: StateFlow<PdfViewerUiState> = _uiState.asStateFlow()

    private val rendererMutex = Mutex()
    private var sourceFile: File? = null
    private var loadedStamp: Pair<Long, Long>? = null
    private var currentPassword: String = ""
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var openJob: Job? = null
    private var prefetchJob: Job? = null

    @Volatile
    private var cleared = false

    private val pageCache = object : LruCache<PageKey, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
    ) {
        override fun sizeOf(key: PageKey, value: Bitmap): Int = value.allocationByteCount
    }

    fun load(file: File) {
        val stamp = file.length() to file.lastModified()
        if (sourceFile?.absolutePath == file.absolutePath && loadedStamp == stamp && renderer != null) return
        sourceFile = file
        loadedStamp = null
        currentPassword = ""
        prefetchJob?.cancel()
        openJob?.cancel()
        _uiState.value = PdfViewerUiState(fileName = file.name, isLoading = true)
        openJob = viewModelScope.launch { openInternal(password = "") }
    }

    fun submitPassword(password: String) {
        if (password.isEmpty()) return
        openJob?.cancel()
        openJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, passwordError = null) }
            openInternal(password)
        }
    }

    fun lock(password: String, inPlace: Boolean) {
        val file = sourceFile ?: return
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            if (inPlace) {
                prefetchJob?.cancel()
                rendererMutex.withLock { releaseRendererLocked() }
            }
            runCatching {
                toolJobs.run("Lock ${file.name}", lockKey = file.absolutePath) {
                    pdfEngine.lockPdf(file, password, inPlace).also { notifyParentChanged(file) }
                }
            }.onSuccess { out ->
                if (inPlace) {
                    currentPassword = password
                    openInternal(password)
                    _uiState.update { it.copy(isBusy = false, message = "Locked ${file.name} with a password.") }
                } else {
                    _uiState.update { it.copy(isBusy = false, message = "Saved a locked copy as ${out.name}.") }
                }
            }.onFailure { err ->
                if (inPlace) openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = err.friendly("Couldn't lock ${file.name}. The file may be damaged.")) }
            }
        }
    }

    fun unlock(password: String, inPlace: Boolean) {
        val file = sourceFile ?: return
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            if (inPlace) {
                prefetchJob?.cancel()
                rendererMutex.withLock { releaseRendererLocked() }
            }
            runCatching {
                toolJobs.run("Unlock ${file.name}", lockKey = file.absolutePath) {
                    pdfEngine.unlockPdf(file, password, inPlace).also { notifyParentChanged(file) }
                }
            }.onSuccess { out ->
                if (inPlace) {
                    currentPassword = ""
                    openInternal("")
                    _uiState.update { it.copy(isBusy = false, message = "Unlocked ${file.name}.") }
                } else {
                    _uiState.update { it.copy(isBusy = false, message = "Saved an unlocked copy as ${out.name}.") }
                }
            }.onFailure { err ->
                if (inPlace) openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = err.friendly("Couldn't unlock ${file.name}. The file may be damaged.")) }
            }
        }
    }

    fun split(pageSpec: String) {
        val file = sourceFile ?: return
        val parent = file.parentFile ?: return
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val stem = file.name.removeSuffix(".pdf").removeSuffix(".PDF")
            val password = currentPassword
            runCatching {
                toolJobs.run("Extract pages from ${file.name}", lockKey = file.absolutePath) {
                    val dest = withContext(Dispatchers.IO) {
                        FileFormatters.uniqueSibling(parent, FileFormatters.fitName(stem, " (pages).pdf"), isDirectory = false)
                    }
                    pdfEngine.splitPdf(file, pageSpec, dest, password).also { notifyParentChanged(file) }
                }
            }.onSuccess { out ->
                _uiState.update { it.copy(isBusy = false, message = "Saved the pages as ${out.name}.") }
            }.onFailure { err ->
                _uiState.update { it.copy(isBusy = false, message = err.friendly("Couldn't extract pages from ${file.name}.")) }
            }
        }
    }

    fun rotateAll(degrees: Int) {
        val file = sourceFile ?: return
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val password = currentPassword
            prefetchJob?.cancel()
            rendererMutex.withLock { releaseRendererLocked() }
            runCatching {
                toolJobs.run("Rotate ${file.name}", lockKey = file.absolutePath) {
                    pdfEngine.rotatePages(file, degrees, pageIndicesOneBased = null, inPlace = true, password = password)
                        .also { notifyParentChanged(file) }
                }
            }.onSuccess {
                openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = "Rotated every page $degrees°.") }
            }.onFailure { err ->
                openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = err.friendly("Couldn't rotate the pages of ${file.name}.")) }
            }
        }
    }

    fun reorder(orderSpec: String) {
        val file = sourceFile ?: return
        val total = _uiState.value.pageCount
        if (_uiState.value.isBusy) return
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val password = currentPassword
            prefetchJob?.cancel()
            rendererMutex.withLock { releaseRendererLocked() }
            runCatching {
                val order = app.aetherfiles.core.pdf.PageRangeParser.parse(orderSpec, total)
                toolJobs.run("Reorder pages of ${file.name}", lockKey = file.absolutePath) {
                    pdfEngine.reorderPages(file, order, inPlace = true, password = password)
                        .also { notifyParentChanged(file) }
                }
            }.onSuccess {
                openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = "Changed the page order.") }
            }.onFailure { err ->
                openInternal(currentPassword)
                _uiState.update { it.copy(isBusy = false, message = err.friendly("Couldn't change the page order of ${file.name}.")) }
            }
        }
    }

    private fun notifyParentChanged(file: File) {
        val parent = file.parentFile ?: return
        fileIndexer.refreshDirectory(parent.absolutePath)
        changeNotifier.notifyChanged(
            listOf(StorageReference(LocalStorageProvider.PROVIDER_ID, parent.absolutePath, parent.absolutePath)),
        )
    }

    /** Already-rendered bitmap for [index] at [targetWidthPx], without touching the renderer. */
    fun cachedPage(index: Int, targetWidthPx: Int): Bitmap? = pageCache.get(PageKey(index, renderWidth(targetWidthPx)))

    suspend fun renderPage(index: Int, targetWidthPx: Int): Bitmap? {
        val key = PageKey(index, renderWidth(targetWidthPx))
        pageCache.get(key)?.let { return it }
        return withContext(Dispatchers.IO) {
            withRenderer { r ->
                currentCoroutineContext().ensureActive()
                pageCache.get(key) ?: renderLocked(r, key)?.also { pageCache.put(key, it) }
            }
        }
    }

    fun prefetch(indices: IntRange, targetWidthPx: Int) {
        prefetchJob?.cancel()
        if (indices.isEmpty()) return
        prefetchJob = viewModelScope.launch {
            for (index in indices) renderPage(index, targetWidthPx)
        }
    }

    fun dismissMessage() {
        _uiState.update { it.copy(message = null) }
    }

    private fun renderWidth(targetWidthPx: Int): Int = targetWidthPx.coerceIn(MIN_RENDER_WIDTH, MAX_RENDER_WIDTH)

    private fun renderLocked(r: PdfRenderer, key: PageKey): Bitmap? {
        if (key.index !in 0 until r.pageCount) return null
        return runCatching {
            r.openPage(key.index).use { page ->
                val aspect = page.height.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                var width = key.width
                var height = (width * aspect).roundToInt().coerceAtLeast(1)
                if (width.toLong() * height > MAX_PAGE_PIXELS) {
                    val shrink = sqrt(MAX_PAGE_PIXELS.toDouble() / (width.toLong() * height))
                    width = (width * shrink).toInt().coerceAtLeast(1)
                    height = (height * shrink).toInt().coerceAtLeast(1)
                }
                val bitmap = createBitmap(width, height)
                bitmap.eraseColor(Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap
            }
        }.getOrNull()
    }

    /**
     * Runs [block] with the open renderer under [rendererMutex]. If the ViewModel was cleared while
     * the lock was held, the last holder closes the renderer, since onCleared can't wait for the lock.
     */
    private suspend inline fun <T> withRenderer(block: (PdfRenderer) -> T?): T? {
        try {
            return rendererMutex.withLock {
                val r = renderer
                if (cleared || r == null) null else block(r)
            }
        } finally {
            releaseIfCleared()
        }
    }

    private fun releaseIfCleared() {
        if (cleared && rendererMutex.tryLock()) {
            try {
                releaseRendererLocked()
            } finally {
                rendererMutex.unlock()
            }
        }
    }

    private fun releaseRendererLocked() {
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
        renderer = null
        pfd = null
        pageCache.evictAll()
    }

    private suspend fun openInternal(password: String) = withContext(Dispatchers.IO) {
        val file = sourceFile ?: return@withContext
        try {
            val inspection = pdfEngine.inspect(file)
            if (inspection.requiresPassword && password.isEmpty()) {
                rendererMutex.withLock { releaseRendererLocked() }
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
                pdfEngine.decryptedViewCopy(file, password).also { currentPassword = password }
            } else {
                file
            }

            val descriptor = ParcelFileDescriptor.open(fileToRender, ParcelFileDescriptor.MODE_READ_ONLY)
            val pdfRenderer = try {
                PdfRenderer(descriptor)
            } catch (t: Throwable) {
                descriptor.close()
                throw t
            }
            var pageCount = 0
            val installed = try {
                rendererMutex.withLock {
                    if (cleared) {
                        false
                    } else {
                        releaseRendererLocked()
                        pfd = descriptor
                        renderer = pdfRenderer
                        pageCount = pdfRenderer.pageCount
                        loadedStamp = file.length() to file.lastModified()
                        true
                    }
                }
            } catch (t: Throwable) {
                runCatching { pdfRenderer.close() }
                runCatching { descriptor.close() }
                throw t
            }
            if (!installed) {
                runCatching { pdfRenderer.close() }
                runCatching { descriptor.close() }
                return@withContext
            }
            _uiState.update {
                it.copy(
                    isLoading = false,
                    isEncrypted = inspection.isEncrypted,
                    needsPassword = false,
                    passwordError = null,
                    pageCount = pageCount,
                    error = null,
                    renderVersion = it.renderVersion + 1,
                )
            }
        } catch (e: CancellationException) {
            throw e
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
        } finally {
            releaseIfCleared()
        }
    }

    override fun onCleared() {
        cleared = true
        openJob?.cancel()
        prefetchJob?.cancel()
        releaseIfCleared()
    }

    /** The PDF engine's own message, which is already worded for people; anything else gets [fallback]. */
    private fun Throwable.friendly(fallback: String): String = if (this is PdfException) message ?: fallback else fallback

    private data class PageKey(val index: Int, val width: Int)

    private companion object {
        const val MIN_RENDER_WIDTH = 320
        const val MAX_RENDER_WIDTH = 4096
        const val MAX_PAGE_PIXELS = 6_000_000L
    }
}
