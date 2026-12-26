package app.aetherfiles.feature.browser

import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.hasFilePath
import app.aetherfiles.core.storage.local.LocalStorageProvider

internal enum class FileTool { EXTRACT, COMPRESS, MERGE_PDFS, CREATE_PDF, LOCK_PDF, UNLOCK_PDF }

internal val FileEntry.isPdf: Boolean get() = !isDirectory && extension.equals("pdf", ignoreCase = true)

/**
 * The file tools that fit [entries], the same in a folder and in a media category. Every tool
 * needs all of them on this device and of the one kind it works on, so a mixed selection simply
 * doesn't offer it:
 * - all archives: Extract; no archive at all: Compress; a mix of both: neither;
 * - two or more PDFs, none of them locked: Merge;
 * - only images: Create PDF;
 * - a single PDF: Lock or Unlock, whichever fits it.
 *
 * [pdfLocked] says whether each PDF has a password, by [FileEntry.reference] key; a PDF missing
 * from it (still being checked, or unreadable) offers nothing that depends on it.
 */
internal fun fileToolsFor(
    entries: List<FileEntry>,
    isArchive: (FileEntry) -> Boolean,
    pdfLocked: Map<String, Boolean>,
    canWriteOutput: Boolean = true,
): List<FileTool> {
    if (!canWriteOutput || entries.isEmpty() || entries.any { !it.reference.hasFilePath }) return emptyList()
    val archives = entries.count(isArchive)
    if (archives == entries.size) return listOf(FileTool.EXTRACT)
    if (archives > 0) return emptyList()
    return buildList {
        add(FileTool.COMPRESS)
        if (entries.all { it.isPdf }) {
            val locked = entries.map { pdfLocked[it.reference.stableKey] }
            when {
                entries.size == 1 -> when (locked.single()) {
                    true -> add(FileTool.UNLOCK_PDF)
                    false -> add(FileTool.LOCK_PDF)
                    null -> Unit
                }
                locked.all { it == false } -> add(FileTool.MERGE_PDFS)
            }
        }
        if (entries.all { !it.isDirectory && it.category == FileCategory.IMAGES }) add(FileTool.CREATE_PDF)
    }
}

/**
 * The name a tool suggests for the file it makes, without an extension: one item's own name, or
 * for several, the name of the folder they are all in; [fallback] when there's neither.
 */
internal fun suggestedOutputName(entries: List<FileEntry>, fallback: String): String {
    val single = entries.singleOrNull()
    val name = if (single != null) {
        if (single.isDirectory) single.name else single.name.substringBeforeLast('.')
    } else {
        entries.mapTo(HashSet()) { entry ->
            entry.parentReference?.takeIf { it.providerId == LocalStorageProvider.PROVIDER_ID }?.id
        }.singleOrNull()?.substringAfterLast('/')
    }
    return name?.takeIf { it.isNotBlank() } ?: fallback
}
