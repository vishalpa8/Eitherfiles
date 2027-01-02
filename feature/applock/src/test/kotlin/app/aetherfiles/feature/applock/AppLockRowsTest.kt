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
    fun limitsOpenBetweenRoundsAndOtherwiseSayWhen() {
        val free = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(0L, 0L, now - 3 * 60 * min, 20 * min, today)))
        assertNull(AppLockRows.limitsBlocked("Instagram", "insta", free, now, days))
        assertNull(AppLockRows.limitsBlocked("Instagram", "insta", AppLockState(), now, days))

        // 5 of 20 minutes used, the last of them 30 minutes ago: the round ends after 15 more minutes and the lock, or a 2 h break.
        val midRound = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(5 * min, 0L, now - 30 * min, 5 * min, today)))
        assertEquals(
            "Instagram is in the middle of a round. Its limits can change when the round ends: " +
                "after 15 min more use and the lock, or after 1 h 30 min without using it",
            AppLockRows.limitsBlocked("Instagram", "insta", midRound, now, days),
        )
        assertNull(AppLockRows.limitsBlocked("Instagram", "insta", midRound, now + 90 * min, days))
        val row = AppLockRows.row(insta, midRound, now, ready = true, days)
        assertTrue(row.roundRunning)
        assertFalse(row.locked)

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
        assertEquals(
            "Instagram reached today's limit. Its limits can change when it opens in 6 h",
            AppLockRows.limitsBlocked("Instagram", "insta", daily, now, days),
        )
    }

    @Test
    fun limitsSavedMidRoundSayWhenTheyStartAndShowAsWaiting() {
        val midRound = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(5 * min, 0L, now - 30 * min, 5 * min, today)))
        assertEquals(
            "Saved. The new limits for Instagram start when the round ends: after 15 min more use and the lock, or after 1 h 30 min without using it",
            AppLockRows.limitsStart("Instagram", "insta", midRound, now, days),
        )
        // Only today's daily limit holds it: it starts after midnight.
        val usedToday = AppLockState(
            selected = setOf("insta"),
            usage = mapOf("insta" to AppUsage(0L, 0L, now - 3 * 60 * min, 20 * min, today)),
            rules = mapOf("insta" to AppRule(dailyLimitMs = 60 * min)),
        )
        assertEquals("Saved. The new limits for Instagram start after midnight", AppLockRows.limitsStart("Instagram", "insta", usedToday, now, days))

        val change = PendingChange(PendingChange.Kind.AFTER_ROUND, "insta", AppRule(useLimitMs = 60 * min), 0L, 0L, 1)
        val row = AppLockRows.describe(change, mapOf("insta" to "Instagram"), Moment(now, 0L, 1))
        assertEquals("New limits for Instagram", row.title)
        assertEquals("When this round ends · 1 h, then locked 2 h", row.detail)
    }

    @Test
    fun removalSaysWhenTheAppCanLeaveTheList() {
        val midRound = AppLockState(selected = setOf("insta"), usage = mapOf("insta" to AppUsage(5 * min, 0L, now - 30 * min, 5 * min, today)))
        assertTrue(AppLockRows.removalBlocked("Instagram", "insta", midRound, now, days)!!.startsWith("Instagram is in the middle of a round. It can be removed when"))

        // Round over, but today's minutes count against the daily limit until midnight.
        val usedToday = AppLockState(
            selected = setOf("insta"),
            usage = mapOf("insta" to AppUsage(0L, 0L, now - 3 * 60 * min, 20 * min, today)),
            rules = mapOf("insta" to AppRule(dailyLimitMs = 60 * min)),
        )
        assertEquals(
            "Instagram was used today against its daily limit, so it stays limited until midnight",
            AppLockRows.removalBlocked("Instagram", "insta", usedToday, now, days),
        )
        assertTrue(AppLockRows.row(insta, usedToday, now, ready = true, days).dailyRunning)
        assertNull(AppLockRows.removalBlocked("Instagram", "insta", usedToday, days.nextMidnight(now), days))
        // Without a daily limit it can go as soon as the round is over.
        assertNull(AppLockRows.removalBlocked("Instagram", "insta", usedToday.copy(rules = emptyMap()), now, days))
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
