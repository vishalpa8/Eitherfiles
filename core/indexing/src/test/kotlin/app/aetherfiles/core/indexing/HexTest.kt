package app.aetherfiles.core.indexing

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class HexTest {

    @Test
    fun encodesEveryByteAsTwoLowercaseDigits() {
        val bytes = byteArrayOf(0x00, 0x0f, 0x10, 0x7f, 0x80.toByte(), 0xff.toByte())
        assertEquals("000f107f80ff", bytes.toHex())
        assertEquals("", ByteArray(0).toHex())
    }

    @Test
    fun matchesFormatBasedEncoding() {
        val bytes = Random(7).nextBytes(256)
        assertEquals(bytes.joinToString("") { "%02x".format(it) }, bytes.toHex())
    }
}
