package app.aetherfiles.feature.applock

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build

/** [foreground] is the app in front; [visible] adds apps still on screen beside it (split screen, picture-in-picture). */
internal data class ScreenApps(val foreground: String?, val visible: Set<String>)

/**
 * The apps on screen, from the activity events Android logs for Usage access. Each call reads only
 * what was logged since the last one, plus a few seconds for events that are logged late.
 */
internal class ForegroundAppDetector(context: Context) {
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private var readUntilMs = 0L
    private var current: String? = null

    /** Resumed activities, keyed "package/class", latest last: split screen resumes two at once. */
    private val resumed = LinkedHashMap<String, String>()

    /** Activities paused but not stopped, keyed "package/class": still drawn, as in picture-in-picture. */
    private val paused = HashMap<String, String>()

    fun read(nowMs: Long): ScreenApps {
        val from = if (readUntilMs == 0L || readUntilMs > nowMs) nowMs - LOOKBACK_MS else readUntilMs - OVERLAP_MS
        val events = runCatching { usage?.queryEvents(from, nowMs) }.getOrNull()
        if (events != null) {
            val event = UsageEvents.Event()
            while (events.getNextEvent(event)) {
                val key = "${event.packageName}/${event.className}"
                when (event.eventType) {
                    ACTIVITY_RESUMED -> {
                        resumed.remove(key)
                        resumed[key] = event.packageName
                        current = event.packageName
                        paused.remove(key)
                    }
                    ACTIVITY_PAUSED -> {
                        resumed.remove(key)
                        if (event.packageName == current) current = resumed.values.lastOrNull()
                        // Before Android 10 there is no "stopped" event, and this one means the activity left.
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) paused[key] = event.packageName
                    }
                    ACTIVITY_STOPPED, ACTIVITY_DESTROYED -> {
                        paused.remove(key)
                        if (resumed.remove(key) != null && event.packageName == current) current = resumed.values.lastOrNull()
                    }
                    DEVICE_SHUTDOWN, DEVICE_STARTUP -> {
                        current = null
                        resumed.clear()
                        paused.clear()
                    }
                }
            }
            readUntilMs = nowMs
        }
        return ScreenApps(current, paused.values.toSet() + resumed.values + listOfNotNull(current))
    }

    private companion object {
        // UsageEvents.Event constants; RESUMED and PAUSED share their values with MOVE_TO_* before Android 10.
        const val ACTIVITY_RESUMED = 1
        const val ACTIVITY_PAUSED = 2
        const val ACTIVITY_STOPPED = 23
        const val ACTIVITY_DESTROYED = 24
        const val DEVICE_SHUTDOWN = 26
        const val DEVICE_STARTUP = 27
        const val LOOKBACK_MS = 60 * 60_000L
        const val OVERLAP_MS = 3_000L
    }
}
