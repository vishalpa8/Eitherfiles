package app.aetherfiles.feature.applock

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

/** What is on screen now, and the time each app was on screen since the last read. */
internal data class ScreenReading(val apps: ScreenApps, val credit: Map<String, Long>)

/**
 * Reads the activity log Android keeps for Usage access into a [ScreenTracker]. Each call reads what
 * was logged since the last one, plus a few seconds for events that are logged late.
 */
internal class ForegroundAppDetector(context: Context) {
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private val tracker = ScreenTracker(pausedMeansStillVisible = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
    private var readUntilMs = 0L

    val countedUntilMs: Long get() = tracker.countedUntilMs

    /**
     * Counting goes on from [countedUntilMs], where it stopped before the service was restarted; the
     * log before it is read only to know what was on screen then.
     */
    fun resumeFrom(countedUntilMs: Long, nowMs: Long) {
        val start = countedUntilMs.takeIf { it in (nowMs - MAX_RESUME_MS)..nowMs } ?: nowMs
        tracker.startAt(start)
        readUntilMs = 0L
    }

    /** Time up to [nowMs] isn't counted, for when the log can't tell whether the screen was on. */
    fun skipTo(nowMs: Long) {
        if (nowMs > tracker.countedUntilMs) tracker.startAt(nowMs)
    }

    /** Reads up to [nowMs]; no app is credited more than [maxCreditMs], the real time that passed. */
    fun read(nowMs: Long, maxCreditMs: Long): ScreenReading {
        val from = if (readUntilMs == 0L || readUntilMs > nowMs) {
            minOf(tracker.countedUntilMs, nowMs) - LOOKBACK_MS
        } else {
            readUntilMs - OVERLAP_MS
        }
        val events = runCatching { usage?.queryEvents(from, nowMs) }.getOrNull()
        if (events != null) {
            val event = UsageEvents.Event()
            while (events.getNextEvent(event)) {
                tracker.apply(ScreenEvent(event.timeStamp, event.eventType, event.packageName.orEmpty(), event.className.orEmpty()))
            }
            readUntilMs = nowMs
            tracker.advanceTo(nowMs)
        }
        return ScreenReading(tracker.apps, tracker.takeCredit(maxCreditMs))
    }

    private companion object {
        const val LOOKBACK_MS = 60 * 60_000L

        /** Time not counted for longer than this (the app was stopped for days) is let go. */
        const val MAX_RESUME_MS = 12 * 60 * 60_000L
        const val OVERLAP_MS = 3_000L
    }
}
