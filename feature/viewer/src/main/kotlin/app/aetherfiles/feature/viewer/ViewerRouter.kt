package app.aetherfiles.feature.viewer

import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import java.util.Locale

enum class ViewerKind {
    PDF,
    ARCHIVE,
    TEXT,
    IMAGE,
    EXTERNAL,
}

object ViewerRouter {
    private val archiveSuffixes = listOf(
        ".tar.gz", ".tar.bz2", ".tar.xz", ".tar.zst",
        ".tgz", ".tbz2", ".tbz", ".txz", ".tzst",
        ".zip", ".jar", ".7z", ".tar", ".gz", ".bz2", ".xz", ".zst",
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

    fun classify(entry: FileEntry): ViewerKind {
        if (entry.isDirectory) return ViewerKind.EXTERNAL
        if (entry.reference.providerId != LocalStorageProvider.PROVIDER_ID) return ViewerKind.EXTERNAL
        val lowerName = entry.name.lowercase(Locale.ROOT)
        val ext = entry.extension.lowercase(Locale.ROOT)
        val mime = entry.mimeType?.lowercase(Locale.ROOT)
        return when {
            ext == "pdf" || mime == "application/pdf" -> ViewerKind.PDF
            archiveSuffixes.any { lowerName.endsWith(it) } -> ViewerKind.ARCHIVE
            ext in textExtensions || lowerName in textFileNames || mime?.startsWith("text/") == true -> ViewerKind.TEXT
            ext in imageExtensions || mime?.startsWith("image/") == true -> ViewerKind.IMAGE
            else -> ViewerKind.EXTERNAL
        }
    }
}
