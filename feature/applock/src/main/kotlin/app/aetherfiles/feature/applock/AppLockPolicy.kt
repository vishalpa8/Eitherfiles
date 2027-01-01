package app.aetherfiles.feature.applock

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** How one chosen app is limited: [useLimitMs] of use, then locked for [lockMs]; at most [dailyLimitMs] a day (0 for no daily limit). */
data class AppRule(
    val useLimitMs: Long = AppLockPolicy.USE_LIMIT_MS,
    val lockMs: Long = AppLockPolicy.LOCK_MS,
    val dailyLimitMs: Long = 0L,
) {
    /** Whether this rule allows more use than [before] does in any way. */
    fun isLooserThan(before: AppRule): Boolean =
        useLimitMs > before.useLimitMs || lockMs < before.lockMs || raisesDailyLimit(before)

    /** Whether this rule allows more use a day than [before]: no daily limit any more, or a higher one. */
    fun raisesDailyLimit(before: AppRule): Boolean =
        before.dailyLimitMs > 0L && (dailyLimitMs == 0L || dailyLimitMs > before.dailyLimitMs)

    fun isValid(): Boolean = useLimitMs in AppLockPolicy.USE_LIMITS && lockMs in AppLockPolicy.LOCK_LENGTHS &&
        dailyLimitMs in AppLockPolicy.DAILY_LIMITS
}

/**
 * One chosen app's allowance: time used since it last filled up, when a running lock ends, and the
 * time used on calendar day [day] (days since 1970 in the phone's time zone). [dailyLock] marks a lock
 * that lasts until midnight because the daily limit was reached.
 */
data class AppUsage(
    val usedMs: Long = 0L,
    val lockedUntilMs: Long = 0L,
    val lastUsedMs: Long = 0L,
    val todayMs: Long = 0L,
    val day: Long = 0L,
    val dailyLock: Boolean = false,
)

/** Calendar days in a time zone; a parameter so tests can pin the zone. */
class Days(private val zone: () -> ZoneId = { ZoneId.systemDefault() }) {
    fun of(ms: Long): Long = Instant.ofEpochMilli(ms).atZone(zone()).toLocalDate().toEpochDay()

    /** The first moment of the day after the one [ms] falls on, including across a daylight saving change. */
    fun nextMidnight(ms: Long): Long {
        val zone = zone()
        val tomorrow = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().plusDays(1)
        return tomorrow.atStartOfDay(zone).toInstant().toEpochMilli()
    }

    fun dateOf(day: Long): LocalDate = LocalDate.ofEpochDay(day)
}

/** The rule: [AppRule.useLimitMs] of use, then locked for [AppRule.lockMs], then the full allowance again. */
object AppLockPolicy {
    const val USE_LIMIT_MS = 20 * 60_000L
    const val LOCK_MS = 2 * 60 * 60_000L

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE

    /** The choices offered for each part of a rule. */
    val USE_LIMITS = listOf(5, 10, 15, 20, 30, 45, 60).map { it * MINUTE }
    val LOCK_LENGTHS = listOf(30 * MINUTE, HOUR, 2 * HOUR, 3 * HOUR, 4 * HOUR, 6 * HOUR, 8 * HOUR)
    val DAILY_LIMITS = listOf(0L, 30 * MINUTE, 45 * MINUTE, HOUR, 90 * MINUTE, 2 * HOUR, 3 * HOUR)

    fun isLocked(usage: AppUsage, nowMs: Long, rule: AppRule = AppRule(), days: Days = Days()): Boolean =
        nowMs < current(usage, nowMs, rule, days).lockedUntilMs

    /**
     * A round runs from its first minute of use until the lock that ends it is over, or until a break
     * as long as the lock. Meanwhile its limits and its place on the list stay as they are, so they
     * can't be loosened once the time is being spent.
     */
    fun roundRunning(usage: AppUsage, nowMs: Long, rule: AppRule = AppRule(), days: Days = Days()): Boolean {
        val u = current(usage, nowMs, rule, days)
        return nowMs < u.lockedUntilMs || u.usedMs > 0L
    }

