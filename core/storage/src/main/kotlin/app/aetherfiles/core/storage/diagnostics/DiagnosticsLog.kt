package app.aetherfiles.core.storage.diagnostics

import android.content.Context
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class DiagnosticEntry(val timeMs: Long, val kind: String, val message: String, val detail: String = "")

/**
 * A short record of what went wrong, one entry per line, oldest first. Writing only appends; once the
 * file outgrows [maxBytes] it is cut down to the newest entries. A line cut off by a crash mid-write
 * is skipped when reading, never fatal.
 */
class DiagnosticsFile(
    private val file: File,
    private val maxEntries: Int = 200,
    private val maxBytes: Long = 256 * 1024L,
) {
    @Synchronized
    fun add(entry: DiagnosticEntry) {
        runCatching {
            file.parentFile?.mkdirs()
            file.appendText(encode(entry) + "\n")
            if (file.length() > maxBytes) trim()
        }
    }

    /** Newest first. */
    @Synchronized
    fun read(): List<DiagnosticEntry> = runCatching {
        if (!file.exists()) return emptyList()
        file.readLines().mapNotNull(::decode).takeLast(maxEntries).asReversed()
    }.getOrDefault(emptyList())

    @Synchronized
    fun clear() {
        file.delete()
    }

    private fun trim() {
        val kept = ArrayDeque<String>()
        var bytes = 0L
        // Down to half, so the next trim is many entries away.
        for (line in file.readLines().asReversed()) {
            if (decode(line) == null) continue
            val size = line.toByteArray().size + 1L
            if (kept.size >= maxEntries || bytes + size > maxBytes / 2) break
            kept.addFirst(line)
            bytes += size
        }
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(kept.joinToString(separator = "") { it + "\n" })
        if (!temp.renameTo(file)) {
            file.delete()
            temp.renameTo(file)
        }
    }

    companion object {
        const val MAX_DETAIL_CHARS = 8_000
        const val MAX_MESSAGE_CHARS = 500

        fun encode(e: DiagnosticEntry): String = listOf(
            e.timeMs.toString(),
            escape(e.kind.take(40)),
            escape(e.message.take(MAX_MESSAGE_CHARS)),
            escape(e.detail.take(MAX_DETAIL_CHARS)),
        ).joinToString("\t")

        fun decode(line: String): DiagnosticEntry? {
            val parts = line.split('\t')
            if (parts.size != 4) return null
            val time = parts[0].toLongOrNull() ?: return null
            return DiagnosticEntry(time, unescape(parts[1]) ?: return null, unescape(parts[2]) ?: return null, unescape(parts[3]) ?: return null)
        }

        private fun escape(s: String): String = buildString(s.length) {
            for (c in s) {
                when (c) {
                    '\\' -> append("\\\\")
                    '\t' -> append("\\t")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    else -> append(c)
                }
            }
        }

        /** Null when the text can't have come from [escape], as in a line cut off mid-escape. */
        private fun unescape(s: String): String? {
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '\\') {
                    out.append(c)
                    i++
                    continue
                }
                if (i + 1 >= s.length) return null
                out.append(
                    when (s[i + 1]) {
                        '\\' -> '\\'
                        't' -> '\t'
                        'n' -> '\n'
                        'r' -> '\r'
                        else -> return null
                    },
                )
                i += 2
            }
            return out.toString()
        }
    }
}

/**
 * Crashes and failed operations, kept in app-private storage that isn't backed up. Nothing leaves the
 * phone unless the user shares the report from Settings.
 */
@Singleton
class DiagnosticsLog @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val file = DiagnosticsFile(File(context.noBackupFilesDir, "diagnostics.log"))
    private val _changes = MutableStateFlow(0)

    /** Bumped on every change, so a screen showing the entries knows to read them again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    fun record(kind: String, message: String, detail: String = "") {
        file.add(DiagnosticEntry(System.currentTimeMillis(), kind, message, detail))
        _changes.update { it + 1 }
    }

    fun entries(): List<DiagnosticEntry> = file.read()

    fun clear() {
        file.clear()
        _changes.update { it + 1 }
    }

    /**
     * Plain text for sharing: the phone and app version first, then the entries, newest first, up to
     * [maxChars] so it fits in a share intent.
     */
    fun report(maxChars: Int = 200_000): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        val header = "Aether Files ${version.orEmpty()} diagnostics\n" +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n"
        return formatReport(header, entries(), maxChars)
    }

    companion object {
        const val CRASH = "crash"
        const val OPERATION = "operation"

        fun formatReport(header: String, entries: List<DiagnosticEntry>, maxChars: Int): String {
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT)
            return buildString {
                append(header)
                appendLine()
                if (entries.isEmpty()) appendLine("No problems recorded.")
                for ((index, e) in entries.withIndex()) {
                    val text = buildString {
                        appendLine("${format.format(Date(e.timeMs))}  [${e.kind}]  ${e.message}")
                        if (e.detail.isNotBlank()) appendLine(e.detail.prependIndent("    "))
                    }
                    if (length + text.length > maxChars) {
                        appendLine("… ${entries.size - index} older entries left out")
                        break
                    }
                    append(text)
                }
            }
        }
    }
}
