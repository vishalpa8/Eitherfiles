package app.aetherfiles.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationProgressTest {

    private fun progress(doneItems: Int, totalItems: Int, doneBytes: Long, totalBytes: Long) = OperationProgress(
        operationId = "op",
        type = OperationType.COPY,
        status = OperationStatus.RUNNING,
        title = "Copy",
        currentItemName = null,
        completedItems = doneItems,
        totalItems = totalItems,
        completedBytes = doneBytes,
        totalBytes = totalBytes,
        bytesPerSecond = 0L,
        startedAtEpochMs = 0L,
        updatedAtEpochMs = 0L,
    )

    @Test
    fun manyTinyFilesMoveTheBarEvenNextToOneHugeFile() {
        // 2,000 files of 16 bytes and one 200 MB file; the tiny ones are done, the big one hasn't started.
        val halfway = progress(doneItems = 2_000, totalItems = 2_001, doneBytes = 32_000L, totalBytes = 209_747_200L)
        assertTrue(halfway.fraction > 0.5f)
        assertTrue(halfway.fraction < 1f)
    }

    @Test
    fun finishedWorkIsFullAndNoWorkIsEmpty() {
        assertEquals(1f, progress(3, 3, 900L, 900L).fraction)
        assertEquals(0f, progress(0, 0, 0L, 0L).fraction)
    }
}
