package app.aetherfiles

import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.aetherfiles.feature.settings.AppApkProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** "Share Aether Files" hands out the installed APK itself, complete and read-only. */
@RunWith(AndroidJUnit4::class)
class AppApkProviderDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun sharedUri(): Uri {
        val chooser = AppApkProvider.shareIntent(context)
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)
        assertNotNull(send)
        assertEquals(AppApkProvider.APK_MIME, send!!.type)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        return IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java)!!
    }

    @Test
    fun theSharedFileIsTheWholeInstalledApk() {
        val apk = File(context.applicationInfo.sourceDir)
        assertEquals(apk.length(), AppApkProvider.shareableSize(context))
        val bytes = context.contentResolver.openInputStream(sharedUri())!!.use { it.readBytes() }
        assertEquals(apk.length(), bytes.size.toLong())
        assertArrayEquals(apk.readBytes(), bytes)
        assertEquals("PK", String(bytes, 0, 2, Charsets.US_ASCII))
    }

    @Test
    fun receiversSeeAReadableNameSizeAndType() {
        val uri = sharedUri()
        assertEquals(AppApkProvider.APK_MIME, context.contentResolver.getType(uri))
        context.contentResolver.query(uri, null, null, null, null)!!.use { c ->
            assertTrue(c.moveToFirst())
            val name = c.getString(c.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
            assertTrue(name, name.startsWith("AetherFiles-") && name.endsWith(".apk"))
            assertEquals(File(context.applicationInfo.sourceDir).length(), c.getLong(c.getColumnIndexOrThrow(OpenableColumns.SIZE)))
        }
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE, "_data"), null, null, null)!!.use { c ->
            assertEquals(listOf(OpenableColumns.SIZE), c.columnNames.toList())
        }
    }

    @Test
    fun theFileCannotBeWrittenOrChanged() {
        val uri = sharedUri()
        for (mode in listOf("w", "rw", "wa", "rwt")) {
            try {
                context.contentResolver.openFileDescriptor(uri, mode)?.close()
                fail("mode $mode should be refused")
            } catch (_: SecurityException) {
            }
        }
        assertEquals(0, context.contentResolver.delete(uri, null, null))
        assertEquals(null, context.contentResolver.insert(uri, ContentValues()))
    }
}
