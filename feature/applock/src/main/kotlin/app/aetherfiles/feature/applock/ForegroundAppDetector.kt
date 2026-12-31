package app.aetherfiles.feature.applock

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context

/**
 * The app on screen, from the activity events Android logs for Usage access. Each call reads only
 * what was logged since the last one, plus a few seconds for events that are logged late.
 */
internal class ForegroundAppDetector(context: Context) {
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private var readUntilMs = 0L
    private var current: String? = null

    fun foreground(nowMs: Long): String? {
        val from = if (readUntilMs == 0L || readUntilMs > nowMs) nowMs - LOOKBACK_MS else readUntilMs - OVERLAP_MS
        val events = runCatching { usage?.queryEvents(from, nowMs) }.getOrNull() ?: return current
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            when (event.eventType) {
                ACTIVITY_RESUMED -> current = event.packageName
                ACTIVITY_PAUSED -> if (event.packageName == current) current = null
            }
        }
        readUntilMs = nowMs
        return current
    }

    private companion object {
        // UsageEvents.Event.ACTIVITY_RESUMED / ACTIVITY_PAUSED; the same values as MOVE_TO_* before Android 10.
        const val ACTIVITY_RESUMED = 1
        const val ACTIVITY_PAUSED = 2
        const val LOOKBACK_MS = 60 * 60_000L
        const val OVERLAP_MS = 3_000L
    }
}
