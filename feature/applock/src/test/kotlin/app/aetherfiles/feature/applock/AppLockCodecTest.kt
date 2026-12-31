package app.aetherfiles.feature.applock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockCodecTest {
    private val min = 60_000L

    @Test
    fun usageSurvivesSavingAndLoading() {
        val u = AppUsage(usedMs = 12_345L, lockedUntilMs = 99L, lastUsedMs = 77L, todayMs = 600_000L, day = 20_614L, dailyLock = true)
        assertEquals(u, AppLockCodec.decodeUsage(AppLockCodec.encodeUsage(u)))
        val plain = AppUsage(1L, 2L, 3L)
        assertEquals(plain, AppLockCodec.decodeUsage(AppLockCodec.encodeUsage(plain)))
    }

    @Test
    fun usageSavedByTheOlderVersionStillLoads() {
        assertEquals(AppUsage(usedMs = 60_000L, lockedUntilMs = 0L, lastUsedMs = 5L), AppLockCodec.decodeUsage("60000,0,5"))
    }

    @Test
    fun damagedUsageIsIgnoredRatherThanCrashing() {
        assertNull(AppLockCodec.decodeUsage(null))
        assertNull(AppLockCodec.decodeUsage(""))
        assertNull(AppLockCodec.decodeUsage("1,2"))
        assertNull(AppLockCodec.decodeUsage("1,2,x"))
        assertNull(AppLockCodec.decodeUsage("1,2,3,4"))
        assertNull(AppLockCodec.decodeUsage("1,2,3,4,5,6,7"))
    }

    @Test
    fun rulesSurviveSavingAndOnlyOfferedValuesLoad() {
        val rule = AppRule(useLimitMs = 10 * min, lockMs = 30 * min, dailyLimitMs = 90 * min)
        assertEquals(rule, AppLockCodec.decodeRule(AppLockCodec.encodeRule(rule)))
        assertNull(AppLockCodec.decodeRule("1,2,3"))
        assertNull(AppLockCodec.decodeRule("600000,1800000"))
        assertNull(AppLockCodec.decodeRule("garbage"))
    }

    @Test
    fun waitingChangesSurviveSavingAndLoading() {
        val changes = listOf(
            PendingChange(PendingChange.Kind.REMOVE_APP, "com.instagram.android", null, 1L, 2L, 3),
            PendingChange(PendingChange.Kind.LOOSEN_RULE, "com.google.android.youtube", AppRule(useLimitMs = 45 * min), 4L, 5L, -1),
            PendingChange(PendingChange.Kind.STRICT_OFF, "", null, 7L, 8L, 9),
        )
        assertEquals(changes, AppLockCodec.decodePending(AppLockCodec.encodePending(changes)))
        assertTrue(AppLockCodec.decodePending(AppLockCodec.encodePending(emptyList())).isEmpty())
    }

    @Test
    fun damagedWaitingChangesAreSkippedOneByOne() {
        val good = PendingChange(PendingChange.Kind.REMOVE_APP, "a.b", null, 1L, 2L, 3)
        val text = listOf(
            "NOT_A_KIND|a.b||1|2|3",
            "REMOVE_APP|a.b||1|2",
            "REMOVE_APP|||1|2|3",
            "LOOSEN_RULE|a.b||1|2|3",
            "LOOSEN_RULE|a.b|1;2;3|1|2|3",
            "REMOVE_APP|a.b||x|2|3",
            AppLockCodec.encodePending(listOf(good)),
        ).joinToString("\n")
        assertEquals(listOf(good), AppLockCodec.decodePending(text))
        assertTrue(AppLockCodec.decodePending(null).isEmpty())
    }
}
