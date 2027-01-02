package app.aetherfiles.feature.applock

import app.aetherfiles.feature.applock.AppLockChanges.STRICT_DELAY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class AppLockChangesTest {
    private val days = Days { ZoneId.of("UTC") }
    private val wall = 1_800_000_000_000L
    private val boot = 7
    private val start = Moment(wall, elapsedMs = 50_000_000L, boot = boot)
    private val min = 60_000L

    /** [ms] later on both clocks, as time really passes. */
    private fun Moment.plus(ms: Long) = copy(wallMs = wallMs + ms, elapsedMs = elapsedMs + ms)

    private fun chosen(vararg pkgs: String, strict: Boolean = false) = AppLockState(selected = pkgs.toSet(), strict = strict)

    private fun lockedNow(s: AppLockState, pkg: String) =
        s.copy(usage = s.usage + (pkg to AppUsage(lockedUntilMs = wall + 30 * min, lastUsedMs = wall)))

    private fun setRule(s: AppLockState, pkg: String, rule: AppRule, at: Moment) = AppLockChanges.setRule(s, pkg, rule, at, days)

    // Limits during a lock

    @Test
    fun limitsAskedForDuringALockStartWhenItEnds() {
        val s = lockedNow(chosen("insta"), "insta")
        // A shorter lock would cut the running one short, so it is kept and starts once the lock is over.
        val (queued, result) = setRule(s, "insta", AppRule(lockMs = 30 * min), start)
        assertEquals(ChangeResult.QUEUED, result)
        assertEquals(AppRule(), queued.ruleOf("insta"))
        assertEquals(PendingChange.Kind.AFTER_ROUND, queued.pendingFor("insta")?.kind)
        assertEquals(AppRule(), AppLockChanges.applyDue(queued, start.plus(30 * min - 1), days).ruleOf("insta"))
        val after = AppLockChanges.applyDue(queued, start.plus(30 * min), days)
        assertEquals(30 * min, after.ruleOf("insta").lockMs)
        assertNull(after.pendingFor("insta"))
        // Tighter limits wait the same way; limits that aren't valid are refused.
        assertEquals(ChangeResult.QUEUED, setRule(s, "insta", AppRule(useLimitMs = 5 * min), start).second)
        assertEquals(s to ChangeResult.REFUSED, setRule(s, "insta", AppRule(useLimitMs = 1L), start))
        // In strict mode looser limits also wait their hour, and the round.
        val strict = s.copy(strict = true)
        val (waiting, strictResult) = setRule(strict, "insta", AppRule(lockMs = 30 * min), start)
        assertEquals(ChangeResult.WAITING, strictResult)
        assertEquals(PendingChange.Kind.LOOSEN_RULE, waiting.pendingFor("insta")?.kind)
    }

    // Limits during a round

    /** 5 minutes of the default 20 used, just now. */
    private fun midRound(s: AppLockState, pkg: String) =
        s.copy(usage = s.usage + (pkg to AppLockPolicy.use(AppUsage(), 5 * min, wall, s.ruleOf(pkg), days)))

    @Test
    fun limitsAskedForMidRoundWaitForTheRoundToEnd() {
        val s = midRound(chosen("insta"), "insta")
        val (queued, result) = setRule(s, "insta", AppRule(useLimitMs = 60 * min), start)
        assertEquals(ChangeResult.QUEUED, result)
        assertEquals(AppRule(), queued.ruleOf("insta"))
        // A break as long as the lock ends the round, and then the new limits start.
        assertEquals(AppRule(), AppLockChanges.applyDue(queued, start.plus(2 * 60 * min - 1), days).ruleOf("insta"))
        val after = AppLockChanges.applyDue(queued, start.plus(2 * 60 * min), days)
        assertEquals(60 * min, after.ruleOf("insta").useLimitMs)
        assertTrue(after.pending.isEmpty())
        // The app itself can't leave the list mid-round.
        assertEquals(s to ChangeResult.REFUSED, AppLockChanges.select(s, "insta", false, start, days))
        assertEquals(ChangeResult.APPLIED, AppLockChanges.select(s, "insta", false, start.plus(2 * 60 * min), days).second)
    }

    @Test
    fun aNewerWaitingRuleReplacesTheOlderAndAskingForTheCurrentOneTakesItBack() {
        val s = midRound(chosen("insta"), "insta")
        val first = setRule(s, "insta", AppRule(useLimitMs = 60 * min), start).first
        val second = setRule(first, "insta", AppRule(useLimitMs = 5 * min), start).first
        assertEquals(1, second.pending.size)
        assertEquals(5 * min, second.pending.single().rule?.useLimitMs)
        val (back, result) = setRule(second, "insta", AppRule(), start)
        assertEquals(ChangeResult.APPLIED, result)
        assertTrue(back.pending.isEmpty())
    }

    @Test
    fun usingUpTheTimeThenTheLockEndingClosesTheRound() {
        val used = AppLockPolicy.use(AppUsage(), 20 * min, wall, AppRule(), days)
        val s = chosen("insta").copy(usage = mapOf("insta" to used))
        val queued = setRule(s, "insta", AppRule(useLimitMs = 30 * min), start).first
        assertEquals(AppRule(), AppLockChanges.applyDue(queued, start.plus(2 * 60 * min - 1), days).ruleOf("insta"))
        assertEquals(30 * min, AppLockChanges.applyDue(queued, start.plus(2 * 60 * min), days).ruleOf("insta").useLimitMs)
    }

    @Test
    fun aWaitingRuleForAnAppRemovedMeanwhileIsDroppedWhenItComesDue() {
        val queued = setRule(midRound(chosen("insta"), "insta"), "insta", AppRule(useLimitMs = 60 * min), start).first
        val gone = queued.copy(selected = emptySet())
        val due = AppLockChanges.applyDue(gone, start.plus(2 * 60 * min), days)
        assertTrue(due.rules.isEmpty())
        assertTrue(due.pending.isEmpty())
    }

    @Test
    fun aWaitingRuleSurvivesBeingSavedAndLoaded() {
        val queued = setRule(midRound(chosen("insta"), "insta"), "insta", AppRule(useLimitMs = 60 * min), start).first
        assertEquals(queued.pending, AppLockCodec.decodePending(AppLockCodec.encodePending(queued.pending)))
    }

    @Test
    fun aHigherDailyLimitInUseStartsAfterMidnightAndALowerOneAtOnce() {
        val rule = AppRule(dailyLimitMs = 60 * min)
        val base = chosen("insta").copy(rules = mapOf("insta" to rule))
        val s = base.copy(usage = mapOf("insta" to AppLockPolicy.use(AppUsage(), 10 * min, wall, rule, days)))
        val later = start.plus(2 * 60 * min)
        val (queued, result) = setRule(s, "insta", rule.copy(dailyLimitMs = 90 * min), later)
        assertEquals(ChangeResult.QUEUED, result)
        assertEquals(60 * min, AppLockChanges.applyDue(queued, later, days).ruleOf("insta").dailyLimitMs)
        assertEquals(ChangeResult.QUEUED, setRule(s, "insta", rule.copy(dailyLimitMs = 0L), later).second)
        assertEquals(ChangeResult.REFUSED, AppLockChanges.select(s, "insta", false, later, days).second)
        assertEquals(ChangeResult.APPLIED, setRule(s, "insta", rule.copy(dailyLimitMs = 30 * min), later).second)
        assertEquals(ChangeResult.APPLIED, setRule(s, "insta", rule.copy(useLimitMs = 10 * min), later).second)
        val tomorrow = Moment(days.nextMidnight(wall), later.elapsedMs + 24 * 60 * min, boot)
        assertEquals(90 * min, AppLockChanges.applyDue(queued, tomorrow, days).ruleOf("insta").dailyLimitMs)
        assertEquals(ChangeResult.APPLIED, AppLockChanges.select(s, "insta", false, tomorrow, days).second)
    }

    @Test
    fun aDueStrictChangeWaitsForTheRoundToEnd() {
        val waiting = setRule(chosen("insta", strict = true), "insta", AppRule(useLimitMs = 45 * min), start).first
        val inUse = waiting.copy(usage = mapOf("insta" to AppLockPolicy.use(AppUsage(), 5 * min, wall + STRICT_DELAY_MS - min, AppRule(), days)))
        val due = AppLockChanges.applyDue(inUse, start.plus(STRICT_DELAY_MS), days)
        assertEquals(AppRule(), due.ruleOf("insta"))
        assertNotNull(due.pendingFor("insta"))
        val afterBreak = AppLockChanges.applyDue(inUse, start.plus(STRICT_DELAY_MS + 2 * 60 * min), days)
        assertEquals(45 * min, afterBreak.ruleOf("insta").useLimitMs)
    }

    @Test
    fun aDueLooserRuleWaitsForARunningLockToEnd() {
        val waiting = setRule(chosen("insta", strict = true), "insta", AppRule(lockMs = 30 * min), start).first
        val lockedAgain = waiting.copy(usage = mapOf("insta" to AppUsage(lockedUntilMs = wall + 2 * STRICT_DELAY_MS, lastUsedMs = wall)))
        val due = AppLockChanges.applyDue(lockedAgain, start.plus(STRICT_DELAY_MS), days)
        assertEquals(AppRule(), due.ruleOf("insta"))
        assertEquals(lockedAgain.usage, due.usage)
        assertNotNull(due.pendingFor("insta"))
        val afterLock = AppLockChanges.applyDue(lockedAgain, start.plus(2 * STRICT_DELAY_MS), days)
        assertEquals(30 * min, afterLock.ruleOf("insta").lockMs)
        assertNull(afterLock.pendingFor("insta"))
    }

    // Without strict mode

    @Test
    fun choosingAndRemovingAnAppApplyAtOnce() {
        val (added, r1) = AppLockChanges.select(AppLockState(), "insta", true, start, days)
        assertEquals(ChangeResult.APPLIED, r1)
        assertEquals(setOf("insta"), added.selected)
        val withRule = setRule(added, "insta", AppRule(useLimitMs = 10 * min), start).first
        val (removed, r2) = AppLockChanges.select(withRule, "insta", false, start, days)
        assertEquals(ChangeResult.APPLIED, r2)
        assertTrue(removed.selected.isEmpty())
        // Choosing it again later starts from the default rule, not the old one.
        assertTrue(removed.rules.isEmpty())
        assertTrue(removed.usage.isEmpty())
    }

    @Test
    fun aLockedAppCannotBeRemoved() {
        val s = lockedNow(chosen("insta"), "insta")
        val (after, result) = AppLockChanges.select(s, "insta", false, start, days)
        assertEquals(ChangeResult.REFUSED, result)
        assertEquals(s, after)
    }

    @Test
    fun removingAnAppThatIsNotChosenChangesNothing() {
        val s = chosen("insta")
        assertEquals(s to ChangeResult.APPLIED, AppLockChanges.select(s, "yt", false, start, days))
    }

    @Test
    fun anyRuleAppliesAtOnceWithoutStrictMode() {
        val s = chosen("insta")
        val looser = AppRule(useLimitMs = 60 * min)
        val (after, result) = setRule(s, "insta", looser, start)
        assertEquals(ChangeResult.APPLIED, result)
        assertEquals(looser, after.ruleOf("insta"))
    }

    @Test
    fun invalidRulesAndAppsNotChosenAreRefused() {
        val s = chosen("insta")
        assertEquals(ChangeResult.REFUSED, setRule(s, "insta", AppRule(useLimitMs = 1L), start).second)
        assertEquals(ChangeResult.REFUSED, setRule(s, "yt", AppRule(), start).second)
    }

    // Strict mode: loosening waits

    @Test
    fun inStrictModeRemovingAnAppWaitsAnHour() {
        val (waiting, result) = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days)
        assertEquals(ChangeResult.WAITING, result)
        assertTrue("insta" in waiting.selected)
        assertEquals(PendingChange.Kind.REMOVE_APP, waiting.pendingFor("insta")?.kind)

        val early = AppLockChanges.applyDue(waiting, start.plus(STRICT_DELAY_MS - 1), days)
        assertTrue("insta" in early.selected)
        val due = AppLockChanges.applyDue(waiting, start.plus(STRICT_DELAY_MS), days)
        assertFalse("insta" in due.selected)
        assertTrue(due.pending.isEmpty())
    }

    @Test
    fun movingTheClockForwardDoesNotShortenTheWait() {
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days).first
        // Ten real minutes, with the wall clock pushed a day ahead.
        val tricked = Moment(wall + 24 * 60 * min, start.elapsedMs + 10 * min, boot)
        assertTrue("insta" in AppLockChanges.applyDue(waiting, tricked, days).selected)
        assertEquals(50 * min, waiting.pending.single().remainingMs(tricked))
    }

    @Test
    fun afterARestartOfThePhoneTheWallClockDecides() {
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days).first
        val rebooted = Moment(wall + 30 * min, elapsedMs = 5 * min, boot = boot + 1)
        assertEquals(30 * min, waiting.pending.single().remainingMs(rebooted))
        val later = Moment(wall + STRICT_DELAY_MS, elapsedMs = 35 * min, boot = boot + 1)
        assertFalse("insta" in AppLockChanges.applyDue(waiting, later, days).selected)
    }

    @Test
    fun theWaitNeverExceedsAnHourEvenIfTheClockGoesBack() {
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days).first
        val rebootedIntoThePast = Moment(wall - 24 * 60 * min, elapsedMs = 1_000L, boot = boot + 1)
        assertEquals(STRICT_DELAY_MS, waiting.pending.single().remainingMs(rebootedIntoThePast))
    }

    @Test
    fun anUnknownBootCountFallsBackToTheWallClock() {
        val unknown = start.copy(boot = -1)
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, unknown, days).first
        val later = unknown.copy(wallMs = wall + STRICT_DELAY_MS, elapsedMs = start.elapsedMs + 1_000L)
        assertFalse("insta" in AppLockChanges.applyDue(waiting, later, days).selected)
    }

    @Test
    fun choosingTheAppAgainCancelsItsRemoval() {
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days).first
        val (back, result) = AppLockChanges.select(waiting, "insta", true, start, days)
        assertEquals(ChangeResult.APPLIED, result)
        assertNull(back.pendingFor("insta"))
    }

    @Test
    fun aDueRemovalStillWaitsForARunningLockToEnd() {
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days).first
        val lockedAgain = waiting.copy(usage = mapOf("insta" to AppUsage(lockedUntilMs = wall + 2 * STRICT_DELAY_MS, lastUsedMs = wall)))
        val due = AppLockChanges.applyDue(lockedAgain, start.plus(STRICT_DELAY_MS), days)
        assertTrue("insta" in due.selected)
        assertNotNull(due.pendingFor("insta"))
        val afterLock = AppLockChanges.applyDue(lockedAgain, start.plus(2 * STRICT_DELAY_MS), days)
        assertFalse("insta" in afterLock.selected)
    }

    @Test
    fun inStrictModeTighterRulesApplyAtOnceAndLooserOnesWait() {
        val s = chosen("insta", strict = true)
        val tighter = AppRule(useLimitMs = 10 * min)
        val (t, r1) = setRule(s, "insta", tighter, start)
        assertEquals(ChangeResult.APPLIED, r1)
        assertEquals(tighter, t.ruleOf("insta"))

        val looser = AppRule(useLimitMs = 45 * min)
        val (l, r2) = setRule(t, "insta", looser, start)
        assertEquals(ChangeResult.WAITING, r2)
        assertEquals(tighter, l.ruleOf("insta"))
        assertEquals(looser, AppLockChanges.applyDue(l, start.plus(STRICT_DELAY_MS), days).ruleOf("insta"))
    }

    @Test
    fun aNewerRuleReplacesAWaitingOne() {
        val s = chosen("insta", strict = true)
        val first = setRule(s, "insta", AppRule(useLimitMs = 45 * min), start).first
        val second = setRule(first, "insta", AppRule(useLimitMs = 30 * min), start.plus(10 * min)).first
        assertEquals(1, second.pending.size)
        assertEquals(30 * min, second.pending.single().rule?.useLimitMs)
        // A tighter rule replaces the waiting looser one and applies at once.
        val tight = setRule(second, "insta", AppRule(useLimitMs = 5 * min), start.plus(20 * min)).first
        assertTrue(tight.pending.isEmpty())
        assertEquals(5 * min, tight.ruleOf("insta").useLimitMs)
    }

    @Test
    fun aWaitingRuleForAnAppRemovedMeanwhileIsDropped() {
        val s = chosen("insta", strict = true)
        val waiting = setRule(s, "insta", AppRule(useLimitMs = 45 * min), start).first
        val gone = waiting.copy(selected = emptySet())
        val due = AppLockChanges.applyDue(gone, start.plus(STRICT_DELAY_MS), days)
        assertTrue(due.rules.isEmpty())
        assertTrue(due.pending.isEmpty())
    }

    @Test
    fun turningStrictModeOffWaitsButOnIsImmediate() {
        val (on, r1) = AppLockChanges.setStrict(chosen("insta"), true, start)
        assertEquals(ChangeResult.APPLIED, r1)
        assertTrue(on.strict)
        val (off, r2) = AppLockChanges.setStrict(on, false, start)
        assertEquals(ChangeResult.WAITING, r2)
        assertTrue(off.strict)
        assertNotNull(off.strictOffPending)
        assertFalse(AppLockChanges.applyDue(off, start.plus(STRICT_DELAY_MS), days).strict)
    }

    @Test
    fun turningStrictModeBackOnCancelsTheWaitingOff() {
        val off = AppLockChanges.setStrict(chosen("insta", strict = true), false, start).first
        val on = AppLockChanges.setStrict(off, true, start).first
        assertTrue(on.strict)
        assertNull(on.strictOffPending)
        assertTrue(AppLockChanges.applyDue(on, start.plus(STRICT_DELAY_MS), days).strict)
    }

    @Test
    fun cancellingAWaitingChangeKeepsThingsAsTheyAre() {
        val waiting = AppLockChanges.select(chosen("insta", strict = true), "insta", false, start, days).first
        val cancelled = AppLockChanges.cancel(waiting, waiting.pending.single())
        assertTrue(cancelled.pending.isEmpty())
        assertTrue("insta" in AppLockChanges.applyDue(cancelled, start.plus(STRICT_DELAY_MS), days).selected)
    }

    @Test
    fun severalChangesComeDueTogether() {
        var s = chosen("insta", "yt", strict = true)
        s = AppLockChanges.select(s, "insta", false, start, days).first
        s = setRule(s, "yt", AppRule(useLimitMs = 60 * min), start).first
        s = AppLockChanges.setStrict(s, false, start).first
        assertEquals(3, s.pending.size)
        val due = AppLockChanges.applyDue(s, start.plus(STRICT_DELAY_MS), days)
        assertEquals(setOf("yt"), due.selected)
        assertEquals(60 * min, due.ruleOf("yt").useLimitMs)
        assertFalse(due.strict)
        assertTrue(due.pending.isEmpty())
    }

    @Test
    fun nothingDueLeavesTheStateUntouched() {
        val waiting = AppLockChanges.setStrict(chosen("insta", strict = true), false, start).first
        assertTrue(waiting === AppLockChanges.applyDue(waiting, start.plus(1_000L), days))
    }
}
