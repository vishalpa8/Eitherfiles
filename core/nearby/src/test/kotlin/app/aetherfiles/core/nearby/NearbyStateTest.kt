package app.aetherfiles.core.nearby

import app.aetherfiles.core.nearby.NearbyEvent.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyStateTest {

    private val sending = NearbyState(role = NearbyRole.SEND, session = 7, phase = NearbyPhase.STARTING)
    private val receiving = NearbyState(role = NearbyRole.RECEIVE, session = 3, phase = NearbyPhase.READY)

    private fun NearbyState.on(kind: Kind, nowMs: Long = 0, build: NearbyEvent.() -> NearbyEvent = { this }) =
        reduce(NearbyEvent(session = session, kind = kind).build(), nowMs)

    @Test
    fun `wire names map to kinds`() {
        assertEquals(Kind.BATCH_FAILED, Kind.fromWire("batchFailed"))
        assertEquals(Kind.REQUEST_WITHDRAWN, Kind.fromWire("requestWithdrawn"))
        assertEquals(Kind.CONNECTED, Kind.fromWire("connected"))
        assertNull(Kind.fromWire("batch_failed"))
        assertNull(Kind.fromWire("note"))
    }

    @Test
    fun `events of another session or with no role are ignored`() {
        val stale = NearbyEvent(session = 6, kind = Kind.CONNECTED, text = "Pixel")
        assertSame(sending, sending.reduce(stale, 0))
        val idle = NearbyState()
        assertSame(idle, idle.reduce(NearbyEvent(session = 0, kind = Kind.CONNECTED), 0))
    }

    @Test
    fun `receiver is asked, then a withdrawn request returns to ready`() {
        val asked = receiving.on(Kind.REQUEST) { copy(text = "Pixel 9", request = 11, code = "42") }
        assertEquals(NearbyPhase.WAITING, asked.phase)
        assertEquals(NearbyRequest(11, "Pixel 9", "42"), asked.request)

        assertSame(asked, asked.on(Kind.REQUEST_WITHDRAWN) { copy(request = 12) })
        val back = asked.on(Kind.REQUEST_WITHDRAWN) { copy(request = 11) }
        assertEquals(NearbyPhase.READY, back.phase)
        assertNull(back.request)
        assertNull(back.peer)
    }

    @Test
    fun `connecting names the peer and the link`() {
        val direct = sending.on(Kind.CODE) { copy(code = "17") }
            .on(Kind.CONNECTED) { copy(text = "Galaxy", route = "192.168.49.1:4000") }
        assertEquals(NearbyPhase.CONNECTED, direct.phase)
        assertEquals("Galaxy", direct.peer)
        assertEquals("Wi-Fi Direct", direct.link)
        assertNull(direct.code)
        assertTrue(direct.everConnected)
        assertTrue(direct.canQueue)

        val lan = sending.on(Kind.CONNECTED) { copy(route = "10.0.0.5:4000") }
        assertEquals("Same Wi-Fi", lan.link)
    }

    @Test
    fun `queued parts are numbered in order and merge with a batch that already started`() {
        val connected = sending.on(Kind.CONNECTED)
        val started = connected.on(Kind.STARTED) { copy(batch = 0, totalFiles = 3, totalBytes = 300) }
        val queued = started.withQueued("Photos", listOf(QueuedBatch(3, 300), QueuedBatch(2, 50)))

        assertEquals(2, queued.queuedCount)
        assertEquals(listOf(0, 1), queued.batches.map { it.id })
        assertEquals("Photos (part 1 of 2)", queued.batches[0].title)
        assertEquals(BatchState.MOVING, queued.batches[0].state)
        assertEquals(BatchState.QUEUED, queued.batches[1].state)

        val more = queued.withQueued("Notes.txt", listOf(QueuedBatch(1, 10)))
        assertEquals(2, more.batches.last().id)
        assertEquals("Notes.txt", more.batches.last().title)
        assertEquals(3, more.queuedCount)
    }

    @Test
    fun `listing names a received batch after its first item`() {
        val listed = receiving.on(Kind.CONNECTED)
            .on(Kind.LISTING) { copy(batch = 0, text = "Holiday", totalFiles = 12, totalBytes = 1_000) }
        assertEquals("Holiday · 12 files", listed.batches.single().title)
        assertEquals(12, listed.batches.single().files)
    }

    @Test
    fun `progress speed is sampled and smoothed`() {
        val started = sending.on(Kind.CONNECTED)
            .on(Kind.STARTED, nowMs = 1_000) { copy(batch = 0, totalFiles = 1, totalBytes = 10_000) }
        val tooSoon = started.on(Kind.PROGRESS, nowMs = 1_200) { copy(doneBytes = 500, totalBytes = 10_000) }
        assertEquals(NearbyProgress(500, 10_000, bytesPerSecond = 0, sampledAtMs = 1_000), tooSoon.progress)

        val first = tooSoon.on(Kind.PROGRESS, nowMs = 2_000) { copy(doneBytes = 2_000, totalBytes = 10_000) }
        assertEquals(2_000L, first.progress?.bytesPerSecond)

        val second = first.on(Kind.PROGRESS, nowMs = 3_000) { copy(doneBytes = 6_000, totalBytes = 10_000) }
        assertEquals(2_600L, second.progress?.bytesPerSecond)
        assertEquals(0.6f, second.progress?.fraction ?: 0f, 0.0001f)
    }

    @Test
    fun `batch outcomes`() {
        val two = sending.on(Kind.CONNECTED).withQueued("A", listOf(QueuedBatch(1, 1), QueuedBatch(1, 1), QueuedBatch(1, 1)))
            .on(Kind.STARTED) { copy(batch = 0, totalFiles = 1, totalBytes = 1) }
        val done = two.on(Kind.COMPLETED) { copy(batch = 0) }
        assertEquals(BatchState.DONE, done.batches[0].state)
        assertNull(done.progress)

        val cancelled = done.on(Kind.BATCH_FAILED) { copy(batch = 1, failure = NearbyState.FAILURE_CANCELLED) }
        assertEquals(BatchState.CANCELLED, cancelled.batches[1].state)
        assertNull(cancelled.batches[1].error)

        val full = cancelled.copy(peer = "Pixel").on(Kind.BATCH_FAILED) { copy(batch = 2, failure = "diskFull") }
        assertEquals(BatchState.FAILED, full.batches[2].state)
        assertEquals("There isn't enough space on Pixel. Free some space there and send again.", full.batches[2].error)
    }

    @Test
    fun `losing the link reconnects only after a connection was made`() {
        assertSame(sending, sending.on(Kind.CONNECTION_LOST))
        val lost = sending.on(Kind.CONNECTED).on(Kind.CONNECTION_LOST)
        assertEquals(NearbyPhase.RECONNECTING, lost.phase)
        assertTrue(lost.canQueue)
    }

    @Test
    fun `ending cancels what was left and says so`() {
        val ended = sending.on(Kind.CONNECTED).withQueued("A", listOf(QueuedBatch(2, 2), QueuedBatch(3, 3)))
            .on(Kind.STARTED) { copy(batch = 0, totalFiles = 2, totalBytes = 2) }
            .on(Kind.COMPLETED) { copy(batch = 0) }
            .on(Kind.PEER_LEFT)
            .on(Kind.DISCONNECTED)
        assertEquals(NearbyPhase.ENDED, ended.phase)
        assertFalse(ended.phase.isOpen)
        assertTrue(ended.endedByPeer)
        assertEquals(BatchState.CANCELLED, ended.batches[1].state)
        assertEquals("3 files weren't sent. What finished was verified.", ended.endedLine())
    }

    @Test
    fun `failure uses the receiving side wording`() {
        val failed = receiving.copy(peer = "pixel").on(Kind.FAILED) { copy(failure = "cannotReadFile") }
        assertEquals(NearbyPhase.FAILED, failed.phase)
        assertEquals("Pixel couldn't read one of the files. Ask them to pick it again.", failed.error)
        assertEquals(NearbyText.GENERIC, friendlyFailure("somethingNew", null, receiving = true))
    }

    @Test
    fun `ended line covers every outcome`() {
        val base = sending.copy(phase = NearbyPhase.ENDED)
        assertEquals("Nothing was sent.", base.endedLine())
        val all = base.copy(batches = listOf(NearbyBatch(0, "A", 2, 2, BatchState.DONE)))
        assertEquals("Everything was sent and verified.", all.endedLine())
        val none = base.copy(batches = listOf(NearbyBatch(0, "A", 1, 1, BatchState.CANCELLED)))
        assertEquals("Cancelled. 1 file wasn't sent.", none.endedLine())
        val received = receiving.copy(batches = listOf(NearbyBatch(0, "A", 1, 1, BatchState.DONE)))
        assertEquals("Everything was received, verified and saved.", received.endedLine())
    }

    @Test
    fun `notification text follows the state`() {
        assertEquals(NearbyNote("Connecting to the other device", "Reaching the receiver…", null), sending.note())
        assertEquals(
            NearbyNote("Ready to send", "Scan the receiver's code or tap the phones together", null),
            sending.copy(phase = NearbyPhase.READY).note(),
        )
        assertEquals("Waiting for the other device", sending.copy(phase = NearbyPhase.WAITING).note().title)
        assertEquals(NearbyNote("Ready to receive", "Waiting for a sender…", null), receiving.note())

        val moving = sending.on(Kind.CONNECTED) { copy(text = "Pixel") }
            .on(Kind.STARTED) { copy(batch = 0, totalFiles = 4, totalBytes = 2048) }
            .on(Kind.PROGRESS) { copy(doneBytes = 1024, totalBytes = 2048, doneFiles = 2, totalFiles = 4) }
        val note = moving.note()
        assertEquals("Sending to Pixel", note.title)
        assertEquals(50, note.percent)
        assertTrue(note.text.startsWith("2 of 4 files · "))
        assertEquals("Sending to Pixel|moving", note.key)

        val reconnecting = moving.on(Kind.CONNECTION_LOST).note()
        assertEquals("Reconnecting to Pixel", reconnecting.title)
    }

    @Test
    fun `file rows follow the engine's reports`() {
        val listed = listOf(ListedFile("Trip/a.mp4", 100), ListedFile("Trip/b.jpg", 10), ListedFile("Trip/c.jpg", 10))
        val moving = sending.on(Kind.CONNECTED)
            .withQueued("Trip", listOf(QueuedBatch(3, 120, listed)))
            .on(Kind.STARTED) { copy(batch = 0, totalFiles = 3, totalBytes = 120) }
            .on(Kind.FILES) { copy(batch = 0, active = listOf(0 to 40L, 1 to 5L)) }
        val batch = moving.batches.single()
        assertEquals(listOf("a.mp4", "b.jpg"), batch.movingRows.map { it.name })
        assertEquals(0.4f, batch.movingRows.first().fraction, 0.0001f)

        val skipped = moving.on(Kind.FILES) { copy(batch = 0, active = listOf(2 to 1L), finished = listOf(1), skipped = listOf(0)) }
            .batches.single()
        assertEquals(listOf(FileState.SKIPPED, FileState.DONE, FileState.MOVING), skipped.rows.map { it.state })
        assertEquals(1, skipped.skippedFiles)

        val done = moving.on(Kind.FILES) { copy(batch = 0, skipped = listOf(0)) }
            .on(Kind.COMPLETED) { copy(batch = 0) }
            .copy(phase = NearbyPhase.ENDED)
        assertEquals(listOf(FileState.SKIPPED, FileState.DONE, FileState.DONE), done.batches.single().rows.map { it.state })
        assertEquals("1 file was skipped. Everything else was sent and verified.", done.endedLine())
    }

    @Test
    fun `received batches list their files and outcomes of unknown batches still show`() {
        val listed = receiving.on(Kind.CONNECTED)
            .on(Kind.LISTING) { copy(batch = 0, text = "a.txt", totalFiles = 1, totalBytes = 5, listed = listOf(ListedFile("a.txt", 5))) }
        assertEquals(listOf(BatchFile(0, "a.txt", 5)), listed.batches.single().rows)

        val unknown = listed.on(Kind.BATCH_FAILED) { copy(batch = 4, failure = NearbyState.FAILURE_CANCELLED) }
        assertEquals(BatchState.CANCELLED, unknown.batches.single { it.id == 4 }.state)
    }

    @Test
    fun `unfinished batches and a busy receiver`() {
        val state = sending.on(Kind.CONNECTED).withQueued("A", listOf(QueuedBatch(1, 1), QueuedBatch(1, 1), QueuedBatch(1, 1)))
            .on(Kind.STARTED) { copy(batch = 0, totalFiles = 1, totalBytes = 1) }
            .on(Kind.COMPLETED) { copy(batch = 0) }
        assertEquals(listOf(1, 2), state.unfinished.map { it.id })

        assertFalse(receiving.busyReceiving)
        assertTrue(receiving.on(Kind.REQUEST) { copy(request = 1) }.busyReceiving)
        assertTrue(receiving.on(Kind.CONNECTED).busyReceiving)
        assertFalse(receiving.on(Kind.CONNECTED).on(Kind.DISCONNECTED).busyReceiving)
    }

    @Test
    fun `time left`() {
        assertNull(NearbyProgress(0, 1_000).timeLeft)
        assertEquals("Less than a minute left", NearbyProgress(0, 1_000, bytesPerSecond = 100).timeLeft)
        assertEquals("About 3 min left", NearbyProgress(0, 18_000, bytesPerSecond = 100).timeLeft)
        assertEquals("About 1 h 30 min left", NearbyProgress(0, 540_000, bytesPerSecond = 100).timeLeft)
        assertNull(NearbyProgress(1_000, 1_000, bytesPerSecond = 100).timeLeft)
    }

    @Test
    fun `wifi direct group validation rejects malformed peer credentials`() {
        assertTrue(WifiDirectLink.isValidWifiGroup(WifiGroup("DIRECT-ab-Aether", "12345678", 5180)))
        assertFalse(WifiDirectLink.isValidWifiGroup(WifiGroup("", "12345678", 5180)))
        assertFalse(WifiDirectLink.isValidWifiGroup(WifiGroup("BadSsid-1234", "12345678", 5180)))
        assertFalse(WifiDirectLink.isValidWifiGroup(WifiGroup("DIRECT-ab-Aether", "short", 5180)))
        assertFalse(WifiDirectLink.isValidWifiGroup(WifiGroup("DIRECT-ab-Aether", "a".repeat(64), 5180)))
        assertTrue(WifiDirectLink.isValidFrequency(5180))
        assertTrue(WifiDirectLink.isValidFrequency(2412))
        assertFalse(WifiDirectLink.isValidFrequency(0))
        assertFalse(WifiDirectLink.isValidFrequency(999))
    }

    @Test
    fun `titles`() {
        assertEquals("1 file", batchTitle(null, 1))
        assertEquals("a.jpg", batchTitle("a.jpg", 1))
        assertEquals("Camera · 40 files", batchTitle("Camera", 40))
        assertEquals("1 item couldn't be read and was left out.", NearbyText.skipped(1))
    }
}
