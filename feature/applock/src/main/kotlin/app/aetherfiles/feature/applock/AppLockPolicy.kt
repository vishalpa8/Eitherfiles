package app.aetherfiles.feature.applock

/** One locked app's allowance: time used since it last filled up, and when a running lock ends. */
data class AppUsage(
    val usedMs: Long = 0L,
    val lockedUntilMs: Long = 0L,
    val lastUsedMs: Long = 0L,
)

/** The whole rule: 20 minutes of use, then the app stays locked for 2 hours, then 20 minutes again. */
object AppLockPolicy {
    const val USE_LIMIT_MS = 20 * 60_000L
    const val LOCK_MS = 2 * 60 * 60_000L

    /** Staying away as long as a lock would last is the break itself, so the allowance fills up again. */
    const val REFILL_AFTER_MS = LOCK_MS

    /** A longer gap between two checks (the phone slept, the service was stopped) isn't counted as use. */
    const val MAX_TICK_MS = 5_000L

    fun isLocked(usage: AppUsage, nowMs: Long): Boolean = nowMs < current(usage, nowMs).lockedUntilMs

    /** [usage] as it stands at [nowMs]: a finished lock or a long break gives the full allowance back. */
    fun current(usage: AppUsage, nowMs: Long): AppUsage = when {
        // The clock was turned back: never lock for longer than one lock lasts.
        usage.lockedUntilMs - nowMs > LOCK_MS -> usage.copy(lockedUntilMs = nowMs + LOCK_MS)
        nowMs < usage.lockedUntilMs -> usage
        usage.lockedUntilMs != 0L -> AppUsage(lastUsedMs = usage.lastUsedMs)
        usage.usedMs > 0L && nowMs - usage.lastUsedMs >= REFILL_AFTER_MS -> AppUsage(lastUsedMs = usage.lastUsedMs)
        else -> usage
    }

    /** Adds [deltaMs] of use; reaching the limit starts the lock. */
    fun use(usage: AppUsage, deltaMs: Long, nowMs: Long): AppUsage {
        val base = current(usage, nowMs)
        if (nowMs < base.lockedUntilMs) return base
        val used = base.usedMs + deltaMs.coerceIn(0L, MAX_TICK_MS)
        return if (used >= USE_LIMIT_MS) {
            AppUsage(usedMs = 0L, lockedUntilMs = nowMs + LOCK_MS, lastUsedMs = nowMs)
        } else {
            AppUsage(usedMs = used, lockedUntilMs = 0L, lastUsedMs = nowMs)
        }
    }

    fun remainingUseMs(usage: AppUsage, nowMs: Long): Long =
        (USE_LIMIT_MS - current(usage, nowMs).usedMs).coerceAtLeast(0L)

    /** "1 h 42 min", "12 min", "under a minute". */
    fun describe(ms: Long): String {
        val minutes = (ms + 59_999L) / 60_000L
        return when {
            ms < 60_000L -> "under a minute"
            minutes < 60 -> "$minutes min"
            minutes % 60 == 0L -> "${minutes / 60} h"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }
}
