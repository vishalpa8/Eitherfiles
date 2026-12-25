package app.aetherfiles.core.storage.local

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * Type, size and mtime from a single stat; null when the entry is gone or unreadable. Listings and
 * the index both take mtimes from here, so the values they compare always have the same precision.
 */
fun File.readAttributesOrNull(followLinks: Boolean = true): BasicFileAttributes? = runCatching {
    if (followLinks) {
        Files.readAttributes(toPath(), BasicFileAttributes::class.java)
    } else {
        Files.readAttributes(toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    }
}.getOrNull()

val BasicFileAttributes.modifiedMs: Long get() = lastModifiedTime().toMillis()
