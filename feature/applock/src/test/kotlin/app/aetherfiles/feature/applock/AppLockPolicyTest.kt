package app.aetherfiles.feature.applock

import app.aetherfiles.feature.applock.AppLockPolicy.LOCK_MS
import app.aetherfiles.feature.applock.AppLockPolicy.USE_LIMIT_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AppLockPolicyTest {
    private val utc = ZoneId.of("UTC")
    private val days = Days { utc }

    /** 2026-06-10 12:00 UTC. */
    private val start = at(2026, 6, 10, 12, 0)

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, zone: ZoneId = utc): Long =
        LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private fun use(u: AppUsage, ms: Long, now: Long, rule: AppRule = AppRule()) = AppLockPolicy.use(u, ms, now, rule, days)

    private fun current(u: AppUsage, now: Long, rule: AppRule = AppRule()) = AppLockPolicy.current(u, now, rule, days)

    private fun locked(u: AppUsage, now: Long, rule: AppRule = AppRule()) = AppLockPolicy.isLocked(u, now, rule, days)

    private fun remaining(u: AppUsage, now: Long, rule: AppRule = AppRule()) = AppLockPolicy.remainingUseMs(u, now, rule, days)

    /** Uses the app for [ms] in one-second credits, as the service reads them while the app is open. */
    private fun useFor(from: AppUsage, ms: Long, startMs: Long, rule: AppRule = AppRule()): Pair<AppUsage, Long> {
        var usage = from
        var now = startMs
        repeat((ms / 1_000L).toInt()) {
            now += 1_000L
            usage = use(usage, 1_000L, now, rule)
        }
        return usage to now
    }

    // Happy path

    @Test
    fun twentyMinutesOfUseLocksForTwoHours() {
        val (almost, t1) = useFor(AppUsage(), USE_LIMIT_MS - 1_000L, start)
        assertFalse(locked(almost, t1))
        assertEquals(1_000L, remaining(almost, t1))

        val (lock, t2) = useFor(almost, 1_000L, t1)
        assertTrue(locked(lock, t2))
        assertEquals(t2 + LOCK_MS, lock.lockedUntilMs)
        assertFalse(lock.dailyLock)
    }

    @Test
    fun afterTheLockTheFullAllowanceComesBackAndTodaysTotalStays() {
        val (lock, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val after = t + LOCK_MS
        assertFalse(locked(lock, after))
        assertEquals(USE_LIMIT_MS, remaining(lock, after))
        assertEquals(USE_LIMIT_MS, AppLockPolicy.todayMs(current(lock, after), after, days))
    }

    @Test
    fun aBreakAsLongAsTheLockRefillsThePartlyUsedAllowance() {
        val (partly, t) = useFor(AppUsage(), 15 * 60_000L, start)
        assertEquals(5 * 60_000L, remaining(partly, t + 60 * 60_000L))
        assertEquals(USE_LIMIT_MS, remaining(partly, t + LOCK_MS))
    }

    @Test
    fun aCustomRuleUsesItsOwnLimitAndLockLength() {
        val rule = AppRule(useLimitMs = 5 * 60_000L, lockMs = 30 * 60_000L)
        val (lock, t) = useFor(AppUsage(), 5 * 60_000L, start, rule)
        assertTrue(locked(lock, t, rule))
        assertEquals(t + 30 * 60_000L, lock.lockedUntilMs)
        assertFalse(locked(lock, t + 30 * 60_000L, rule))
    }

    // Counting from the activity log: credit arrives in any size

    @Test
    fun aLateReadCountsAllTheTimeAtOnce() {
        // The service was held back for 25 minutes; the log still shows 25 minutes on screen.
        val after = use(AppUsage(), 25 * 60_000L, start)
        assertTrue(locked(after, start))
        assertEquals(start + LOCK_MS, after.lockedUntilMs)
    }

    @Test
    fun noCreditChangesNothingAndDoesNotDelayTheRefill() {
        val (partly, t) = useFor(AppUsage(), 10 * 60_000L, start)
        assertEquals(partly, use(partly, 0L, t + 60_000L))
        assertEquals(partly, use(partly, -5_000L, t + 60_000L))
        // The break is measured from the last real use, so zero credits must not have moved it.
        assertEquals(USE_LIMIT_MS, remaining(use(partly, 0L, t + 60_000L), t + LOCK_MS))
    }

    @Test
    fun useDuringTheLockIsNotCountedAndTheLockDoesNotGrow() {
        val (lock, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val later = use(lock, 60_000L, t + 60_000L)
        assertEquals(lock.lockedUntilMs, later.lockedUntilMs)
        assertEquals(lock.todayMs, later.todayMs)
    }

    @Test
    fun exactlyReachingTheLimitLocks() {
        assertTrue(locked(use(AppUsage(), USE_LIMIT_MS, start), start))
        assertFalse(locked(use(AppUsage(), USE_LIMIT_MS - 1, start), start))
    }

    // Daily limit

    @Test
    fun theDailyLimitLocksUntilMidnight() {
        val rule = AppRule(useLimitMs = 60 * 60_000L, lockMs = 30 * 60_000L, dailyLimitMs = 30 * 60_000L)
        val after = use(AppUsage(), 30 * 60_000L, start, rule)
        assertTrue(after.dailyLock)
        assertEquals(at(2026, 6, 11, 0, 0), after.lockedUntilMs)
        assertTrue(locked(after, at(2026, 6, 10, 23, 59), rule))
        assertEquals(0L, remaining(after, start, rule))
    }

    @Test
    fun aNewDayEndsTheDailyLockAndStartsTheCountOver() {
        val rule = AppRule(dailyLimitMs = 30 * 60_000L)
        var u = AppUsage()
        var t = start
        // Two sessions of 15 minutes, with a full break between them.
        u = use(u, 15 * 60_000L, t, rule)
        t += LOCK_MS
        u = use(u, 15 * 60_000L, t, rule)
        assertTrue(u.dailyLock)
        val midnight = at(2026, 6, 11, 0, 0)
        assertFalse(locked(u, midnight, rule))
        val fresh = current(u, midnight, rule)
        assertEquals(0L, fresh.todayMs)
        assertEquals(20 * 60_000L, remaining(u, midnight, rule))
    }

    @Test
    fun theSessionLimitStillAppliesUnderTheDailyLimit() {
        val rule = AppRule(useLimitMs = 10 * 60_000L, lockMs = 60 * 60_000L, dailyLimitMs = 2 * 60 * 60_000L)
        val after = use(AppUsage(), 10 * 60_000L, start, rule)
        assertFalse(after.dailyLock)
        assertEquals(start + 60 * 60_000L, after.lockedUntilMs)
    }

    @Test
    fun remainingIsWhicheverLimitComesFirst() {
        val rule = AppRule(useLimitMs = 20 * 60_000L, lockMs = LOCK_MS, dailyLimitMs = 30 * 60_000L)
        var u = use(AppUsage(), 15 * 60_000L, start, rule)
        assertEquals(5 * 60_000L, remaining(u, start, rule))
        // After a break the session is full again, but only 15 minutes of the day are left.
        u = current(u, start + LOCK_MS, rule)
        assertEquals(15 * 60_000L, remaining(u, start + LOCK_MS, rule))
    }

    @Test
    fun loweringTheDailyLimitBelowTodaysUseLocksAtOnce() {
        val u = use(AppUsage(), 40 * 60_000L, start, AppRule(useLimitMs = 60 * 60_000L))
        val tighter = AppRule(useLimitMs = 60 * 60_000L, dailyLimitMs = 30 * 60_000L)
        assertTrue(locked(u, start + 1_000L, tighter))
        assertTrue(current(u, start + 1_000L, tighter).dailyLock)
    }

    @Test
    fun useSpanningMidnightCountsForTheNewDay() {
        val beforeMidnight = use(AppUsage(), 10 * 60_000L, at(2026, 6, 10, 23, 50))
        val afterMidnight = use(beforeMidnight, 5 * 60_000L, at(2026, 6, 11, 0, 5))
        assertEquals(5 * 60_000L, afterMidnight.todayMs)
        assertEquals(15 * 60_000L, afterMidnight.usedMs)
    }

    // Clock and calendar tricks

    @Test
    fun turningTheClockBackNeverLengthensTheLock() {
        val (lock, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val wound = t - 24 * LOCK_MS
        assertEquals(wound + LOCK_MS, current(lock, wound).lockedUntilMs)
    }

    @Test
    fun turningTheClockBackToYesterdayDoesNotHandOutAFreshDay() {
        val rule = AppRule(useLimitMs = 60 * 60_000L, dailyLimitMs = 30 * 60_000L)
        val u = use(AppUsage(), 20 * 60_000L, start, rule)
        val yesterday = start - 24 * 60 * 60_000L
        assertEquals(20 * 60_000L, current(u, yesterday, rule).todayMs)
        assertEquals(10 * 60_000L, remaining(u, yesterday, rule))
    }

    @Test
    fun aDailyLockIsCutToTheNextMidnightWhenTheClockGoesBack() {
        val rule = AppRule(dailyLimitMs = 30 * 60_000L, useLimitMs = 60 * 60_000L)
        val u = use(AppUsage(), 30 * 60_000L, start, rule)
        val yesterdayNoon = at(2026, 6, 9, 12, 0)
        assertEquals(at(2026, 6, 10, 0, 0), current(u, yesterdayNoon, rule).lockedUntilMs)
    }

    @Test
    fun aShorterLockLengthShortensARunningLock() {
        val (lock, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val shorter = AppRule(lockMs = 30 * 60_000L)
        assertEquals(t + 30 * 60_000L, current(lock, t, shorter).lockedUntilMs)
    }

    @Test
    fun aLowerSessionLimitLocksOnTheNextUse() {
        val u = use(AppUsage(), 10 * 60_000L, start)
        val tighter = AppRule(useLimitMs = 5 * 60_000L)
        assertEquals(0L, remaining(u, start, tighter))
        assertTrue(locked(use(u, 1_000L, start + 1_000L, tighter), start + 1_000L, tighter))
    }

    @Test
    fun midnightFollowsDaylightSavingChanges() {
        val newYork = ZoneId.of("America/New_York")
        val ny = Days { newYork }
        // 8 March 2026 has 23 hours there; 1 November has 25.
        val spring = at(2026, 3, 8, 12, 0, newYork)
        assertEquals(at(2026, 3, 9, 0, 0, newYork), ny.nextMidnight(spring))
        assertEquals(23 * 60 * 60_000L, ny.nextMidnight(spring) - at(2026, 3, 8, 0, 0, newYork))
        val autumn = at(2026, 11, 1, 12, 0, newYork)
        assertEquals(25 * 60 * 60_000L, ny.nextMidnight(autumn) - at(2026, 11, 1, 0, 0, newYork))
    }

    @Test
    fun movingToAZoneAlreadyInTomorrowStartsANewDay() {
        var zone = utc
        val travelling = Days { zone }
        val u = AppLockPolicy.use(AppUsage(), 10 * 60_000L, at(2026, 6, 10, 20, 0), AppRule(), travelling)
        zone = ZoneId.of("Pacific/Kiritimati")
        assertEquals(0L, AppLockPolicy.todayMs(u, at(2026, 6, 10, 20, 1), travelling))
    }

    // Rules

    @Test
    fun looserRulesAreRecognised() {
        val base = AppRule(useLimitMs = 20 * 60_000L, lockMs = LOCK_MS, dailyLimitMs = 60 * 60_000L)
        assertTrue(base.copy(useLimitMs = 30 * 60_000L).isLooserThan(base))
        assertTrue(base.copy(lockMs = 60 * 60_000L).isLooserThan(base))
        assertTrue(base.copy(dailyLimitMs = 0L).isLooserThan(base))
        assertTrue(base.copy(dailyLimitMs = 2 * 60 * 60_000L).isLooserThan(base))
        assertFalse(base.copy(useLimitMs = 10 * 60_000L).isLooserThan(base))
        assertFalse(base.copy(lockMs = 4 * LOCK_MS / 2).isLooserThan(base))
        assertFalse(base.copy(dailyLimitMs = 30 * 60_000L).isLooserThan(base))
        assertFalse(base.isLooserThan(base))
        // Adding a daily limit where there was none only tightens.
        assertFalse(AppRule(dailyLimitMs = 60 * 60_000L).isLooserThan(AppRule()))
        // Tighter in one way but looser in another still counts as looser.
        assertTrue(base.copy(useLimitMs = 10 * 60_000L, lockMs = 30 * 60_000L).isLooserThan(base))
    }

    @Test
    fun onlyOfferedValuesMakeAValidRule() {
        assertTrue(AppRule().isValid())
        assertFalse(AppRule(useLimitMs = 0L).isValid())
        assertFalse(AppRule(useLimitMs = 7 * 60_000L).isValid())
        assertFalse(AppRule(lockMs = -1L).isValid())
        assertFalse(AppRule(dailyLimitMs = Long.MAX_VALUE).isValid())
    }

    @Test
    fun timesReadNaturally() {
        assertEquals("under a minute", AppLockPolicy.describe(30_000L))
        assertEquals("under a minute", AppLockPolicy.describe(0L))
        assertEquals("1 min", AppLockPolicy.describe(60_000L))
        assertEquals("12 min", AppLockPolicy.describe(12 * 60_000L))
        assertEquals("2 h", AppLockPolicy.describe(LOCK_MS))
        assertEquals("1 h 42 min", AppLockPolicy.describe(102 * 60_000L))
    }
}
