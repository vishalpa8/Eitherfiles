package app.aetherfiles.feature.viewer

import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerRouterTest {
    private fun entry(
        name: String,
        mime: String? = null,
        provider: String = LocalStorageProvider.PROVIDER_ID,
        directory: Boolean = false,
    ) = FileEntry(
        reference = StorageReference(provider, "/sdcard/$name", name),
        name = name,
        parentReference = null,
        isDirectory = directory,
        sizeBytes = 1L,
        lastModifiedEpochMs = 0L,
        mimeType = mime,
        extension = name.substringAfterLast('.', "").lowercase(),
        category = FileCategory.OTHER,
        isHidden = false,
    )

    @Test
    fun videoAndAudioOpenInThePlayer() {
        for (name in listOf("clip.mp4", "Movie.MKV", "a.webm", "b.mov", "c.3gp", "d.m2ts", "e.avi")) {
            assertEquals(name, ViewerKind.MEDIA, ViewerRouter.classify(entry(name)))
        }
        for (name in listOf("song.mp3", "voice.m4a", "book.m4b", "x.flac", "y.ogg", "z.opus", "w.wav", "r.amr")) {
            assertEquals(name, ViewerKind.MEDIA, ViewerRouter.classify(entry(name)))
        }
        assertEquals(ViewerKind.MEDIA, ViewerRouter.classify(entry("recording", mime = "audio/x-unknown")))
        assertEquals(ViewerKind.MEDIA, ViewerRouter.classify(entry("stream", mime = "video/mp2t")))
    }

    @Test
    fun dotTsStaysTypeScript() {
        assertEquals(ViewerKind.TEXT, ViewerRouter.classify(entry("index.ts")))
    }

    @Test
    fun rarAndApkHaveTheirOwnViewers() {
        assertEquals(ViewerKind.ARCHIVE, ViewerRouter.classify(entry("photos.rar")))
        assertEquals(ViewerKind.ARCHIVE, ViewerRouter.classify(entry("movie.part1.RAR")))
        assertEquals(ViewerKind.APK, ViewerRouter.classify(entry("game.apk")))
        assertEquals(ViewerKind.APK, ViewerRouter.classify(entry("download", mime = ViewerRouter.APK_MIME)))
    }

    @Test
    fun sharedContentOnlyStreamsWhenItIsMedia() {
        val stream = ViewerRouter.STREAM_PROVIDER_ID
        assertEquals(ViewerKind.MEDIA, ViewerRouter.classify(entry("clip.mp4", provider = stream)))
        assertEquals(ViewerKind.MEDIA, ViewerRouter.classify(entry("clip", mime = "video/mp4", provider = stream)))
        assertEquals(ViewerKind.EXTERNAL, ViewerRouter.classify(entry("doc.pdf", provider = stream)))
        assertEquals(ViewerKind.EXTERNAL, ViewerRouter.classify(entry("a.zip", provider = stream)))
    }

    @Test
    fun otherProvidersAndFoldersAreNotOpenedInside() {
        assertEquals(ViewerKind.EXTERNAL, ViewerRouter.classify(entry("clip.mp4", provider = "saf")))
        assertEquals(ViewerKind.EXTERNAL, ViewerRouter.classify(entry("Music.mp3", directory = true)))
        assertEquals(ViewerKind.EXTERNAL, ViewerRouter.classify(entry("setup.exe")))
    }

    @Test
    fun videoIsToldApartFromAudio() {
        assertTrue(ViewerRouter.isVideo(entry("a.mkv")))
        assertFalse(ViewerRouter.isVideo(entry("a.mka")))
        assertFalse(ViewerRouter.isVideo(entry("a.mp3", mime = "video/mp4")))
        assertTrue(ViewerRouter.isVideo(entry("clip", mime = "video/mp4")))
        assertFalse(ViewerRouter.isVideo(entry("clip", mime = "audio/mpeg")))
        assertFalse(ViewerRouter.isVideo(entry("clip")))
    }
}
