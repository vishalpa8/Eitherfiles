package app.aetherfiles.update

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The updater compares a downloaded APK's signer with the installed app's; both readings must agree. */
@RunWith(AndroidJUnit4::class)
class ApkSignersTest {

    @Test
    fun anApkFileReadsTheSameSignerAsTheInstalledApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(context.applicationInfo.sourceDir, SIGNING_FLAGS)
        assertNotNull(archive)
        val fromFile = signerDigests(archive!!)
        val installed = signerDigests(pm.getPackageInfo(context.packageName, SIGNING_FLAGS))
        assertTrue(fromFile.isNotEmpty())
        assertEquals(installed, fromFile)
        assertEquals(context.packageName, archive.packageName)
    }
}
