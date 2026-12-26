package app.aetherfiles.core.model

/**
 * A listing cut short at [cap] entries because the source holds more than can be shown at once.
 * Screens check for it to say so instead of presenting a partial list as complete.
 */
class CappedListing(entries: List<FileEntry>, val cap: Int) : List<FileEntry> by entries
