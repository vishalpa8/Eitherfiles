package app.aetherfiles.share

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileSignaturesTest {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    @Test
    fun archivesAreRecognisedFromTheirFirstBytes() {
        assertEquals("zip", FileSignatures.extensionOf(bytes(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertEquals("zip", FileSignatures.extensionOf(bytes(0x50, 0x4B, 0x05, 0x06)))
        assertEquals("7z", FileSignatures.extensionOf(bytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0x00)))
        assertEquals("gz", FileSignatures.extensionOf(bytes(0x1F, 0x8B, 0x08)))
        assertEquals("bz2", FileSignatures.extensionOf("BZh91AY".toByteArray()))
        assertEquals("xz", FileSignatures.extensionOf(bytes(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00, 0x00)))
        assertEquals("zst", FileSignatures.extensionOf(bytes(0x28, 0xB5, 0x2F, 0xFD, 0x04)))
        assertEquals("rar", FileSignatures.extensionOf(bytes(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)))
        assertEquals("rar", FileSignatures.extensionOf(bytes(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)))
        assertNull(FileSignatures.extensionOf("Rar!".toByteArray()))
    }

    @Test
    fun videoAndAudioAreRecognised() {
        assertEquals("mp4", FileSignatures.extensionOf("\u0000\u0000\u0000\u0018ftypisom".toByteArray()))
        assertEquals("m4a", FileSignatures.extensionOf("\u0000\u0000\u0000\u0020ftypM4A ".toByteArray()))
        assertEquals("mkv", FileSignatures.extensionOf(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F)))
        assertEquals("ogg", FileSignatures.extensionOf("OggS\u0000".toByteArray()))
        assertEquals("flac", FileSignatures.extensionOf("fLaC".toByteArray()))
        assertEquals("wav", FileSignatures.extensionOf("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray()))
        assertEquals("mp3", FileSignatures.extensionOf("ID3\u0004".toByteArray()))
        assertEquals("mp3", FileSignatures.extensionOf(bytes(0xFF, 0xFB, 0x90, 0x64)))
        assertEquals("aac", FileSignatures.extensionOf(bytes(0xFF, 0xF1, 0x50, 0x80)))
        assertEquals("aac", FileSignatures.extensionOf(bytes(0xFF, 0xF9, 0x50, 0x80)))
    }

    @Test
    fun aTarIsRecognisedByItsMarkDeepInTheHeader() {
        val header = ByteArray(FileSignatures.HEADER_BYTES)
        "ustar".toByteArray().copyInto(header, 257)
        assertEquals("tar", FileSignatures.extensionOf(header))
        assertNull(FileSignatures.extensionOf(header.copyOf(261)))
    }

    @Test
    fun documentsAndImagesAreRecognised() {
        assertEquals("pdf", FileSignatures.extensionOf("%PDF-1.7\n".toByteArray()))
        assertEquals("jpg", FileSignatures.extensionOf(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("png", FileSignatures.extensionOf(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals("gif", FileSignatures.extensionOf("GIF89a".toByteArray()))
        assertEquals("webp", FileSignatures.extensionOf("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".toByteArray()))
        assertEquals("bmp", FileSignatures.extensionOf("BM".toByteArray() + ByteArray(12)))
    }

    @Test
    fun unknownShortOrEmptyHeadersGiveNothing() {
        assertNull(FileSignatures.extensionOf(ByteArray(0)))
        assertNull(FileSignatures.extensionOf(bytes(0x50, 0x4B)))
        assertNull(FileSignatures.extensionOf(bytes(0x37, 0x7A)))
        assertNull(FileSignatures.extensionOf("RIFF\u0000\u0000\u0000\u0000AVI ".toByteArray()))
        assertNull(FileSignatures.extensionOf("\u0000\u0000\u0000\u0018ftyp".toByteArray()))
        assertNull(FileSignatures.extensionOf(bytes(0xFF)))
        assertNull(FileSignatures.extensionOf("BM".toByteArray()))
        assertNull(FileSignatures.extensionOf("MZ\u0090\u0000".toByteArray()))
        assertNull(FileSignatures.extensionOf("hello world".toByteArray()))
    }
}
