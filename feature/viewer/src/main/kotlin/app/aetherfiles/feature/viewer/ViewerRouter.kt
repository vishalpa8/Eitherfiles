package app.aetherfiles.feature.viewer

import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import java.util.Locale

enum class ViewerKind {
    PDF,
    ARCHIVE,
    TEXT,
    IMAGE,
    MEDIA,
    APK,
    EXTERNAL,
}

object ViewerRouter {
    /**
     * Entries whose id is a content:// URI another app shared with us. Only the media player reads
     * them in place, so a long video isn't copied before it can play.
     */
    const val STREAM_PROVIDER_ID = "stream"

    private val archiveSuffixes = listOf(
        ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst",
        ".tgz", ".tbz2", ".tbz", ".txz", ".tzst",
        ".zip", ".jar", ".7z", ".rar", ".tar", ".gz", ".bz2", ".xz", ".zst",
    )

    private val textExtensions = setOf(
        "txt", "md", "markdown", "json", "xml", "yaml", "yml", "csv", "tsv", "log",
        "kt", "kts", "java", "py", "js", "jsx", "ts", "tsx", "html", "htm", "css", "scss",
        "c", "h", "cpp", "hpp", "rs", "go", "swift", "rb", "php", "sh", "bash", "ps1", "bat",
        "sql", "toml", "ini", "cfg", "conf", "properties", "gradle", "env", "gitignore",
    )

    private val textFileNames = setOf(
        ".gitignore", ".gitattributes", ".env", ".editorconfig", ".npmrc", ".bashrc", ".zshrc",
        ".profile", "makefile", "dockerfile", "readme", "license", "changelog", "notice",
    )

    private val imageExtensions = setOf(
        "jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "gif", "avif", "ico",
    )

    /**
     * What Media3's extractors read; the codec inside still depends on the phone's decoders.
     * ".ts" is left to TypeScript; transport streams still arrive here by their video/mp2t type.
     */
    val videoExtensions = setOf(
        "mp4", "m4v", "mkv", "webm", "3gp", "3g2", "mov", "m2ts", "mts", "avi", "flv", "mpg", "mpeg",
    )

    val audioExtensions = setOf(
        "mp3", "m4a", "m4b", "aac", "flac", "ogg", "oga", "opus", "wav", "amr", "awb", "mka", "3ga",
    )

    fun classify(entry: FileEntry): ViewerKind {
        if (entry.isDirectory) return ViewerKind.EXTERNAL
        val ext = entry.extension.lowercase(Locale.ROOT)
        val mime = entry.mimeType?.lowercase(Locale.ROOT)
        val media = ext in videoExtensions || ext in audioExtensions ||
            mime?.startsWith("video/") == true || mime?.startsWith("audio/") == true
        if (entry.reference.providerId == STREAM_PROVIDER_ID) return if (media) ViewerKind.MEDIA else ViewerKind.EXTERNAL
        if (entry.reference.providerId != LocalStorageProvider.PROVIDER_ID) return ViewerKind.EXTERNAL
        val lowerName = entry.name.lowercase(Locale.ROOT)
        return when {
            ext == "pdf" || mime == "application/pdf" -> ViewerKind.PDF
            ext == "apk" || mime == APK_MIME -> ViewerKind.APK
            archiveSuffixes.any { lowerName.endsWith(it) } -> ViewerKind.ARCHIVE
            media -> ViewerKind.MEDIA
            ext in textExtensions || lowerName in textFileNames || mime?.startsWith("text/") == true -> ViewerKind.TEXT
            ext in imageExtensions || mime?.startsWith("image/") == true -> ViewerKind.IMAGE
            else -> ViewerKind.EXTERNAL
        }
    }

    /** Video, as opposed to audio: decides the picture, and whether playback pauses in the background. */
    fun isVideo(entry: FileEntry): Boolean {
        val ext = entry.extension.lowercase(Locale.ROOT)
        val mime = entry.mimeType?.lowercase(Locale.ROOT)
        return when {
            ext in videoExtensions -> true
            ext in audioExtensions -> false
            else -> mime?.startsWith("video/") == true
        }
    }

    const val APK_MIME = "application/vnd.android.package-archive"
}
