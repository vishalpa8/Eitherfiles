package app.aetherfiles.core.model

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.UUID

/**
 * Writes outputs through a hidden `.aetherpart` sibling and swaps it into place only after the
 * writer finishes, so a failed or cancelled write never replaces or truncates the target.
 */
object AtomicFileWriter {
    const val PART_SUFFIX = ".aetherpart"
    private const val MAX_PUBLISH_ATTEMPTS = 10_000
    private val PUBLISH_LOCK = Any()

    fun partFileFor(target: File): File {
        val parent = target.absoluteFile.parentFile ?: throw IOException("Unknown folder for ${target.name}")
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Couldn't create folder ${parent.name}.")
        }
        // Fixed short name so valid 224-255 byte targets never overflow NAME_MAX (255 bytes) or collide on nanoTime.
        return File(parent, ".aether-${UUID.randomUUID()}$PART_SUFFIX")
    }

    /** Replaces [target] with what [writePart] wrote. */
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

    /**
     * Like [write], for a new output: never replaces anything at [target]. When another job or app
     * took the name meanwhile, the output is saved as `name (n)` instead; returns where it went.
     */
    inline fun writeNew(target: File, writePart: (part: File) -> Unit): File {
        val part = partFileFor(target)
        try {
            writePart(part)
            if (!part.isFile) throw IOException("Couldn't write ${target.name}.")
            sync(part)
            return publishWithoutOverwrite(part, target.absoluteFile.parentFile, target.name, isDirectory = false).toFile()
        } catch (t: Throwable) {
            runCatching { Files.deleteIfExists(part.toPath()) }
            throw t
        }
    }

    fun commit(part: File, target: File) {
        if (!part.isFile) throw IOException("Couldn't write ${target.name}.")
        sync(part)
        try {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** On disk before the swap: otherwise a power cut can leave the target empty instead of old or new. */
    fun sync(part: File) {
        FileChannel.open(part.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
    }

    /**
     * Moves a finished temp file or folder to [name] in [dstDir] without ever replacing what is
     * there: when another job or app took the name in the meantime, it is published as `name (n)`.
     *
     * POSIX `rename(2)` overwrites an existing target, and Java's `Files.move` without
     * `REPLACE_EXISTING` only does a non-atomic existence check before calling `rename(2)`. We
     * serialize publishes in-process and prefer `Files.createLink` (atomic `EEXIST` in the kernel)
     * whenever the filesystem supports hard links, falling back to a guarded move on FAT32/FUSE.
     */
    fun publishWithoutOverwrite(tempFile: File, dstDir: File, name: String, isDirectory: Boolean): Path {
        val tempPath = tempFile.toPath()
        val dot = if (isDirectory) -1 else name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        synchronized(PUBLISH_LOCK) {
            var candidate = name
            var counter = 0
            var canHardLink = !isDirectory
            while (true) {
                val targetPath = File(dstDir, candidate).toPath()
                if (canHardLink) {
                    try {
                        Files.createLink(targetPath, tempPath)
                        runCatching { Files.deleteIfExists(tempPath) }
                        return targetPath
                    } catch (_: FileAlreadyExistsException) {
                        // Taken; advance to the next numbered name below.
                    } catch (_: UnsupportedOperationException) {
                        canHardLink = false
                        continue
                    } catch (_: SecurityException) {
                        canHardLink = false
                        continue
                    } catch (_: IOException) {
                        // FAT32 / FUSE / sdcardfs reject link(2); fall back to the locked move.
                        canHardLink = false
                        continue
                    }
                } else {
                    if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
                        try {
                            return Files.move(tempPath, targetPath)
                        } catch (_: FileAlreadyExistsException) {
                            // Another process claimed this name; advance below.
                        }
                    }
                }
                counter++
                if (counter > MAX_PUBLISH_ATTEMPTS) throw IOException("Couldn't find a free name for '$name'.")
                candidate = FileFormatters.numberedName(stem, counter, ext)
            }
        }
    }
}
