package app.aetherfiles.core.model

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class FileChangeNotifierTest {

    @Test
    fun `a busy collector still sees every changed folder`() = runTest {
        val notifier = FileChangeNotifier()
        val seen = mutableSetOf<StorageReference>()
        val release = CompletableDeferred<Unit>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            notifier.changes.collect { change ->
                release.await()
                seen += change.directories
            }
        }
        val folders = List(500) { StorageReference("local", "/storage/dir$it", "/storage/dir$it") }
        folders.forEach { notifier.notifyChanged(listOf(it)) }
        release.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertEquals(folders.toSet(), seen)
        job.cancel()
    }
}
