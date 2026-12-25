package app.aetherfiles.core.indexing

/** [path] followed by each of its ancestors, nearest first. Index paths are absolute Android paths. */
internal fun pathAndAncestors(path: String): List<String> {
    val result = mutableListOf<String>()
    var current = path.trimEnd('/')
    while (current.isNotEmpty()) {
        result += current
        current = current.substringBeforeLast('/', missingDelimiterValue = "")
    }
    return result
}

/** [path] and its ancestors up to and including [rootPath]; empty when [path] isn't inside [rootPath]. */
internal fun folderChain(path: String, rootPath: String): List<String> {
    if (path != rootPath && !path.startsWith("$rootPath/")) return emptyList()
    return pathAndAncestors(path).takeWhile { it.length >= rootPath.length }
}
