package app.aetherfiles.core.operations

import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.StorageProvider
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File

class ChecksumCalculatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val calculator = ChecksumCalculator(ProviderLookup { mockk<StorageProvider>(relaxed = true) })

    @Test
    fun compute_matchesStandardNistVectorsForSha256AndSha512() = runTest {
        // NIST vector for "abc"
        val abc = "abc".toByteArray(Charsets.UTF_8)
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            calculator.compute(ByteArrayInputStream(abc), ChecksumAlgorithm.SHA_256),
        )
        assertEquals(
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a" +
                "2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f",
            calculator.compute(ByteArrayInputStream(abc), ChecksumAlgorithm.SHA_512),
        )

        // Empty stream SHA-256
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            calculator.compute(ByteArrayInputStream(ByteArray(0)), ChecksumAlgorithm.SHA_256),
        )
    }

    @Test
    fun computeForFile_handlesMultiChunkFilesDeterministically() = runTest {
        val file = File(tempFolder.root, "multi_chunk.bin")
        val payload = ByteArray(350_000) { (it * 17 % 251).toByte() }
        file.writeBytes(payload)

        val streamHash = calculator.compute(ByteArrayInputStream(payload), ChecksumAlgorithm.SHA_256, bufferBytes = 64 * 1024)
        val fileHash = calculator.computeForFile(file, ChecksumAlgorithm.SHA_256, bufferBytes = 64 * 1024)
        assertEquals(streamHash, fileHash)
    }
}
