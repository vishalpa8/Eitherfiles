package app.aetherfiles.feature.applock

/** One entry of the activity log Android keeps for Usage access. */
internal data class ScreenEvent(val timeMs: Long, val type: Int, val packageName: String, val className: String = "")

/** [foreground] is the app in front; [visible] adds apps still on screen beside it (split screen, picture-in-picture). */
internal data class ScreenApps(val foreground: String?, val visible: Set<String>)

/**
 * Follows what is on screen from the activity log and counts how long each app was visible, from the
 * timestamps in the log rather than from how often it is read: a check that runs late (the phone held
 * the service back, or it was restarted) still counts every minute, and none twice.
 *
 * Time is counted up to [countedUntilMs]. Events at or before it only update what is on screen, so
 * reading part of the log again changes nothing that was already counted.
 */
internal class ScreenTracker(private val pausedMeansStillVisible: Boolean) {
    var countedUntilMs = 0L
        private set

    private var current: String? = null

    /** Resumed activities, keyed "package/class", latest last: split screen resumes two at once. */
    private val resumed = LinkedHashMap<String, String>()

    /** Activities paused but not stopped, keyed "package/class": still drawn, as in picture-in-picture. */
    private val paused = HashMap<String, String>()

    /** Screen on and unlocked; assumed until the log says otherwise. */
    private var interactive = true
    private var keyguardShown = false

    private val credit = HashMap<String, Long>()

    val apps: ScreenApps
        get() = ScreenApps(current, paused.values.toSet() + resumed.values + listOfNotNull(current))

    /** Counting starts at [ms]; earlier events only tell what was on screen then. */
    fun startAt(ms: Long) {
        countedUntilMs = ms
    }

    fun apply(event: ScreenEvent) {
        countTo(event.timeMs)
        val key = "${event.packageName}/${event.className}"
        when (event.type) {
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
                if (pausedMeansStillVisible) paused[key] = event.packageName
            }
            ACTIVITY_STOPPED, ACTIVITY_DESTROYED -> {
                paused.remove(key)
                if (resumed.remove(key) != null && event.packageName == current) current = resumed.values.lastOrNull()
            }
            SCREEN_INTERACTIVE -> interactive = true
            SCREEN_NON_INTERACTIVE -> interactive = false
            KEYGUARD_SHOWN -> keyguardShown = true
            KEYGUARD_HIDDEN -> keyguardShown = false
            DEVICE_SHUTDOWN, DEVICE_STARTUP -> {
                current = null
                resumed.clear()
                paused.clear()
                interactive = true
                keyguardShown = false
            }
        }
    }

    /**
     * Counts up to [nowMs]. A clock turned back further than [CLOCK_BACK_SLACK_MS] moves counting back
     * with it, so it goes on from the new time instead of waiting for the clock to catch up.
     */
    fun advanceTo(nowMs: Long) {
        if (nowMs < countedUntilMs - CLOCK_BACK_SLACK_MS) countedUntilMs = nowMs else countTo(nowMs)
    }

    /** Time counted per app since the last call; each app's share is at most [maxMs]. */
    fun takeCredit(maxMs: Long = Long.MAX_VALUE): Map<String, Long> {
        val taken = credit.mapValues { (_, ms) -> ms.coerceAtMost(maxMs.coerceAtLeast(0L)) }.filterValues { it > 0L }
        credit.clear()
        return taken
    }

    private fun countTo(ms: Long) {
        if (ms <= countedUntilMs) return
        if (interactive && !keyguardShown) {
            val span = ms - countedUntilMs
            for (pkg in apps.visible) credit[pkg] = (credit[pkg] ?: 0L) + span
        }
        countedUntilMs = ms
    }

    companion object {
        // UsageEvents.Event constants; RESUMED and PAUSED share their values with MOVE_TO_* before Android 10.
        const val ACTIVITY_RESUMED = 1
        const val ACTIVITY_PAUSED = 2
        const val SCREEN_INTERACTIVE = 15
        const val SCREEN_NON_INTERACTIVE = 16
        const val KEYGUARD_SHOWN = 17
        const val KEYGUARD_HIDDEN = 18
        const val ACTIVITY_STOPPED = 23
        const val ACTIVITY_DESTROYED = 24
        const val DEVICE_SHUTDOWN = 26
        const val DEVICE_STARTUP = 27
        const val CLOCK_BACK_SLACK_MS = 10_000L
    }
}
