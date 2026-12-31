package app.aetherfiles.core.archive

import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.File

/** Called from rar_jni.cpp, by name, while an archive is read. */
internal abstract class RarCallbacks {
    /** The password for encrypted names or data, or null to stop with "password required". */
    abstract fun password(): String?

    /** Decompressed bytes of the current entry; false (or throwing) stops the archive. */
    abstract fun onData(buffer: ByteArray, length: Int): Boolean

    /** A part of a multi-part archive couldn't be found. */
    abstract fun missingVolume(name: String)
}

/** The native UnRAR bridge (rar_jni.cpp); registered when the library loads. */
internal object RarNative {
    const val MODE_LIST = 0
    const val MODE_EXTRACT = 1
    const val SKIP = 0
    const val TEST = 1

    const val SUCCESS = 0
    const val END_ARCHIVE = 10
    const val NO_MEMORY = 11
    const val BAD_DATA = 12
    const val BAD_ARCHIVE = 13
    const val UNKNOWN_FORMAT = 14
    const val EOPEN = 15
    const val EREAD = 18
    const val MISSING_PASSWORD = 22
    const val BAD_PASSWORD = 24
    const val LARGE_DICT = 25
    const val USER_LIMIT = 26

    const val FLAG_VOLUME = 0x0001
    const val FLAG_ENCRYPTED_HEADERS = 0x0080
    const val FLAG_FIRST_VOLUME = 0x0100

    const val ENTRY_ENCRYPTED = 0x04
    const val ENTRY_DIRECTORY = 0x20

    val loaded: Boolean by lazy { runCatching { System.loadLibrary("aetherrar") }.isSuccess }

    @JvmStatic external fun nativeOpen(path: String, mode: Int, maxAllocateMb: Int, callbacks: RarCallbacks, out: IntArray): Long

    /** out: code, flags, unpacked size, packed size, Windows mtime, link type, dictionary KB. */
    @JvmStatic external fun nativeReadHeader(handle: Long, out: LongArray): String?

    @JvmStatic external fun nativeProcess(handle: Long, operation: Int): Int

    @JvmStatic external fun nativeClose(handle: Long)
}

internal class RarHeader(
    val name: String,
    val flags: Int,
    val unpackedBytes: Long,
    val packedBytes: Long,
    val lastModifiedEpochMs: Long,
    val linkType: Int,
) {
    val isDirectory: Boolean get() = flags and RarNative.ENTRY_DIRECTORY != 0
    val isEncrypted: Boolean get() = flags and RarNative.ENTRY_ENCRYPTED != 0
    val isLink: Boolean get() = linkType != 0
}

