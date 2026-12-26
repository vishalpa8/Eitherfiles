package app.aetherfiles.core.model

/**
 * A listing cut short at [cap] entries because the source holds more than can be shown at once.
 * Screens check for it to say so instead of presenting a partial list as complete.
 */
class CappedListing(
    private val entries: List<FileEntry>,
    val cap: Int,
) : AbstractList<FileEntry>() {
    override val size: Int get() = entries.size
    override fun get(index: Int): FileEntry = entries[index]
}
