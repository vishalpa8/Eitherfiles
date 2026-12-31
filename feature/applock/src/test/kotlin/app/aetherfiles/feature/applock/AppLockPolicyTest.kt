package app.aetherfiles.feature.applock

import app.aetherfiles.feature.applock.AppLockPolicy.LOCK_MS
import app.aetherfiles.feature.applock.AppLockPolicy.USE_LIMIT_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockPolicyTest {
    private val start = 1_000_000_000L

    /** Uses the app for [ms] in half-second checks, as the service does. */
    private fun useFor(from: AppUsage, ms: Long, startMs: Long): Pair<AppUsage, Long> {
        var usage = from
        var now = startMs
        repeat((ms / 500L).toInt()) {
            now += 500L
            usage = AppLockPolicy.use(usage, 500L, now)
        }
        return usage to now
    }

    @Test
    fun twentyMinutesOfUseLocksForTwoHours() {
        val (almost, t1) = useFor(AppUsage(), USE_LIMIT_MS - 1_000L, start)
        assertFalse(AppLockPolicy.isLocked(almost, t1))
        assertEquals(1_000L, AppLockPolicy.remainingUseMs(almost, t1))

        val (locked, t2) = useFor(almost, 1_000L, t1)
        assertTrue(AppLockPolicy.isLocked(locked, t2))
        assertEquals(t2 + LOCK_MS, locked.lockedUntilMs)
    }

    @Test
    fun useDuringTheLockIsNotCountedAndTheLockDoesNotGrow() {
        val (locked, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val later = AppLockPolicy.use(locked, 500L, t + 60_000L)
        assertEquals(locked.lockedUntilMs, later.lockedUntilMs)
    }

    @Test
    fun afterTheLockTheFullTwentyMinutesComeBack() {
        val (locked, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val after = t + LOCK_MS
        assertFalse(AppLockPolicy.isLocked(locked, after))
        assertEquals(USE_LIMIT_MS, AppLockPolicy.remainingUseMs(locked, after))
    }

    @Test
    fun aTwoHourBreakRefillsThePartlyUsedAllowance() {
        val (partly, t) = useFor(AppUsage(), 15 * 60_000L, start)
        assertEquals(5 * 60_000L, AppLockPolicy.remainingUseMs(partly, t + 60 * 60_000L))
        assertEquals(USE_LIMIT_MS, AppLockPolicy.remainingUseMs(partly, t + LOCK_MS))
    }

    @Test
    fun aLongGapBetweenChecksIsNotCountedAsUse() {
        val usage = AppLockPolicy.use(AppUsage(), 10 * 60_000L, start)
        assertEquals(AppLockPolicy.MAX_TICK_MS, usage.usedMs)
    }

    @Test
    fun turningTheClockBackNeverLengthensTheLock() {
        val (locked, t) = useFor(AppUsage(), USE_LIMIT_MS, start)
        val wound = t - 24 * LOCK_MS
        assertEquals(wound + LOCK_MS, AppLockPolicy.current(locked, wound).lockedUntilMs)
    }

    @Test
    fun timesReadNaturally() {
        assertEquals("under a minute", AppLockPolicy.describe(30_000L))
        assertEquals("12 min", AppLockPolicy.describe(12 * 60_000L))
        assertEquals("2 h", AppLockPolicy.describe(LOCK_MS))
        assertEquals("1 h 42 min", AppLockPolicy.describe(102 * 60_000L))
    }
}
