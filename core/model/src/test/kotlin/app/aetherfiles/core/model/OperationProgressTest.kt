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

    @Test
    fun fractionClampsOutOfRangeCounters() {
        assertEquals(1f, progress(10, 5, 2_000L, 1_000L).fraction)
        assertEquals(0f, progress(-2, 5, -100L, 1_000L).fraction)
    }

    @Test
    fun trashRemainingDaysDoesNotOverflowOnFarFutureExpiry() {
        val item = TrashItem(
            id = "t1",
            originalReference = StorageReference("local", "/a"),
            originalParentReference = null,
            originalName = "a",
            trashedLocalPath = "/trash/a",
            isDirectory = false,
            sizeBytes = 10L,
            mimeType = null,
            deletedAtEpochMs = 0L,
            expiresAtEpochMs = Long.MAX_VALUE,
        )
        assertTrue(item.remainingDays(nowEpochMs = 1_000L) > 0)
        assertEquals(0, item.copy(expiresAtEpochMs = 500L).remainingDays(nowEpochMs = 1_000L))
    }

    @Test
    fun conflictPromptsHaveDistinctPromptIds() {
        val src = FileEntry(
            reference = StorageReference("local", "/src/a.txt"),
            name = "a.txt",
            parentReference = null,
            isDirectory = false,
            sizeBytes = 1L,
            lastModifiedEpochMs = 0L,
            mimeType = null,
            extension = "txt",
            category = FileCategory.DOCUMENTS,
            isHidden = false,
        )
        val existing = src.copy(reference = StorageReference("local", "/dest/a.txt"))
        val first = ConflictPrompt("op1", src, existing)
        val second = ConflictPrompt("op1", src, existing)
        assertTrue(first.promptId != second.promptId)
    }
}
