package app.aetherfiles.core.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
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

    private fun tempMem(): MemoryUsageSetting =
        MemoryUsageSetting.setupTempFileOnly().apply { tempDir = context.cacheDir }

    suspend fun inspect(file: File): PdfInspection = withContext(Dispatchers.IO) {
        ensureInit()
        try {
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
            throw PdfException("Couldn't read PDF: ${e.message ?: "corrupted file"}", e)
        }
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
            PDDocument.load(source, "", tempMem()).use { doc ->
                if (doc.isEncrypted) throw PdfException.AlreadyLocked()
                currentCoroutineContext().ensureActive()
                val permissions = AccessPermission()
                val policy = StandardProtectionPolicy(password, password, permissions).apply {
                    encryptionKeyLength = 256
                    isPreferAES = true
                }
                doc.protect(policy)
                saveAtomically(doc, target)
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw PdfException.AlreadyLocked()
        } catch (e: Exception) {
            throw PdfException("Couldn't lock PDF: ${e.message ?: "error"}", e)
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
            PDDocument.load(source, password, tempMem()).use { doc ->
                if (!doc.isEncrypted) throw PdfException.NotLocked()
                currentCoroutineContext().ensureActive()
                doc.isAllSecurityToBeRemoved = true
                saveAtomically(doc, target)
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw PdfException.WrongPassword()
        } catch (e: Exception) {
            throw PdfException("Couldn't unlock PDF: ${e.message ?: "error"}", e)
        }
    }

    /** Writes a temporary unlocked copy for Android's PdfRenderer to display an encrypted PDF. */
    suspend fun decryptToTempFile(source: File, password: String, target: File): File = withContext(Dispatchers.IO) {
        ensureInit()
        try {
            PDDocument.load(source, password, tempMem()).use { doc ->
                doc.isAllSecurityToBeRemoved = true
                saveAtomically(doc, target)
            }
        } catch (_: InvalidPasswordException) {
            throw PdfException.WrongPassword()
        } catch (e: Exception) {
            throw PdfException("Couldn't open PDF: ${e.message ?: "error"}", e)
        }
    }

    suspend fun mergePdfs(sources: List<File>, destination: File): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (sources.size < 2) throw PdfException("Select at least 2 PDF files to merge.")
        val part = partFileFor(destination)
        try {
            val merger = PDFMergerUtility().apply {
                destinationFileName = part.absolutePath
            }
            sources.forEach { file ->
                currentCoroutineContext().ensureActive()
                merger.addSource(file)
            }
            merger.mergeDocuments(tempMem())
            commitPart(part, destination)
        } catch (e: InvalidPasswordException) {
            part.delete()
            throw PdfException("One of the selected PDFs is password-protected. Unlock it first.", e)
        } catch (t: Throwable) {
            part.delete()
            throw if (t is PdfException) t else PdfException("Couldn't merge PDFs: ${t.message ?: "error"}", t)
        }
    }

    suspend fun splitPdf(
        source: File,
        pageSpec: String,
        destination: File,
        password: String = "",
    ): File = withContext(Dispatchers.IO) {
        ensureInit()
        try {
            PDDocument.load(source, password, tempMem()).use { doc ->
                val wanted = PageRangeParser.parse(pageSpec, doc.numberOfPages)
                PDDocument(tempMem()).use { out ->
                    wanted.forEach { oneBased ->
                        currentCoroutineContext().ensureActive()
                        out.importPage(doc.getPage(oneBased - 1))
                    }
                    saveAtomically(out, destination)
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw if (password.isEmpty()) PdfException.PasswordRequired() else PdfException.WrongPassword()
        } catch (e: Exception) {
            throw PdfException("Couldn't extract pages: ${e.message ?: "error"}", e)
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
        val target = if (inPlace) source else siblingCopyFile(source, "rotated")
        try {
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
                saveAtomically(doc, target)
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw if (password.isEmpty()) PdfException.PasswordRequired() else PdfException.WrongPassword()
        } catch (e: Exception) {
            throw PdfException("Couldn't rotate pages: ${e.message ?: "error"}", e)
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
            PDDocument.load(source, password, tempMem()).use { doc ->
                val total = doc.numberOfPages
                if (newOrderOneBased.any { it !in 1..total }) {
                    throw PdfException.InvalidPages("Page order contains a page outside 1–$total.")
                }
                PDDocument(tempMem()).use { out ->
                    newOrderOneBased.forEach { oneBased ->
                        currentCoroutineContext().ensureActive()
                        out.importPage(doc.getPage(oneBased - 1))
                    }
                    saveAtomically(out, target)
                }
            }
        } catch (e: PdfException) {
            throw e
        } catch (_: InvalidPasswordException) {
            throw if (password.isEmpty()) PdfException.PasswordRequired() else PdfException.WrongPassword()
        } catch (e: Exception) {
            throw PdfException("Couldn't reorder pages: ${e.message ?: "error"}", e)
        }
    }

    suspend fun imagesToPdf(images: List<File>, destination: File): File = withContext(Dispatchers.IO) {
        ensureInit()
        if (images.isEmpty()) throw PdfException("Select at least one image.")
        PDDocument(tempMem()).use { doc ->
            var added = 0
            for (imgFile in images) {
                currentCoroutineContext().ensureActive()
                val bitmap = decodeBoundedBitmap(imgFile, MAX_IMAGE_DIM) ?: continue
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
            saveAtomically(doc, destination)
        }
    }

    private fun decodeBoundedBitmap(file: File, maxDim: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null
        var sample = 1
        while (w / sample > maxDim || h / sample > maxDim) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(file.absolutePath, opts)
    }

    /** Scales image dimensions to ~595 pt width (A4 scale) preserving exact aspect ratio. */
    private fun fitToA4OrAspect(widthPx: Int, heightPx: Int): PDRectangle {
        val targetWidth = PDRectangle.A4.width
        val ratio = heightPx.toFloat() / widthPx.toFloat().coerceAtLeast(1f)
        return PDRectangle(targetWidth, (targetWidth * ratio).coerceIn(100f, 1600f))
    }

    private fun siblingCopyFile(source: File, tag: String): File {
        val parent = source.parentFile ?: throw IOException("Unknown folder for ${source.name}")
        val existing = parent.list()?.toSet().orEmpty()
        val stem = source.name.removeSuffix(".pdf").removeSuffix(".PDF")
        val desired = "$stem ($tag).pdf"
        val unique = FileFormatters.generateUniqueName(desired, isDirectory = false, existingNames = existing)
        return File(parent, unique)
    }

    private fun partFileFor(target: File): File {
        target.parentFile?.mkdirs()
        return File(target.parentFile, ".${target.name}.${System.nanoTime()}.aetherpart")
    }

    private fun saveAtomically(doc: PDDocument, target: File): File {
        val part = partFileFor(target)
        return try {
            doc.save(part)
            commitPart(part, target)
        } catch (t: Throwable) {
            part.delete()
            throw t
        }
    }

    private fun commitPart(part: File, target: File): File {
        if (target.exists() && !part.renameTo(target)) {
            val backup = File(target.parentFile, ".${target.name}.bak")
            if (backup.exists()) backup.delete()
            if (!target.renameTo(backup)) {
                part.delete()
                throw IOException("Couldn't replace ${target.name}.")
            }
            if (!part.renameTo(target)) {
                backup.renameTo(target)
                part.delete()
                throw IOException("Couldn't finalize ${target.name}.")
            }
            backup.delete()
        } else if (!target.exists()) {
            if (!part.renameTo(target)) {
                part.delete()
                throw IOException("Couldn't write ${target.name}.")
            }
        }
        return target
    }

    companion object {
        private const val MAX_IMAGE_DIM = 2480
    }
}
