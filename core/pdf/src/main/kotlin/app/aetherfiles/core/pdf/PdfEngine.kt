package app.aetherfiles.core.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import app.aetherfiles.core.model.AtomicFileWriter
import app.aetherfiles.core.model.FileFormatters
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Streamed, temp-file-backed PDF toolkit built on PdfBox-Android.
 * Uses AES-256 for locking and writes every output atomically via a `.aetherpart` file.
 */
@Singleton
class PdfEngine @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    @Volatile
    private var initialized = false

    private fun ensureInit() {
        if (!initialized) {
            synchronized(this) {
                if (!initialized) {
                    PDFBoxResourceLoader.init(context.applicationContext)
                    initialized = true
                }
            }
        }
    }

    private val inspections = object : LinkedHashMap<String, CachedInspection>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedInspection>): Boolean =
            size > MAX_CACHED_INSPECTIONS
    }
    private val viewCopies = LinkedHashMap<String, ViewCopy>(8, 0.75f, true)
    private val viewCacheMutex = Mutex()
    private val viewCacheSwept = AtomicBoolean(false)
    private val viewCacheDir: File get() = File(context.cacheDir, VIEW_CACHE_DIR)
    private val scratchDir: File get() = File(context.cacheDir, SCRATCH_CACHE_DIR).apply { mkdirs() }

    private fun tempMem(): MemoryUsageSetting =
        MemoryUsageSetting.setupTempFileOnly().apply { tempDir = scratchDir }

    /**
     * Reports encryption and page count. Unencrypted files are answered from the trailer and
     * PdfRenderer without a PdfBox parse; results are cached by path, modification time and size.
     */
    suspend fun inspect(file: File): PdfInspection = withContext(Dispatchers.IO) {
        val stamp = FileStamp.of(file)
        synchronized(inspections) { inspections[file.absolutePath] }
            ?.takeIf { it.stamp == stamp }
            ?.let { return@withContext it.inspection }
        val result = when (PdfTrailerInspector.isEncrypted(file)) {
            false -> rendererPageCount(file)?.let { pages ->
                PdfInspection(file = file, isEncrypted = false, requiresPassword = false, pageCount = pages)
            }
            else -> null
        } ?: inspectWithPdfBox(file)
        synchronized(inspections) { inspections[file.absolutePath] = CachedInspection(stamp, result) }
        result
    }

    private fun rendererPageCount(file: File): Int? = try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { it.pageCount }
        }
    } catch (_: Exception) {
        null
    }

    private fun inspectWithPdfBox(file: File): PdfInspection {
        ensureInit()
        return try {
            PDDocument.load(file, "", tempMem()).use { doc ->
                PdfInspection(
                    file = file,
                    isEncrypted = doc.isEncrypted,
                    requiresPassword = false,
                    pageCount = doc.numberOfPages,
                )
            }
        } catch (_: InvalidPasswordException) {
            PdfInspection(
                file = file,
                isEncrypted = true,
                requiresPassword = true,
                pageCount = 0,
            )
        } catch (e: Exception) {
            throw PdfException("Couldn't read ${file.name}. The file may be damaged.", e)
        }
    }

    private fun forgetCached(file: File) {
        val key = file.absolutePath
        synchronized(inspections) { inspections.remove(key) }
        val removed = synchronized(viewCopies) { viewCopies.remove(key) }
        removed?.file?.delete()
    }

    /**
     * Encrypts [source] with AES-256 (matching user & owner password, all permissions kept).
     * When [inPlace] is true, replaces [source] atomically; otherwise writes a collision-safe
     * `name (locked).pdf` beside [source].
     */
    suspend fun lockPdf(
        source: File,
        password: String,
        inPlace: Boolean,
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (password.isEmpty()) throw PdfException("Password cannot be empty.")
        val target = if (inPlace) source else siblingCopyFile(source, "locked")
        try {
            saveAtomically(target, newFile = !inPlace) { part ->
                PDDocument.load(source, "", tempMem()).use { doc ->
                    if (doc.isEncrypted) throw PdfException.AlreadyLocked()
                    currentCoroutineContext().ensureActive()
                    doc.protect(protection(password))
                    doc.save(part)
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw PdfException.AlreadyLocked()
        } catch (e: Exception) {
            throw failure(e, "Couldn't lock PDF")
        }
    }

    /**
     * Removes password protection from [source]. When [inPlace] is true, replaces [source] atomically;
     * otherwise writes a collision-safe `name (unlocked).pdf` beside [source].
     */
    suspend fun unlockPdf(
        source: File,
        password: String,
        inPlace: Boolean,
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        val target = if (inPlace) source else siblingCopyFile(source, "unlocked")
        try {
            saveAtomically(target, newFile = !inPlace) { part ->
                PDDocument.load(source, password, tempMem()).use { doc ->
                    if (!doc.isEncrypted) throw PdfException.NotLocked()
                    currentCoroutineContext().ensureActive()
                    doc.isAllSecurityToBeRemoved = true
                    doc.save(part)
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw PdfException.WrongPassword()
        } catch (e: Exception) {
            throw failure(e, "Couldn't unlock PDF")
        }
    }

    /** Writes a temporary unlocked copy for Android's PdfRenderer to display an encrypted PDF. */
    suspend fun decryptToTempFile(source: File, password: String, target: File): File = withContext(Dispatchers.IO) {
        ensureInit()
        try {
            saveAtomically(target, newFile = false) { part ->
                PDDocument.load(source, password, tempMem()).use { doc ->
                    doc.isAllSecurityToBeRemoved = true
                    doc.save(part)
                }
            }
        } catch (_: InvalidPasswordException) {
            throw PdfException.WrongPassword()
        } catch (e: Exception) {
            throw failure(e, "Couldn't open PDF")
        }
    }

    /**
     * Returns a decrypted copy of [source] for display, reusing the one made earlier in this process
     * while [source] is unchanged and the same password is given. Copies live in `cacheDir/pdf_view`
     * and are owned by the engine: callers must not delete them.
     */
    suspend fun decryptedViewCopy(source: File, password: String): File = withContext(Dispatchers.IO) {
        viewCacheMutex.withLock {
            if (viewCacheSwept.compareAndSet(false, true)) sweepViewCache()
            val stamp = FileStamp.of(source)
            val digest = passwordDigest(password)
            synchronized(viewCopies) { viewCopies[source.absolutePath] }
                ?.takeIf { it.stamp == stamp && MessageDigest.isEqual(it.passwordDigest, digest) && it.file.isFile }
                ?.let { return@withContext it.file }

            val target = File(viewCacheDir.apply { mkdirs() }, "view_${java.util.UUID.randomUUID()}.pdf")
            decryptToTempFile(source, password, target)
            val evicted = synchronized(viewCopies) {
                val replaced = viewCopies.put(source.absolutePath, ViewCopy(target, stamp, digest))
                val overflow = viewCopies.keys.take((viewCopies.size - MAX_VIEW_COPIES).coerceAtLeast(0))
                listOfNotNull(replaced?.file) + overflow.mapNotNull { viewCopies.remove(it)?.file }
            }
            evicted.forEach { it.delete() }
            target
        }
    }

    /** Deletes decrypted view copies and PdfBox scratch files left behind by earlier processes. */
    fun clearViewCache() {
        viewCacheSwept.set(true)
        sweepViewCache()
        runCatching { File(context.cacheDir, SCRATCH_CACHE_DIR).listFiles()?.forEach { it.deleteRecursively() } }
    }

    private fun sweepViewCache() {
        val keep = synchronized(viewCopies) { viewCopies.values.mapTo(HashSet()) { it.file.name } }
        viewCacheDir.listFiles()?.forEach { if (it.name !in keep) it.deleteRecursively() }
    }

    private fun passwordDigest(password: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(password.toByteArray(Charsets.UTF_8))

    /** Merges [sources] into [destination], encrypted with [password] when one is given. */
    suspend fun mergePdfs(
        sources: List<File>,
        destination: File,
        password: String? = null,
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (sources.size < 2) throw PdfException("Select at least 2 PDF files to merge.")
        if (password != null && password.isEmpty()) throw PdfException("Password cannot be empty.")
        try {
            if (password == null) {
                saveAtomically(destination, newFile = true) { part -> merge(sources, part) }
            } else {
                val merged = File.createTempFile("merge", ".pdf", scratchDir)
                try {
                    merge(sources, merged)
                    saveAtomically(destination, newFile = true) { part ->
                        PDDocument.load(merged, "", tempMem()).use { doc ->
                            currentCoroutineContext().ensureActive()
                            doc.protect(protection(password))
                            doc.save(part)
                        }
                    }
                } finally {
                    merged.delete()
                }
            }
        } catch (e: InvalidPasswordException) {
            throw PdfException("One of the selected PDFs is password-protected. Unlock it first.", e)
        } catch (e: PdfException) {
            throw e
        } catch (e: Exception) {
            throw failure(e, "Couldn't merge PDFs")
        }
    }

    private suspend fun merge(sources: List<File>, destination: File) {
        val merger = PDFMergerUtility().apply { destinationFileName = destination.absolutePath }
        sources.forEach { file ->
            currentCoroutineContext().ensureActive()
            merger.addSource(file)
        }
        merger.mergeDocuments(tempMem())
    }

    suspend fun splitPdf(
        source: File,
        pageSpec: String,
        destination: File,
        password: String = "",
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        try {
            saveAtomically(destination, newFile = true) { part ->
                PDDocument.load(source, password, tempMem()).use { doc ->
                    val wanted = PageRangeParser.parse(pageSpec, doc.numberOfPages)
                    PDDocument(tempMem()).use { out ->
                        wanted.forEach { oneBased ->
                            currentCoroutineContext().ensureActive()
                            out.importPage(doc.getPage(oneBased - 1))
                        }
                        if (doc.isEncrypted && password.isNotEmpty()) {
                            out.protect(protection(password))
                        }
                        out.save(part)
                    }
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw if (password.isEmpty()) PdfException.PasswordRequired() else PdfException.WrongPassword()
        } catch (e: Exception) {
            throw failure(e, "Couldn't extract pages")
        }
    }

    suspend fun rotatePages(
        source: File,
        degrees: Int,
        pageIndicesOneBased: Set<Int>?,
        inPlace: Boolean,
        password: String = "",
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (degrees % 90 != 0) throw PdfException("Rotation must be a multiple of 90 degrees.")
        val target = if (inPlace) source else siblingCopyFile(source, "rotated")
        try {
            saveAtomically(target, newFile = !inPlace) { part ->
                PDDocument.load(source, password, tempMem()).use { doc ->
                    val total = doc.numberOfPages
                    val indices = pageIndicesOneBased ?: (1..total).toSet()
                    indices.forEach { p ->
                        currentCoroutineContext().ensureActive()
                        if (p in 1..total) {
                            val page = doc.getPage(p - 1)
                            page.rotation = ((page.rotation + degrees) % 360 + 360) % 360
                        }
                    }
                    if (doc.isEncrypted && password.isNotEmpty()) {
                        doc.protect(protection(password))
                    } else if (doc.isEncrypted) {
                        // Opened without a password, so only owner restrictions were set; the old encryption
                        // can't be written back without its owner password. Split and reorder drop it too.
                        doc.isAllSecurityToBeRemoved = true
                    }
                    doc.save(part)
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw if (password.isEmpty()) PdfException.PasswordRequired() else PdfException.WrongPassword()
        } catch (e: Exception) {
            throw failure(e, "Couldn't rotate pages")
        }
    }

    suspend fun reorderPages(
        source: File,
        newOrderOneBased: List<Int>,
        inPlace: Boolean,
        password: String = "",
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (newOrderOneBased.isEmpty()) throw PdfException.InvalidPages("Keep at least one page.")
        val target = if (inPlace) source else siblingCopyFile(source, "reordered")
        try {
            saveAtomically(target, newFile = !inPlace) { part ->
                PDDocument.load(source, password, tempMem()).use { doc ->
                    val total = doc.numberOfPages
                    if (newOrderOneBased.any { it !in 1..total }) {
                        throw PdfException.InvalidPages("Page order contains a page outside 1–$total.")
                    }
                    if (newOrderOneBased.size != total || newOrderOneBased.toSet().size != total) {
                        throw PdfException.InvalidPages("Include every page from 1 to $total exactly once (use Split to extract a subset).")
                    }
                    PDDocument(tempMem()).use { out ->
                        newOrderOneBased.forEach { oneBased ->
                            currentCoroutineContext().ensureActive()
                            out.importPage(doc.getPage(oneBased - 1))
                        }
                        if (doc.isEncrypted && password.isNotEmpty()) {
                            out.protect(protection(password))
                        }
                        out.save(part)
                    }
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw if (password.isEmpty()) PdfException.PasswordRequired() else PdfException.WrongPassword()
        } catch (e: Exception) {
            throw failure(e, "Couldn't reorder pages")
        }
    }

    /** Writes one page per readable image to [destination], encrypted with [password] when one is given. */
    suspend fun imagesToPdf(
        images: List<File>,
        destination: File,
        password: String? = null,
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (images.isEmpty()) throw PdfException("Select at least one image.")
        if (password != null && password.isEmpty()) throw PdfException("Password cannot be empty.")
        try {
            PDDocument(tempMem()).use { doc ->
                var added = 0
                for (imgFile in images) {
                    currentCoroutineContext().ensureActive()
                    val bitmap = decodeNormalizedBitmap(imgFile, MAX_IMAGE_DIM) ?: continue
                    try {
                        val pageRect = fitToA4OrAspect(bitmap.width, bitmap.height)
                        val page = PDPage(pageRect)
                        doc.addPage(page)
                        val pdImage = JPEGFactory.createFromImage(doc, bitmap, 0.88f)
                        PDPageContentStream(doc, page).use { stream ->
                            stream.drawImage(pdImage, 0f, 0f, pageRect.width, pageRect.height)
                        }
                        added++
                    } finally {
                        bitmap.recycle()
                    }
                }
                if (added == 0) throw PdfException("None of the selected images could be read.")
                if (password != null) doc.protect(protection(password))
                saveAtomically(destination, newFile = true) { part -> doc.save(part) }
            }
        } catch (e: PdfException) {
            throw e
        } catch (e: Exception) {
            throw failure(e, "Couldn't create PDF")
        }
    }

    private fun decodeNormalizedBitmap(file: File, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > maxDim || h / sample > maxDim) sample *= 2
        var decoded: Bitmap? = null
        repeat(3) {
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            decoded = try {
                BitmapFactory.decodeFile(file.absolutePath, opts)
            } catch (_: OutOfMemoryError) {
                sample *= 2
                null
            }
            if (decoded != null) return@repeat
        }
        var bitmap = decoded ?: return null

        // Apply EXIF orientation so portrait photos don't land sideways in the PDF.
        val orientation = runCatching {
            ExifInterface(file.absolutePath).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = exifMatrix(orientation)
        if (matrix != null) {
            val rotated = try {
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            } catch (_: OutOfMemoryError) {
                null
            }
            if (rotated != null && rotated !== bitmap) {
                bitmap.recycle()
                bitmap = rotated
            }
        }

        // Composite alpha onto white so transparent PNGs don't turn black when JPEG-encoded.
        if (bitmap.hasAlpha()) {
            val opaque = try {
                createBitmap(bitmap.width, bitmap.height).also { dst ->
                    val canvas = Canvas(dst)
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                }
            } catch (_: OutOfMemoryError) {
                null
            }
            if (opaque != null) {
                bitmap.recycle()
                bitmap = opaque
            }
        }
        return bitmap
    }

    private fun exifMatrix(orientation: Int): Matrix? = when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> Matrix().apply { postRotate(90f) }
        ExifInterface.ORIENTATION_ROTATE_180 -> Matrix().apply { postRotate(180f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> Matrix().apply { postRotate(270f) }
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> Matrix().apply { postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> Matrix().apply { postScale(1f, -1f) }
        ExifInterface.ORIENTATION_TRANSPOSE -> Matrix().apply { postRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_TRANSVERSE -> Matrix().apply { postRotate(270f); postScale(-1f, 1f) }
        else -> null
    }

    /** Fits image proportionally to A4 width while preserving exact aspect ratio (never stretching panoramas). */
    private fun fitToA4OrAspect(widthPx: Int, heightPx: Int): PDRectangle {
        val w = widthPx.toFloat().coerceAtLeast(1f)
        val h = heightPx.toFloat().coerceAtLeast(1f)
        val baseWidth = PDRectangle.A4.width
        var pageW = baseWidth
        var pageH = baseWidth * (h / w)
        if (pageH > MAX_PAGE_PT) {
            val scale = MAX_PAGE_PT / pageH
            pageW *= scale
            pageH = MAX_PAGE_PT
        } else if (pageH < MIN_PAGE_PT) {
            val scale = MIN_PAGE_PT / pageH
            pageW = (pageW * scale).coerceAtMost(MAX_PAGE_PT)
            pageH = pageW * (h / w)
        }
        return PDRectangle(pageW, pageH)
    }

    private fun siblingCopyFile(source: File, tag: String): File {
        val parent = source.parentFile ?: throw IOException("Unknown folder for ${source.name}")
        val stem = source.name.removeSuffix(".pdf").removeSuffix(".PDF")
        return FileFormatters.uniqueSibling(parent, FileFormatters.fitName(stem, " ($tag).pdf"), isDirectory = false)
    }

    /**
     * Swaps the written part into [target] only after [write] returns, so callers must close every
     * document they loaded inside [write]: replacing a file that is still open fails on shared storage.
     * A [newFile] never replaces anything: if another job took the name meanwhile it's saved as
     * `name (n).pdf`, and the returned file says where it went.
     */
    private suspend inline fun saveAtomically(
        target: File,
        newFile: Boolean,
        crossinline write: suspend (part: File) -> Unit,
    ): File {
        val saved = if (newFile) {
            AtomicFileWriter.writeNew(target) { part ->
                write(part)
                currentCoroutineContext().ensureActive()
            }
        } else {
            AtomicFileWriter.write(target) { part ->
                write(part)
                currentCoroutineContext().ensureActive()
            }
        }
        return saved.also(::forgetCached)
    }

    private fun protection(password: String) =
        StandardProtectionPolicy(password, password, AccessPermission()).apply {
            encryptionKeyLength = 256
            isPreferAES = true
        }

    private fun failure(e: Exception, action: String): Exception = when {
        e is CancellationException -> e
        // A full disk said "the file may be damaged", sending the user after the wrong problem.
        e.isOutOfSpace() -> PdfException("$action. There isn't enough free space.", e)
        else -> PdfException("$action. The file may be damaged.", e)
    }

    private fun Throwable.isOutOfSpace(): Boolean =
        generateSequence(this) { it.cause }.take(8).any { t ->
            val msg = t.message.orEmpty()
            msg.contains("ENOSPC") || msg.contains("No space left", ignoreCase = true)
        }

    private data class FileStamp(val lastModified: Long, val length: Long) {
        companion object {
            fun of(file: File) = FileStamp(file.lastModified(), file.length())
        }
    }

    private class CachedInspection(val stamp: FileStamp, val inspection: PdfInspection)

    private class ViewCopy(val file: File, val stamp: FileStamp, val passwordDigest: ByteArray)

    companion object {
        private const val MAX_IMAGE_DIM = 2480
        private const val MAX_CACHED_INSPECTIONS = 64
        private const val MAX_VIEW_COPIES = 4
        private const val VIEW_CACHE_DIR = "pdf_view"
        private const val SCRATCH_CACHE_DIR = "pdf_scratch"
        private const val MIN_PAGE_PT = 100f
        private const val MAX_PAGE_PT = 1600f
    }
}
