package app.aetherfiles.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AppApkProviderTest {
    @Test
    fun theSharedFileIsNamedAfterTheVersion() {
        assertEquals("AetherFiles-0.1.33.apk", AppApkProvider.shareFileName("0.1.33"))
        assertEquals("AetherFiles-0.1.33-debug.apk", AppApkProvider.shareFileName("0.1.33-debug"))
    }

    @Test
    fun oddVersionsStillGiveASafeFileName() {
        assertEquals("AetherFiles.apk", AppApkProvider.shareFileName(""))
        assertEquals("AetherFiles.apk", AppApkProvider.shareFileName("/ \\:*?"))
        assertEquals("AetherFiles-1.0beta.apk", AppApkProvider.shareFileName("1.0 beta/../"))
    }
}
