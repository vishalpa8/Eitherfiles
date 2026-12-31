package app.aetherfiles.feature.applock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class AppLockRowsTest {
    private val utc = ZoneId.of("UTC")
    private val days = Days { utc }
    private val now = LocalDateTime.of(2026, 6, 10, 18, 0).atZone(utc).toInstant().toEpochMilli()
    private val today = days.of(now)
    private val min = 60_000L
    private val insta = InstalledApp("insta", "Instagram", null)

    @Test
    fun anAppNotChosenHasNoStatus() {
        val row = AppLockRows.row(insta, AppLockState(), now, ready = true, days)
        assertFalse(row.selected)
        assertNull(row.status)
        assertEquals(0L, row.todayMs)
    }

    @Test
    fun aChosenAppShowsTimeLeftTodaysUseAndItsRule() {
        val s = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(5 * min, 0L, now, 34 * min, today)))
        val row = AppLockRows.row(insta, s, now, ready = true, days)
        assertEquals("15 min of use left · 34 min today\n20 min, then locked 2 h", row.status)
        assertEquals(34 * min, row.todayMs)
    }

    @Test
    fun yesterdaysUseIsNotShownAsToday() {
        val s = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(0L, 0L, now - 86_400_000L, 50 * min, today - 1)))
        assertEquals(0L, AppLockRows.row(insta, s, now, ready = true, days).todayMs)
    }

    @Test
    fun lockedRowsSayWhenTheyOpenAndWhy() {
        val session = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(0L, now + 90 * min, now, 20 * min, today)))
        val row = AppLockRows.row(insta, session, now, ready = true, days)
        assertTrue(row.locked)
        assertTrue(row.status!!.startsWith("Locked · opens in 1 h 30 min"))

        val rule = AppRule(dailyLimitMs = 60 * min)
        val midnight = days.nextMidnight(now)
        val daily = AppLockState(
            selected = setOf("insta"),
            usage = mapOf("insta" to AppUsage(0L, midnight, now, 60 * min, today, dailyLock = true)),
            rules = mapOf("insta" to rule),
        )
        val dailyRow = AppLockRows.row(insta, daily, now, ready = true, days)
        assertEquals("Today's limit reached · opens in 6 h\n20 min, then locked 2 h · 1 h a day", dailyRow.status)
    }

    @Test
    fun limitsOpenUnlessTheAppIsLockedAndThenSayWhen() {
        val free = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(5 * min, 0L, now, 5 * min, today)))
        assertNull(AppLockRows.limitsBlocked("Instagram", "insta", free, now, days))
        assertNull(AppLockRows.limitsBlocked("Instagram", "insta", AppLockState(), now, days))

        val locked = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(0L, now + 90 * min, now, 20 * min, today)))
        assertEquals(
            "Instagram is locked. Its limits can change when it opens in 1 h 30 min",
            AppLockRows.limitsBlocked("Instagram", "insta", locked, now, days),
        )
        assertNull(AppLockRows.limitsBlocked("Instagram", "insta", locked, now + 90 * min, days))

        val midnight = days.nextMidnight(now)
        val daily = AppLockState(
            selected = setOf("insta"),
            usage = mapOf("insta" to AppUsage(0L, midnight, now, 60 * min, today, dailyLock = true)),
            rules = mapOf("insta" to AppRule(dailyLimitMs = 60 * min)),
        )
        assertTrue(AppLockRows.limitsBlocked("Instagram", "insta", daily, now, days)!!.endsWith("opens in 6 h"))
    }

    @Test
    fun beforeSetupIsDoneTheRowSaysSo() {
        val s = AppLockState(selected = setOf("insta"))
        assertTrue(AppLockRows.row(insta, s, now, ready = false, days).status!!.startsWith("Not active yet"))
    }

    @Test
    fun waitingChangesSayWhatAndWhen() {
        val moment = Moment(now, 10_000_000L, 1)
        val labels = mapOf("insta" to "Instagram")
        val remove = PendingChange(PendingChange.Kind.REMOVE_APP, "insta", null, now - 18 * min, moment.elapsedMs - 18 * min, 1)
        assertEquals(WaitingRow(remove, "Stop limiting Instagram", "In 42 min"), AppLockRows.describe(remove, labels, moment))

        val done = remove.copy(requestedElapsedMs = moment.elapsedMs - 2 * AppLockChanges.STRICT_DELAY_MS)
        assertEquals("When its lock ends", AppLockRows.describe(done, labels, moment).detail)

        val rule = PendingChange(PendingChange.Kind.LOOSEN_RULE, "gone.app", AppRule(useLimitMs = 45 * min), now, moment.elapsedMs, 1)
        val described = AppLockRows.describe(rule, labels, moment)
        assertEquals("New limits for gone.app", described.title)
        assertEquals("In 1 h · 45 min, then locked 2 h", described.detail)

        val off = PendingChange(PendingChange.Kind.STRICT_OFF, "", null, now, moment.elapsedMs - AppLockChanges.STRICT_DELAY_MS, 1)
        assertEquals(WaitingRow(off, "Turn off strict mode", "Now"), AppLockRows.describe(off, labels, moment))
    }
}
