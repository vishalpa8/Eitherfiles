package app.aetherfiles.core.indexing

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RefreshQueueTest {

    @Test
    fun mergesRequestsPerPathAndKeepsForce() = runTest {
        val queue = RefreshQueue()
        queue.offer("/a", force = false)
        queue.offer("/a", force = true)
        queue.offer("/b", force = false)
        queue.offer("/a", force = false)
        queue.offer("/b", force = false)

        val batch = queue.awaitBatch(SETTLE_MS)

        assertEquals(listOf("/a" to true, "/b" to false), batch.toList())
    }

    @Test
    fun waitsForARequestAndTheSettleTime() = runTest {
        val queue = RefreshQueue()
        val batch = async { queue.awaitBatch(SETTLE_MS) }
        runCurrent()
        assertFalse(batch.isCompleted)

        queue.offer("/a", force = false)
        advanceTimeBy(SETTLE_MS / 2)
        queue.offer("/c", force = false)
        runCurrent()
        assertFalse(batch.isCompleted)

        advanceTimeBy(SETTLE_MS)
        runCurrent()
        assertTrue(batch.isCompleted)
        assertEquals(setOf("/a", "/c"), batch.await().keys)
    }

    @Test
    fun aDrainedRequestIsNotRepeated() = runTest {
        val queue = RefreshQueue()
        queue.offer("/a", force = true)
        assertEquals(mapOf("/a" to true), queue.awaitBatch(SETTLE_MS))

        queue.offer("/b", force = false)
        assertEquals(mapOf("/b" to false), queue.awaitBatch(SETTLE_MS))
    }

    private companion object {
        const val SETTLE_MS = 150L
    }
}
