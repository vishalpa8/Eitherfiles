package app.aetherfiles.core.database.entity

import app.aetherfiles.core.database.entity.FileIndexEntity.Companion.UNSYNCED
import app.aetherfiles.core.database.entity.FileIndexEntity.Companion.isListingCurrent
import app.aetherfiles.core.database.entity.FileIndexEntity.Companion.syncedMtime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileIndexEntityTest {

    @Test
    fun syncedMtime_keepsSettledMtimes() {
        assertEquals(1_000L, syncedMtime(mtimeMs = 1_000L, listedAtMs = 60_000L))
        assertEquals(1_000L, syncedMtime(mtimeMs = 1_000L, listedAtMs = 4_000L))
    }

    @Test
    fun syncedMtime_refusesMtimesTooCloseToTheListing() {
        assertEquals(UNSYNCED, syncedMtime(mtimeMs = 1_000L, listedAtMs = 3_999L))
        assertEquals(UNSYNCED, syncedMtime(mtimeMs = 1_000L, listedAtMs = 1_000L))
        assertEquals(UNSYNCED, syncedMtime(mtimeMs = 90_000L, listedAtMs = 1_000L))
    }

    @Test
    fun isListingCurrent_requiresASyncedMatchingMtime() {
        assertTrue(isListingCurrent(syncedMtimeMs = 5_000L, mtimeMs = 5_000L))
        assertFalse(isListingCurrent(syncedMtimeMs = 5_000L, mtimeMs = 5_001L))
        assertFalse(isListingCurrent(syncedMtimeMs = UNSYNCED, mtimeMs = UNSYNCED))
    }
}