    /** Today's use counts against the daily limit until midnight, so the limit can only be lowered meanwhile. */
    fun dailyRunning(usage: AppUsage, nowMs: Long, rule: AppRule = AppRule(), days: Days = Days()): Boolean =
        rule.dailyLimitMs > 0L && todayMs(current(usage, nowMs, rule, days), nowMs, days) > 0L

    /**
     * [usage] as it stands at [nowMs]: a finished lock or a break as long as a lock gives the allowance
     * back, a new day starts the daily count over, and a daily limit lowered below today's use locks.
     */
    fun current(usage: AppUsage, nowMs: Long, rule: AppRule = AppRule(), days: Days = Days()): AppUsage {
        var u = usage
        val today = days.of(nowMs)
        if (u.day != today) {
            // Only a later day starts over; a clock turned back to yesterday doesn't hand out a fresh day.
            u = if (today > u.day) u.copy(todayMs = 0L, day = today) else u.copy(day = today)
        }
        // The clock was turned back: never lock for longer than the lock can last from now.
        val longest = if (u.dailyLock) days.nextMidnight(nowMs) - nowMs else rule.lockMs
        if (u.lockedUntilMs - nowMs > longest) u = u.copy(lockedUntilMs = nowMs + longest)
        return when {
            nowMs < u.lockedUntilMs -> u
            u.lockedUntilMs != 0L -> AppUsage(lastUsedMs = u.lastUsedMs, todayMs = u.todayMs, day = u.day).lockedIfOverDaily(nowMs, rule, days)
            u.usedMs > 0L && nowMs - u.lastUsedMs >= rule.lockMs -> u.copy(usedMs = 0L).lockedIfOverDaily(nowMs, rule, days)
            else -> u.lockedIfOverDaily(nowMs, rule, days)
        }
    }

    private fun AppUsage.lockedIfOverDaily(nowMs: Long, rule: AppRule, days: Days): AppUsage =
        if (rule.dailyLimitMs > 0L && todayMs >= rule.dailyLimitMs) {
            copy(usedMs = 0L, lockedUntilMs = days.nextMidnight(nowMs), dailyLock = true)
        } else {
            this
        }

    /** Adds [creditMs] of use; reaching either limit starts the lock. */
    fun use(usage: AppUsage, creditMs: Long, nowMs: Long, rule: AppRule = AppRule(), days: Days = Days()): AppUsage {
        val base = current(usage, nowMs, rule, days)
        if (nowMs < base.lockedUntilMs || creditMs <= 0L) return base
        val used = base.usedMs + creditMs
        val today = base.todayMs + creditMs
        return when {
            rule.dailyLimitMs > 0L && today >= rule.dailyLimitMs ->
                base.copy(usedMs = 0L, todayMs = today, lastUsedMs = nowMs, lockedUntilMs = days.nextMidnight(nowMs), dailyLock = true)
            used >= rule.useLimitMs ->
                base.copy(usedMs = 0L, todayMs = today, lastUsedMs = nowMs, lockedUntilMs = nowMs + rule.lockMs, dailyLock = false)
            else -> base.copy(usedMs = used, todayMs = today, lastUsedMs = nowMs, lockedUntilMs = 0L, dailyLock = false)
        }
    }

    /** Use left before the next lock, whichever limit comes first. */
    fun remainingUseMs(usage: AppUsage, nowMs: Long, rule: AppRule = AppRule(), days: Days = Days()): Long {
        val u = current(usage, nowMs, rule, days)
        if (nowMs < u.lockedUntilMs) return 0L
        val session = rule.useLimitMs - u.usedMs
        val daily = if (rule.dailyLimitMs > 0L) rule.dailyLimitMs - u.todayMs else Long.MAX_VALUE
        return minOf(session, daily).coerceAtLeast(0L)
    }

    /** Time used on the current calendar day. */
    fun todayMs(usage: AppUsage, nowMs: Long, days: Days = Days()): Long =
        if (usage.day == days.of(nowMs)) usage.todayMs else 0L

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
