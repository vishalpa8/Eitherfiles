package app.aetherfiles.core.model

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Writes outputs through a hidden `.aetherpart` sibling and swaps it into place only after the
 * writer finishes, so a failed or cancelled write never replaces or truncates the target.
 */
object AtomicFileWriter {
    const val PART_SUFFIX = ".aetherpart"

    fun partFileFor(target: File): File {
        val parent = target.absoluteFile.parentFile ?: throw IOException("Unknown folder for ${target.name}")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Couldn't create folder ${parent.name}.")
        }
        // Fixed short name so valid 224-255 byte targets never overflow NAME_MAX (255 bytes) or collide on nanoTime.
        return File(parent, ".aether-${UUID.randomUUID()}$PART_SUFFIX")
    }

    inline fun write(target: File, writePart: (part: File) -> Unit): File {
        val part = partFileFor(target)
        try {
            writePart(part)
            commit(part, target)
        } catch (t: Throwable) {
            runCatching { Files.deleteIfExists(part.toPath()) }
            throw t
        }
        return target
    }

    fun commit(part: File, target: File) {
        if (!part.isFile) throw IOException("Couldn't write ${target.name}.")
        // On disk before the swap: otherwise a power cut can leave the target empty instead of old or new.
        FileChannel.open(part.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
        try {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
