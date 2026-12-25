package app.aetherfiles.core.operations

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream

class BufferedStreamCopierTest {

    @Test
    fun copy_streamsMultiChunkPayloadAndReportsCumulativeBytes() = runTest {
        val copier = BufferedStreamCopier(defaultBufferBytes = 64 * 1024)
        val inputBytes = ByteArray(260_000) { (it * 31 % 256).toByte() }
        val output = ByteArrayOutputStream()
        var reported = 0L

        val copied = copier.copy(
            input = ByteArrayInputStream(inputBytes),
            output = output,
            bufferBytes = 64 * 1024,
        ) { delta ->
            reported += delta
        }

        assertEquals(inputBytes.size.toLong(), copied)
        assertEquals(inputBytes.size.toLong(), reported)
        assertArrayEquals(inputBytes, output.toByteArray())
    }

    @Test
    fun copy_respectsCoroutineCancellationMidStream() = runTest {
        val copier = BufferedStreamCopier(defaultBufferBytes = 64 * 1024)
        var cancelledCaught = false
        val infiniteStream = object : InputStream() {
            override fun read(): Int = 1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                b.fill(42, off, off + len)
                return len
            }
        }

        val job = launch {
            try {
                copier.copy(infiniteStream, ByteArrayOutputStream()) {
                    cancel("Stop stream")
                }
            } catch (_: CancellationException) {
                cancelledCaught = true
            }
        }
        job.join()
        assertTrue(cancelledCaught)
    }
}
