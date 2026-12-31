package app.aetherfiles.feature.viewer

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Where each long video or audio file was left, so it opens there again. Written only when playback
 * pauses or the player closes, never while playing; the oldest entries go past [MAX_ENTRIES].
 */
class PlaybackPositions(private val prefs: SharedPreferences, private val now: () -> Long = System::currentTimeMillis) {
    constructor(context: Context) : this(context.getSharedPreferences("playback_positions", Context.MODE_PRIVATE))

    fun positionFor(key: String): Long {
        val value = prefs.getString(key, null) ?: return 0L
        return value.substringBefore(SEPARATOR).toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    }

    /** Remembers [positionMs] when worth resuming, else forgets the file (finished, or barely started). */
    fun save(key: String, positionMs: Long, durationMs: Long) {
        val worthKeeping = durationMs >= MIN_DURATION_MS && positionMs >= MIN_POSITION_MS && positionMs <= durationMs - END_MARGIN_MS
        if (!worthKeeping) {
            if (prefs.contains(key)) prefs.edit { remove(key) }
            return
        }
        val all = prefs.all
        prefs.edit {
            putString(key, "$positionMs$SEPARATOR${now()}")
            if (all.size >= MAX_ENTRIES && key !in all) {
                all.entries
                    .sortedBy { (it.value as? String)?.substringAfter(SEPARATOR, "")?.toLongOrNull() ?: 0L }
                    .take(all.size - MAX_ENTRIES + 1)
                    .forEach { remove(it.key) }
            }
        }
    }

    companion object {
        const val MAX_ENTRIES = 200
        const val MIN_DURATION_MS = 3 * 60_000L
        const val MIN_POSITION_MS = 10_000L
        const val END_MARGIN_MS = 15_000L
        private const val SEPARATOR = '|'

        /** The same file (path, size and date) resumes; a replaced file with the same name starts over. */
        fun keyOf(path: String, sizeBytes: Long, lastModifiedMs: Long): String = "$path|$sizeBytes|$lastModifiedMs"
    }
}
