package app.aetherfiles.core.model

import java.util.Locale

data class BatchRenameRule(
    val find: String = "",
    val replace: String = "",
    val prefix: String = "",
    val suffix: String = "",
    val addNumbers: Boolean = false,
    val startNumber: Int = 1,
)

data class RenamePreview(
    val entry: FileEntry,
    val newName: String,
    val problem: String? = null,
) {
    val isChanged: Boolean get() = newName != entry.name
}

object BatchRenamePlanner {
    private val invalidChars = Regex("[/\\\\:*?\"<>|\\u0000]")

    /**
     * Applies [rule] to each entry's name (extension kept intact). [siblingNames] are the names
     * already present in the folder. Names are compared case-insensitively, matching shared storage.
     */
    fun plan(entries: List<FileEntry>, rule: BatchRenameRule, siblingNames: Set<String>): List<RenamePreview> {
        val width = (rule.startNumber + entries.size - 1).coerceAtLeast(1).toString().length
        val drafts = entries.mapIndexed { index, entry ->
            val (stem, ext) = split(entry)
            var newStem = if (rule.find.isNotEmpty()) stem.replace(rule.find, rule.replace, ignoreCase = true) else stem
            newStem = rule.prefix + newStem + rule.suffix
            if (rule.addNumbers) {
                newStem += " " + (rule.startNumber + index).toString().padStart(width, '0')
            }
            entry to (newStem.trim() + ext)
        }

        val batchOriginals = entries.map { it.name.key() }.toSet()
        val outsideNames = siblingNames.map { it.key() }.toSet() - batchOriginals
        val newNameCounts = drafts.groupingBy { it.second.key() }.eachCount()

        return drafts.map { (entry, name) ->
            val key = name.key()
            val problem = when {
                name == entry.name -> null
                name.isBlank() || name == "." || name == ".." -> "Name can't be empty"
                invalidChars.containsMatchIn(name) -> "Contains characters that aren't allowed"
                (newNameCounts[key] ?: 0) > 1 -> "Same name as another file"
                key in outsideNames -> "Already exists in this folder"
                key in batchOriginals && key != entry.name.key() -> "Clashes with another selected file"
                else -> null
            }
            RenamePreview(entry, name, problem)
        }
    }

    private fun split(entry: FileEntry): Pair<String, String> {
        val name = entry.name
        val dot = name.lastIndexOf('.')
        return if (!entry.isDirectory && dot > 0) name.substring(0, dot) to name.substring(dot) else name to ""
    }

    private fun String.key() = lowercase(Locale.ROOT)
}
