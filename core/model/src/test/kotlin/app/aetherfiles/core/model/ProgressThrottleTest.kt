package app.aetherfiles.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressThrottleTest {

    @Test
    fun firstCallPassesThenRateLimitsUntilIntervalElapses() {
        var now = 1_000L
        val throttle = ProgressThrottle(intervalMs = 150L, clockMs = { now })
        assertTrue(throttle.shouldEmit())
        now += 149L
        assertFalse(throttle.shouldEmit())
        now += 1L
        assertTrue(throttle.shouldEmit())
        assertFalse(throttle.shouldEmit())
    }

    @Test
    fun forcedEmitAlwaysPassesAndRestartsTheWindow() {
        var now = 0L
        val throttle = ProgressThrottle(intervalMs = 100L, clockMs = { now })
        assertTrue(throttle.shouldEmit())
        now = 10L
        assertTrue(throttle.shouldEmit(force = true))
        now = 105L
        assertFalse(throttle.shouldEmit())
        now = 110L
        assertTrue(throttle.shouldEmit())
    }

    @Test
    fun burstOfCallsEmitsOncePerWindow() {
        var now = 0L
        val throttle = ProgressThrottle(intervalMs = 150L, clockMs = { now })
        var emitted = 0
        repeat(10_000) {
            now = it.toLong()
            if (throttle.shouldEmit()) emitted++
        }
        assertEquals(67, emitted)
    }
}
