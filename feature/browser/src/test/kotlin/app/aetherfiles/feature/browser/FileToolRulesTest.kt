package app.aetherfiles.feature.browser

import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.feature.browser.FileTool.COMPRESS
import app.aetherfiles.feature.browser.FileTool.CREATE_PDF
import app.aetherfiles.feature.browser.FileTool.EXTRACT
import app.aetherfiles.feature.browser.FileTool.LOCK_PDF
import app.aetherfiles.feature.browser.FileTool.MERGE_PDFS
import app.aetherfiles.feature.browser.FileTool.UNLOCK_PDF
import org.junit.Assert.assertEquals
import org.junit.Test

class FileToolRulesTest {
    private val zip = file("a.zip", FileCategory.ARCHIVES)
    private val sevenZ = file("b.7z", FileCategory.ARCHIVES)
    private val pdf = file("c.pdf", FileCategory.DOCUMENTS)
    private val pdf2 = file("d.pdf", FileCategory.DOCUMENTS)
    private val locked = file("e.pdf", FileCategory.DOCUMENTS)
    private val photo = file("f.jpg", FileCategory.IMAGES)
    private val photo2 = file("g.png", FileCategory.IMAGES)
    private val folder = file("Folder", FileCategory.OTHER, isDirectory = true)
    private val lockState = mapOf(pdf.key to false, pdf2.key to false, locked.key to true)

    private fun tools(vararg entries: FileEntry, pdfLocked: Map<String, Boolean> = lockState) =
        fileToolsFor(entries.toList(), { it.extension in setOf("zip", "7z") }, pdfLocked)

    @Test
    fun `archives only extract, and only when every item is one`() {
        assertEquals(listOf(EXTRACT), tools(zip))
        assertEquals(listOf(EXTRACT), tools(zip, sevenZ))
        assertEquals(emptyList<FileTool>(), tools(zip, pdf))
        assertEquals(emptyList<FileTool>(), tools(zip, folder))
    }

    @Test
    fun `anything that isn't an archive compresses`() {
        assertEquals(listOf(COMPRESS), tools(folder))
        assertEquals(listOf(COMPRESS), tools(folder, pdf, photo))
    }

    @Test
    fun `a single pdf locks or unlocks by its real state`() {
        assertEquals(listOf(COMPRESS, LOCK_PDF), tools(pdf))
        assertEquals(listOf(COMPRESS, UNLOCK_PDF), tools(locked))
        assertEquals(listOf(COMPRESS), tools(pdf, pdfLocked = emptyMap()))
    }

    @Test
    fun `pdfs merge only when none has a password`() {
        assertEquals(listOf(COMPRESS, MERGE_PDFS), tools(pdf, pdf2))
        assertEquals(listOf(COMPRESS), tools(pdf, locked))
        assertEquals(listOf(COMPRESS), tools(pdf, pdf2, pdfLocked = mapOf(pdf.key to false)))
        assertEquals(listOf(COMPRESS), tools(pdf, photo))
    }

    @Test
    fun `only images make a pdf`() {
        assertEquals(listOf(COMPRESS, CREATE_PDF), tools(photo))
        assertEquals(listOf(COMPRESS, CREATE_PDF), tools(photo, photo2))
        assertEquals(listOf(COMPRESS), tools(photo, folder))
    }

    @Test
    fun `media category items get the same tools as files in a folder`() {
        val media = { entry: FileEntry -> entry.copy(reference = StorageReference("mediastore", "content://media/${entry.name}", entry.name)) }
        val lockState = mapOf(media(pdf).key to false, media(pdf2).key to false)
        assertEquals(listOf(COMPRESS, MERGE_PDFS), tools(media(pdf), media(pdf2), pdfLocked = lockState))
        assertEquals(listOf(COMPRESS, CREATE_PDF), tools(media(photo), photo2))
        assertEquals(listOf(EXTRACT), tools(media(zip)))
    }

    @Test
    fun `nothing for items that aren't on this device`() {
        val remote = zip.copy(reference = StorageReference("saf", "content://x", "x"))
        assertEquals(emptyList<FileTool>(), tools(remote))
        assertEquals(emptyList<FileTool>(), tools(pdf, remote))
        assertEquals(emptyList<FileTool>(), tools())
    }

    @Test
    fun `read-only folder hides all output-writing tools`() {
        assertEquals(
            emptyList<FileTool>(),
            fileToolsFor(listOf(pdf), { it.extension in setOf("zip", "7z") }, lockState, canWriteOutput = false),
        )
        assertEquals(
            emptyList<FileTool>(),
            fileToolsFor(listOf(zip), { it.extension in setOf("zip", "7z") }, lockState, canWriteOutput = false),
        )
    }

    @Test
    fun `suggested names come from the item, or the folder several share`() {
        assertEquals("c", suggestedOutputName(listOf(pdf), "Merged"))
        assertEquals("Folder", suggestedOutputName(listOf(folder), "Archive"))
        assertEquals("storage", suggestedOutputName(listOf(pdf, pdf2), "Merged"))
        val elsewhere = pdf2.copy(parentReference = StorageReference(LocalStorageProvider.PROVIDER_ID, "/other", "/other"))
        assertEquals("Merged", suggestedOutputName(listOf(pdf, elsewhere), "Merged"))
        assertEquals("Images", suggestedOutputName(listOf(photo.copy(parentReference = null), photo2), "Images"))
    }

    private val FileEntry.key get() = reference.stableKey

    private fun file(name: String, category: FileCategory, isDirectory: Boolean = false) = FileEntry(
        reference = StorageReference(LocalStorageProvider.PROVIDER_ID, "/storage/$name", "/storage/$name"),
        name = name,
        parentReference = StorageReference(LocalStorageProvider.PROVIDER_ID, "/storage", "/storage"),
        isDirectory = isDirectory,
        sizeBytes = 1,
        lastModifiedEpochMs = 0,
        mimeType = null,
        extension = if (isDirectory) "" else name.substringAfterLast('.'),
        category = category,
        isHidden = false,
    )
}