/** One open RAR archive. Not thread-safe: UnRAR's error state is global, so callers hold [RarArchive.lock]. */
internal class RarArchive private constructor(
    private val handle: Long,
    val flags: Int,
    private val callbacks: Callbacks,
) : Closeable {
    private val out = LongArray(7)
    private var closed = false

    val hasEncryptedHeaders: Boolean get() = flags and RarNative.FLAG_ENCRYPTED_HEADERS != 0

    /** The next entry, or null at the end; [ArchiveException]s for damaged or locked archives. */
    fun next(): RarHeader? {
        val name = RarNative.nativeReadHeader(handle, out)
        val code = out[0].toInt()
        if (code == RarNative.END_ARCHIVE) return null
        if (code != RarNative.SUCCESS || name == null) throw callbacks.failure(code, hasEncryptedHeaders)
        return RarHeader(
            name = name,
            flags = out[1].toInt(),
            unpackedBytes = out[2],
            packedBytes = out[3],
            lastModifiedEpochMs = windowsTimeToEpochMs(out[4]),
            linkType = out[5].toInt(),
        )
    }

    fun skip() = ensure(RarNative.nativeProcess(handle, RarNative.SKIP), encrypted = false)

    /** Decompresses the current entry into [sink]; UnRAR checks its CRC or BLAKE2 hash at the end. */
    fun read(header: RarHeader, sink: (ByteArray, Int) -> Unit) {
        callbacks.sink = sink
        try {
            ensure(RarNative.nativeProcess(handle, RarNative.TEST), header.isEncrypted)
        } finally {
            callbacks.sink = null
        }
    }

    private fun ensure(code: Int, encrypted: Boolean) {
        if (code != RarNative.SUCCESS) throw callbacks.failure(code, encrypted || hasEncryptedHeaders)
    }

    override fun close() {
        if (closed) return
        closed = true
        RarNative.nativeClose(handle)
    }

    private class Callbacks(private val password: String?) : RarCallbacks() {
        var sink: ((ByteArray, Int) -> Unit)? = null
        var missing: String? = null

        override fun password(): String? = password?.takeIf { it.isNotEmpty() }

        override fun onData(buffer: ByteArray, length: Int): Boolean {
            val target = sink ?: return false
            target(buffer, length)
            return true
        }

        override fun missingVolume(name: String) {
            missing = File(name).name
        }

        fun failure(code: Int, encrypted: Boolean): ArchiveException = when (code) {
            RarNative.MISSING_PASSWORD -> ArchiveException.PasswordRequired()
            RarNative.BAD_PASSWORD -> ArchiveException.WrongPassword()
            // RAR4 has no password check: a wrong one shows up as damaged data.
            RarNative.BAD_DATA, RarNative.BAD_ARCHIVE ->
                if (encrypted && !password.isNullOrEmpty()) ArchiveException.WrongPassword() else ArchiveException.Damaged()
            RarNative.EOPEN -> missing?.let { ArchiveException("Part \"$it\" of this multi-part archive is missing. Keep all parts in the same folder.") }
                ?: ArchiveException("Couldn't open the archive.")
            RarNative.NO_MEMORY, RarNative.LARGE_DICT, RarNative.USER_LIMIT ->
                ArchiveException("This archive needs more memory than this phone can give it.")
            RarNative.UNKNOWN_FORMAT -> ArchiveException.UnsupportedFormat("This RAR archive uses a method this app can't read.")
            else -> ArchiveException.Damaged()
        }
    }

    companion object {
        /** UnRAR keeps its error state in a global, so one archive is read at a time. */
        val lock = Any()

        fun open(file: File, password: String?, mode: Int): RarArchive {
            if (!RarNative.loaded) throw ArchiveException.UnsupportedFormat("RAR archives can't be opened on this device.")
            val callbacks = Callbacks(password)
            val out = IntArray(2)
            val handle = RarNative.nativeOpen(file.absolutePath, mode, maxAllocateMb(), callbacks, out)
            if (handle == 0L) throw callbacks.failure(out[0], encrypted = out[1] and RarNative.FLAG_ENCRYPTED_HEADERS != 0 || !password.isNullOrEmpty())
            val archive = RarArchive(handle, out[1], callbacks)
            if (out[1] and RarNative.FLAG_VOLUME != 0 && out[1] and RarNative.FLAG_FIRST_VOLUME == 0) {
                archive.close()
                throw ArchiveException("This is a later part of a multi-part archive. Open the first part (for example \"…part1.rar\").")
            }
            return archive
        }

        /** A quarter of the phone's memory, so a huge dictionary fails cleanly instead of exhausting it. */
        private fun maxAllocateMb(): Int {
            val bytes = runCatching { Os.sysconf(OsConstants._SC_PHYS_PAGES) * Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(0L)
            return (bytes / 4 / (1024 * 1024)).coerceIn(256L, 4096L).toInt()
        }

        private const val WINDOWS_TO_UNIX_MS = 11_644_473_600_000L

        internal fun windowsTimeToEpochMs(fileTime: Long): Long =
            if (fileTime <= 0L) 0L else (fileTime / 10_000L - WINDOWS_TO_UNIX_MS).coerceAtLeast(0L)
    }
}
