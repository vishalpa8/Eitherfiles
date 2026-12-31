package app.aetherfiles.feature.viewer

import android.content.pm.PackageInstaller
import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaAndApkTextTest {
    @Test
    fun playbackErrorsSayWhatWentWrong() {
        val decode = playbackErrorMessage(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        assertTrue(decode, decode.contains("can't decode"))
        assertEquals(decode, playbackErrorMessage(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(playbackErrorMessage(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED).contains("damaged"))
        assertTrue(playbackErrorMessage(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND).contains("isn't there"))
        assertTrue(playbackErrorMessage(PlaybackException.ERROR_CODE_UNSPECIFIED).isNotBlank())
        assertTrue(playbackErrorMessage(-12345).isNotBlank())
    }

    @Test
    fun androidVersionsAreNamed() {
        assertEquals("Android 8.0 (API 26)", ApkInfoReader.androidVersion(26))
        assertEquals("Android 12L (API 32)", ApkInfoReader.androidVersion(32))
        assertEquals("Android 15 (API 35)", ApkInfoReader.androidVersion(35))
        assertEquals("API 99", ApkInfoReader.androidVersion(99))
        assertEquals("API 1", ApkInfoReader.androidVersion(1))
    }

    @Test
    fun permissionsReadAsWords() {
        assertEquals("Read contacts", ApkInfoReader.permissionLabel("android.permission.READ_CONTACTS"))
        assertEquals("Internet", ApkInfoReader.permissionLabel("android.permission.INTERNET"))
        assertEquals("com.example.MY_PERMISSION", ApkInfoReader.permissionLabel("com.example.MY_PERMISSION"))
        assertEquals("", ApkInfoReader.permissionLabel("android.permission."))
    }

    @Test
    fun privacyPermissionsAreFlagged() {
        assertTrue(ApkInfoReader.isSensitive("android.permission.READ_SMS"))
        assertTrue(ApkInfoReader.isSensitive("android.permission.CAMERA"))
        assertFalse(ApkInfoReader.isSensitive("android.permission.INTERNET"))
        assertFalse(ApkInfoReader.isSensitive("com.example.READ_SMS"))
    }

    @Test
    fun installFailuresExplainThemselves() {
        assertTrue(installFailure(PackageInstaller.STATUS_FAILURE_CONFLICT, null).contains("conflicts"))
        assertTrue(installFailure(PackageInstaller.STATUS_FAILURE_STORAGE, null).contains("space"))
        assertTrue(installFailure(PackageInstaller.STATUS_FAILURE_INCOMPATIBLE, null).contains("doesn't work"))
        assertEquals("Couldn't install the app: INSTALL_FAILED_X", installFailure(PackageInstaller.STATUS_FAILURE, "INSTALL_FAILED_X"))
        assertEquals("Couldn't install the app.", installFailure(PackageInstaller.STATUS_FAILURE, " "))
        assertEquals("Couldn't install the app.", installFailure(PackageInstaller.STATUS_FAILURE, null))
    }
}
