package app.aetherfiles.feature.viewer

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackPositionsTest {
    private val prefs = FakePrefs()
    private var clock = 1_000L
    private val positions = PlaybackPositions(prefs) { clock }
    private val hour = 60 * 60_000L

    @Test
    fun aLongFileResumesWhereItWasLeft() {
        positions.save("movie", 25 * 60_000L, 2 * hour)
        assertEquals(25 * 60_000L, positions.positionFor("movie"))
    }

    @Test
    fun unknownFilesStartAtTheBeginning() {
        assertEquals(0L, positions.positionFor("never-seen"))
    }

    @Test
    fun shortClipsBarelyStartedOrFinishedFilesAreNotKept() {
        positions.save("clip", 60_000L, 2 * 60_000L)
        positions.save("barely", 9_000L, hour)
        positions.save("ending", hour - 10_000L, hour)
        positions.save("unknown-length", 60_000L, -9_223_372_036_854_775_807L)
        assertTrue(prefs.values.isEmpty())
    }

    @Test
    fun finishingAFileForgetsItsPosition() {
        positions.save("movie", 30 * 60_000L, hour)
        positions.save("movie", hour - 1_000L, hour)
        assertEquals(0L, positions.positionFor("movie"))
        assertFalse(prefs.values.containsKey("movie"))
    }

    @Test
    fun theOldestEntriesGoWhenTheListIsFull() {
        repeat(PlaybackPositions.MAX_ENTRIES) {
            clock = 10_000L + it
            positions.save("file-$it", 60_000L, hour)
        }
        clock = 99_999L
        positions.save("newest", 60_000L, hour)
        assertEquals(PlaybackPositions.MAX_ENTRIES, prefs.values.size)
        assertFalse(prefs.values.containsKey("file-0"))
        assertTrue(prefs.values.containsKey("file-1"))
        assertEquals(60_000L, positions.positionFor("newest"))

        positions.save("file-5", 120_000L, hour)
        assertEquals(PlaybackPositions.MAX_ENTRIES, prefs.values.size)
        assertEquals(120_000L, positions.positionFor("file-5"))
    }

    @Test
    fun damagedValuesReadAsTheStart() {
        prefs.values["bad"] = "not-a-number|5"
        prefs.values["negative"] = "-50|5"
        assertEquals(0L, positions.positionFor("bad"))
        assertEquals(0L, positions.positionFor("negative"))
    }

    @Test
    fun aReplacedFileGetsADifferentKey() {
        val a = PlaybackPositions.keyOf("/sdcard/Movies/a.mp4", 100L, 5L)
        assertEquals(a, PlaybackPositions.keyOf("/sdcard/Movies/a.mp4", 100L, 5L))
        assertTrue(a != PlaybackPositions.keyOf("/sdcard/Movies/a.mp4", 101L, 5L))
        assertTrue(a != PlaybackPositions.keyOf("/sdcard/Movies/a.mp4", 100L, 6L))
    }
}

private class FakePrefs : SharedPreferences {
    val values = LinkedHashMap<String, Any?>()

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(values)
    override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
    override fun contains(key: String): Boolean = values.containsKey(key)
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String, defValue: Int): Int = defValue
    override fun getLong(key: String, defValue: Long): Long = defValue
    override fun getFloat(key: String, defValue: Float): Float = defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = defValue
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, Any?>()
        private val removes = mutableSetOf<String>()

        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun apply() {
            removes.forEach(values::remove)
            values.putAll(puts)
        }
        override fun commit(): Boolean { apply(); return true }
        override fun putStringSet(key: String, values: MutableSet<String>?) = this
        override fun putInt(key: String, value: Int) = this
        override fun putLong(key: String, value: Long) = this
        override fun putFloat(key: String, value: Float) = this
        override fun putBoolean(key: String, value: Boolean) = this
        override fun clear() = this
    }
}
