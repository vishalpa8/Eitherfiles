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
        assertNull(FileSignatures.extensionOf("RIFF\u0000\u0000\u0000\u0000WAVE".toByteArray()))
        assertNull(FileSignatures.extensionOf("BM".toByteArray()))
        assertNull(FileSignatures.extensionOf("MZ\u0090\u0000".toByteArray()))
        assertNull(FileSignatures.extensionOf("hello world".toByteArray()))
    }
}
