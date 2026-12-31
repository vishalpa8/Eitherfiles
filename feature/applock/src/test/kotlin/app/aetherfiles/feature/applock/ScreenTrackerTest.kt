package app.aetherfiles.feature.applock

import app.aetherfiles.feature.applock.ScreenTracker.Companion.ACTIVITY_DESTROYED
import app.aetherfiles.feature.applock.ScreenTracker.Companion.ACTIVITY_PAUSED
import app.aetherfiles.feature.applock.ScreenTracker.Companion.ACTIVITY_RESUMED
import app.aetherfiles.feature.applock.ScreenTracker.Companion.ACTIVITY_STOPPED
import app.aetherfiles.feature.applock.ScreenTracker.Companion.DEVICE_SHUTDOWN
import app.aetherfiles.feature.applock.ScreenTracker.Companion.DEVICE_STARTUP
import app.aetherfiles.feature.applock.ScreenTracker.Companion.KEYGUARD_HIDDEN
import app.aetherfiles.feature.applock.ScreenTracker.Companion.KEYGUARD_SHOWN
import app.aetherfiles.feature.applock.ScreenTracker.Companion.SCREEN_INTERACTIVE
import app.aetherfiles.feature.applock.ScreenTracker.Companion.SCREEN_NON_INTERACTIVE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTrackerTest {
    private val t0 = 1_800_000_000_000L
    private val sec = 1_000L
    private val min = 60_000L

    private fun tracker(startAt: Long = t0, pausedStillVisible: Boolean = true) =
        ScreenTracker(pausedStillVisible).apply { startAt(startAt) }

    private fun ScreenTracker.on(at: Long, type: Int, pkg: String = "", cls: String = "Main") = apply(ScreenEvent(at, type, pkg, cls))

    private fun ScreenTracker.open(at: Long, pkg: String, cls: String = "Main") = on(at, ACTIVITY_RESUMED, pkg, cls)

    private fun ScreenTracker.leave(at: Long, pkg: String, cls: String = "Main") {
        on(at, ACTIVITY_PAUSED, pkg, cls)
        on(at, ACTIVITY_STOPPED, pkg, cls)
    }

    // Happy path

    @Test
    fun countsTheTimeAnAppIsOnScreen() {
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 60 * sec)
        assertEquals(mapOf("insta" to 60 * sec), t.takeCredit())
        assertEquals("insta", t.apps.foreground)
    }

    @Test
    fun switchingAppsSplitsTheTimeAtTheSwitch() {
        val t = tracker()
        t.open(t0, "insta")
        t.leave(t0 + 30 * sec, "insta")
        t.open(t0 + 30 * sec, "yt")
        t.advanceTo(t0 + 90 * sec)
        assertEquals(mapOf("insta" to 30 * sec, "yt" to 60 * sec), t.takeCredit())
    }

    @Test
    fun aLateReadStillCountsEveryMinute() {
        // The original bug: the service was held back for half an hour, then read the log once.
        val t = tracker()
        t.open(t0 + 5 * sec, "insta")
        t.advanceTo(t0 + 30 * min)
        assertEquals(30 * min - 5 * sec, t.takeCredit()["insta"])
    }

    @Test
    fun creditIsTakenOnlyOnce() {
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 10 * sec)
        t.takeCredit()
        assertTrue(t.takeCredit().isEmpty())
        t.advanceTo(t0 + 15 * sec)
        assertEquals(mapOf("insta" to 5 * sec), t.takeCredit())
    }

    // What counts as on screen

    @Test
    fun splitScreenCountsBothApps() {
        val t = tracker()
        t.open(t0, "insta", "Feed")
        t.open(t0, "yt", "Watch")
        t.advanceTo(t0 + 20 * sec)
        assertEquals(mapOf("insta" to 20 * sec, "yt" to 20 * sec), t.takeCredit())
        assertEquals("yt", t.apps.foreground)
    }

    @Test
    fun pictureInPictureKeepsCountingThePausedApp() {
        val t = tracker()
        t.open(t0, "yt")
        t.on(t0 + 10 * sec, ACTIVITY_PAUSED, "yt")
        t.open(t0 + 10 * sec, "launcher")
        t.advanceTo(t0 + 40 * sec)
        val credit = t.takeCredit()
        assertEquals(40 * sec, credit["yt"])
        assertEquals(30 * sec, credit["launcher"])
        assertEquals(setOf("yt", "launcher"), t.apps.visible)
    }

    @Test
    fun beforeAndroid10APauseMeansTheAppLeft() {
        val t = tracker(pausedStillVisible = false)
        t.open(t0, "yt")
        t.on(t0 + 10 * sec, ACTIVITY_PAUSED, "yt")
        t.advanceTo(t0 + 40 * sec)
        assertEquals(mapOf("yt" to 10 * sec), t.takeCredit())
        assertNull(t.apps.foreground)
    }

    @Test
    fun aDestroyedActivityStopsCounting() {
        val t = tracker()
        t.open(t0, "insta")
        t.on(t0 + 10 * sec, ACTIVITY_DESTROYED, "insta")
        t.advanceTo(t0 + 60 * sec)
        assertEquals(mapOf("insta" to 10 * sec), t.takeCredit())
    }

    @Test
    fun anotherActivityOfTheSameAppKeepsItInFront() {
        val t = tracker()
        t.open(t0, "insta", "Feed")
        t.open(t0 + 5 * sec, "insta", "Story")
        t.leave(t0 + 5 * sec, "insta", "Feed")
        t.advanceTo(t0 + 20 * sec)
        assertEquals(mapOf("insta" to 20 * sec), t.takeCredit())
        assertEquals("insta", t.apps.foreground)
    }

    // Screen off and lock screen

    @Test
    fun timeWithTheScreenOffOrLockedIsNotCounted() {
        val t = tracker()
        t.open(t0, "insta")
        t.on(t0 + 10 * sec, SCREEN_NON_INTERACTIVE)
        t.on(t0 + 10 * sec, KEYGUARD_SHOWN)
        t.on(t0 + 10 * min, SCREEN_INTERACTIVE)
        t.on(t0 + 10 * min + 5 * sec, KEYGUARD_HIDDEN)
        t.advanceTo(t0 + 11 * min)
        assertEquals(10 * sec + 55 * sec, t.takeCredit()["insta"])
    }

    @Test
    fun theLockScreenAloneStopsCounting() {
        val t = tracker()
        t.open(t0, "insta")
        t.on(t0 + 10 * sec, KEYGUARD_SHOWN)
        t.advanceTo(t0 + 60 * sec)
        assertEquals(10 * sec, t.takeCredit()["insta"])
    }

    @Test
    fun aRestartOfThePhoneClearsWhatWasOnScreen() {
        val t = tracker()
        t.open(t0, "insta")
        t.on(t0 + 10 * sec, DEVICE_SHUTDOWN)
        t.on(t0 + 5 * min, DEVICE_STARTUP)
        t.advanceTo(t0 + 6 * min)
        assertEquals(mapOf("insta" to 10 * sec), t.takeCredit())
        assertTrue(t.apps.visible.isEmpty())
    }

    // Reading again, restarts and late events

    @Test
    fun readingPartOfTheLogAgainCountsNothingTwice() {
        val t = tracker()
        val events = listOf(
            ScreenEvent(t0, ACTIVITY_RESUMED, "insta", "Main"),
            ScreenEvent(t0 + 20 * sec, ACTIVITY_PAUSED, "insta", "Main"),
            ScreenEvent(t0 + 20 * sec, ACTIVITY_STOPPED, "insta", "Main"),
            ScreenEvent(t0 + 20 * sec, ACTIVITY_RESUMED, "yt", "Main"),
        )
        events.forEach(t::apply)
        t.advanceTo(t0 + 30 * sec)
        val first = t.takeCredit()
        // The next read starts a few seconds earlier, as the detector does for late events.
        events.filter { it.timeMs >= t0 + 20 * sec }.forEach(t::apply)
        t.advanceTo(t0 + 30 * sec)
        assertTrue(t.takeCredit().isEmpty())
        assertEquals(mapOf("insta" to 20 * sec, "yt" to 10 * sec), first)
    }

    @Test
    fun eventsBeforeTheStartOnlyTellWhatIsOnScreen() {
        // A restarted service goes on from where counting stopped; earlier events rebuild the screen.
        val t = tracker(startAt = t0 + 10 * min)
        t.open(t0, "insta")
        t.advanceTo(t0 + 11 * min)
        assertEquals(mapOf("insta" to 1 * min), t.takeCredit())
    }

    @Test
    fun anEventLoggedLateCorrectsWhatIsOnScreenFromThenOn() {
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 10 * sec)
        t.takeCredit()
        // Logged after that read, but stamped two seconds earlier.
        t.leave(t0 + 8 * sec, "insta")
        t.advanceTo(t0 + 20 * sec)
        assertTrue(t.takeCredit().isEmpty())
        assertNull(t.apps.foreground)
    }

    @Test
    fun nothingOnScreenCountsNothing() {
        val t = tracker()
        t.advanceTo(t0 + 10 * min)
        assertTrue(t.takeCredit().isEmpty())
    }

    // Clock changes

    @Test
    fun aClockTurnedBackMovesCountingBackWithoutCreditingAnything() {
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 10 * sec)
        t.takeCredit()
        t.advanceTo(t0 - 60 * min)
        assertEquals(t0 - 60 * min, t.countedUntilMs)
        assertTrue(t.takeCredit().isEmpty())
        // Counting goes on from the new time instead of waiting an hour for the clock to catch up.
        t.advanceTo(t0 - 59 * min)
        assertEquals(mapOf("insta" to 1 * min), t.takeCredit())
    }

    @Test
    fun aSmallStepBackIsWaitedOut() {
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 10 * sec)
        t.takeCredit()
        t.advanceTo(t0 + 5 * sec)
        assertEquals(t0 + 10 * sec, t.countedUntilMs)
        t.advanceTo(t0 + 12 * sec)
        assertEquals(mapOf("insta" to 2 * sec), t.takeCredit())
    }

    @Test
    fun creditIsCappedAtTheRealTimeThatPassed() {
        // A clock moved forward by an hour looks like an hour on screen; the cap is the time since boot.
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 60 * min)
        assertEquals(mapOf("insta" to 3 * sec), t.takeCredit(maxMs = 3 * sec))
        assertTrue(t.takeCredit().isEmpty())
    }

    @Test
    fun aNegativeCapCreditsNothing() {
        val t = tracker()
        t.open(t0, "insta")
        t.advanceTo(t0 + 10 * sec)
        assertTrue(t.takeCredit(maxMs = -5L).isEmpty())
    }
}
