package app.aetherfiles.core.nearby

import app.aetherfiles.core.model.FileFormatters

enum class NearbyRole { SEND, RECEIVE }

enum class NearbyPhase {
    IDLE,

    /** Receive is opening, or Send is reaching the receiver. */
    STARTING,

    /** Receive shows its code; Send waits for a code to be scanned or tapped. */
    READY,

    /** Someone has to say yes: the receiver is asked, the sender waits for the answer. */
    WAITING,
    CONNECTED,
    RECONNECTING,
    ENDED,
    FAILED,
    ;

    val isOpen: Boolean get() = this != IDLE && this != ENDED && this != FAILED
}

enum class BatchState { QUEUED, MOVING, DONE, FAILED, CANCELLED }

enum class FileState { QUEUED, MOVING, DONE, SKIPPED }

/** A file of a batch as the engine lists it: its path inside the batch and its size. */
data class ListedFile(val path: String, val size: Long)

/** One file of a batch, by its place in the batch. */
data class BatchFile(
    val index: Int,
    val path: String,
    val size: Long,
    val doneBytes: Long = 0,
    val state: FileState = FileState.QUEUED,
) {
    val name: String get() = path.substringAfterLast('/')
    val fraction: Float get() = if (size <= 0) 0f else (doneBytes.toDouble() / size).toFloat().coerceIn(0f, 1f)
}

data class NearbyBatch(
    val id: Int,
    val title: String,
    val files: Long,
    val bytes: Long,
    val state: BatchState = BatchState.QUEUED,
    val error: String? = null,
    /** The batch's files, as many as the engine lists; huge batches only list their first ones. */
    val rows: List<BatchFile> = emptyList(),
    val skippedFiles: Int = 0,
) {
    val movingRows: List<BatchFile> get() = rows.filter { it.state == FileState.MOVING }
}

data class NearbyRequest(val id: Long, val from: String, val code: String?)

data class NearbyProgress(
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    val doneFiles: Long = 0,
    val totalFiles: Long = 0,
    val bytesPerSecond: Long = 0,
    internal val sampledAtMs: Long = 0,
    internal val sampledBytes: Long = 0,
) {
    val fraction: Float
        get() = if (totalBytes <= 0) 0f else (doneBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)

    /** Roughly how long the rest takes at the current speed, such as "About 3 min left"; null until there is a speed. */
    val timeLeft: String?
        get() {
            if (bytesPerSecond <= 0 || totalBytes <= doneBytes) return null
            val seconds = (totalBytes - doneBytes) / bytesPerSecond
            return when {
                seconds < 60 -> "Less than a minute left"
                seconds < 3_600 -> "About ${(seconds + 30) / 60} min left"
                else -> {
                    val minutes = (seconds + 30) / 60
                    "About ${minutes / 60} h ${minutes % 60} min left"
                }
            }
        }
}

/** Files picked before a connection was open; they go out as soon as it is. */
data class StagedFiles(val paths: List<String>, val title: String)

/** One engine event, already parsed. Only the fields that apply to [kind] are set. */
data class NearbyEvent(
    val session: Long,
    val kind: Kind,
    val text: String? = null,
    val code: String? = null,
    val route: String? = null,
    val failure: String? = null,
    val request: Long? = null,
    val batch: Int? = null,
    val doneBytes: Long = 0,
    val totalBytes: Long = 0,
    val doneFiles: Long = 0,
    val totalFiles: Long = 0,
    val listed: List<ListedFile> = emptyList(),
    /** For [Kind.FILES]: files moving now, as (index, bytes done). */
    val active: List<Pair<Int, Long>> = emptyList(),
    /** For [Kind.FILES]: files that finished, and that were skipped, since the last report. */
    val finished: List<Int> = emptyList(),
    val skipped: List<Int> = emptyList(),
) {
    enum class Kind {
        REQUEST, REQUEST_WITHDRAWN, LISTING, FILES, CODE, WAITING, CONNECTED, STARTED, PROGRESS,
        COMPLETED, BATCH_FAILED, CONNECTION_LOST, PEER_LEFT, DISCONNECTED, FAILED,
        ;

        companion object {
            private val byWireName = entries.associateBy { kind ->
                kind.name.lowercase().split('_').mapIndexed { i, part ->
                    if (i == 0) part else part.replaceFirstChar(Char::uppercaseChar)
                }.joinToString("")
            }

            /** The engine names kinds in camelCase, such as `batchFailed`. */
            fun fromWire(name: String): Kind? = byWireName[name]
        }
    }
}

/** Everything the nearby screens and the notification show, for the one open connection. */
data class NearbyState(
    val role: NearbyRole? = null,
    val session: Long = 0,
    val phase: NearbyPhase = NearbyPhase.IDLE,
    /** Receive: the code to show as a QR code. */
    val ticket: String? = null,
    val peer: String? = null,
    val link: String? = null,
    /** A code both screens show while the receiver decides. */
    val code: String? = null,
    val request: NearbyRequest? = null,
    val batches: List<NearbyBatch> = emptyList(),
    /** Send: how many batches this connection has queued, which numbers the next one. */
    val queuedCount: Int = 0,
    val progress: NearbyProgress? = null,
    val staged: List<StagedFiles> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
    val everConnected: Boolean = false,
    val endedByPeer: Boolean = false,
) {
    val moving: NearbyBatch? get() = batches.firstOrNull { it.state == BatchState.MOVING }
    val isSending: Boolean get() = role == NearbyRole.SEND
    val canQueue: Boolean get() = isSending && (phase == NearbyPhase.CONNECTED || phase == NearbyPhase.RECONNECTING)

    /** Batches still waiting or moving: what cancelling everything, or disconnecting, would stop. */
    val unfinished: List<NearbyBatch>
        get() = batches.filter { it.state == BatchState.QUEUED || it.state == BatchState.MOVING }

    /** Receiving from someone, or being asked to: starting to send now would cut them off. */
    val busyReceiving: Boolean
        get() = role == NearbyRole.RECEIVE && phase.isOpen && (everConnected || request != null)

    /** Brings the state up to date with one engine event. Events of another session are ignored. */
    fun reduce(event: NearbyEvent, nowMs: Long): NearbyState {
        if (event.session != session || role == null) return this
        return when (event.kind) {
            NearbyEvent.Kind.REQUEST -> copy(
                phase = NearbyPhase.WAITING,
                peer = event.text,
                request = NearbyRequest(event.request ?: -1, event.text ?: "A nearby device", event.code),
            )
            NearbyEvent.Kind.REQUEST_WITHDRAWN ->
                if (request?.id == event.request) copy(phase = NearbyPhase.READY, peer = null, request = null) else this
            NearbyEvent.Kind.LISTING -> upsert(event.batch) { existing ->
                (existing ?: NearbyBatch(event.batch ?: 0, "", 0, 0)).copy(
                    title = batchTitle(event.text, event.totalFiles),
                    files = event.totalFiles,
                    bytes = event.totalBytes,
                    rows = event.listed.toRows(),
                )
            }
            NearbyEvent.Kind.FILES -> copy(batches = batches.map { if (it.id == event.batch) it.withFiles(event) else it })
            NearbyEvent.Kind.CODE -> copy(phase = NearbyPhase.WAITING, code = event.code)
            NearbyEvent.Kind.WAITING -> copy(phase = NearbyPhase.WAITING)
            NearbyEvent.Kind.CONNECTED -> copy(
                phase = NearbyPhase.CONNECTED,
                peer = event.text ?: peer,
                link = linkName(event.route) ?: link,
                request = null,
                code = null,
                error = null,
                everConnected = true,
            )
            NearbyEvent.Kind.STARTED -> upsert(event.batch) { existing ->
                (existing ?: NearbyBatch(event.batch ?: 0, batchTitle(null, event.totalFiles), 0, 0)).copy(
                    files = event.totalFiles,
                    bytes = event.totalBytes,
                    state = BatchState.MOVING,
                )
            }.copy(progress = NearbyProgress(totalBytes = event.totalBytes, totalFiles = event.totalFiles, sampledAtMs = nowMs))
            NearbyEvent.Kind.PROGRESS -> progress?.let { copy(progress = it.advance(event, nowMs)) } ?: this
            NearbyEvent.Kind.COMPLETED -> upsert(event.batch) { existing ->
                val batch = existing ?: placeholder(event.batch ?: 0)
                batch.copy(
                    files = if (event.totalFiles > 0) event.totalFiles else batch.files,
                    bytes = if (event.totalBytes > 0) event.totalBytes else batch.bytes,
                    state = BatchState.DONE,
                    rows = batch.rows.map {
                        if (it.state == FileState.SKIPPED) it else it.copy(state = FileState.DONE, doneBytes = it.size)
                    },
                )
            }.copy(progress = null)
            NearbyEvent.Kind.BATCH_FAILED -> if (event.failure == FAILURE_CANCELLED) {
                mark(event.batch, BatchState.CANCELLED).copy(progress = null)
            } else {
                mark(event.batch, BatchState.FAILED, friendlyFailure(event.failure, peer, receiving = !isSending))
                    .copy(progress = null)
            }
            NearbyEvent.Kind.CONNECTION_LOST -> if (everConnected) copy(phase = NearbyPhase.RECONNECTING) else this
            NearbyEvent.Kind.PEER_LEFT -> copy(endedByPeer = true)
            NearbyEvent.Kind.DISCONNECTED -> copy(
                phase = NearbyPhase.ENDED,
                batches = cancelUnfinished(),
                progress = null,
                request = null,
            )
            NearbyEvent.Kind.FAILED -> copy(
                phase = NearbyPhase.FAILED,
                batches = cancelUnfinished(),
                progress = null,
                request = null,
                error = friendlyFailure(event.failure, peer, receiving = !isSending),
            )
        }
    }

    /**
     * Adds the batches a queued selection was cut into. The engine numbers a connection's
     * batches from 0 in the order they are queued, and may report one starting before
     * this runs; such a batch is named here instead of added twice.
     */
    fun withQueued(title: String, parts: List<QueuedBatch>): NearbyState {
        var next = this
        parts.forEachIndexed { i, part ->
            val name = if (parts.size == 1) title else "$title (part ${i + 1} of ${parts.size})"
            val rows = part.listed.toRows()
            next = next.upsert(queuedCount + i) { existing ->
                existing?.copy(title = name, rows = existing.rows.ifEmpty { rows })
                    ?: NearbyBatch(queuedCount + i, name, part.files, part.bytes, rows = rows)
            }
        }
        return next.copy(queuedCount = queuedCount + parts.size)
    }

    private fun upsert(id: Int?, update: (NearbyBatch?) -> NearbyBatch): NearbyState {
        if (id == null) return this
        val existing = batches.firstOrNull { it.id == id }
        val next = update(existing)
        return copy(batches = if (existing == null) batches + next else batches.map { if (it.id == id) next else it })
    }

    /** An outcome for a batch this state hasn't heard of yet still shows, instead of being lost. */
    private fun mark(id: Int?, state: BatchState, error: String? = null): NearbyState =
        upsert(id) { (it ?: placeholder(id ?: 0)).copy(state = state, error = error) }

    private fun placeholder(id: Int) = NearbyBatch(id, "Files", 0, 0)

    internal fun cancelUnfinished(): List<NearbyBatch> = batches.map {
        if (it.state == BatchState.QUEUED || it.state == BatchState.MOVING) it.copy(state = BatchState.CANCELLED) else it
    }

    companion object {
        const val FAILURE_CANCELLED = "cancelled"

        /** How often the speed is sampled; between samples the last speed stands. */
        private const val SPEED_SAMPLE_MS = 500L
        private const val SPEED_SMOOTHING = 0.3

        internal fun NearbyProgress.advance(event: NearbyEvent, nowMs: Long): NearbyProgress {
            val elapsed = nowMs - sampledAtMs
            val resample = sampledAtMs == 0L || elapsed >= SPEED_SAMPLE_MS
            val speed = if (resample && sampledAtMs != 0L && elapsed > 0) {
                val instant = (event.doneBytes - sampledBytes).coerceAtLeast(0) * 1000.0 / elapsed
                if (bytesPerSecond == 0L) instant else bytesPerSecond * (1 - SPEED_SMOOTHING) + instant * SPEED_SMOOTHING
            } else {
                bytesPerSecond.toDouble()
            }
            return copy(
                doneBytes = event.doneBytes,
                totalBytes = event.totalBytes,
                doneFiles = event.doneFiles,
                totalFiles = event.totalFiles,
                bytesPerSecond = speed.toLong(),
                sampledAtMs = if (resample) nowMs else sampledAtMs,
                sampledBytes = if (resample) event.doneBytes else sampledBytes,
            )
        }
    }
}

private fun List<ListedFile>.toRows(): List<BatchFile> = mapIndexed { i, file -> BatchFile(i, file.path, file.size) }

/** Brings a batch's file rows up to date: which are moving and how far, which finished, which were skipped. */
private fun NearbyBatch.withFiles(event: NearbyEvent): NearbyBatch {
    val active = event.active.toMap()
    val finished = event.finished.toSet()
    val skipped = event.skipped.toSet()
    return copy(
        skippedFiles = skippedFiles + skipped.size,
        rows = rows.map { row ->
            when {
                row.index in skipped -> row.copy(state = FileState.SKIPPED)
                row.index in finished -> row.copy(state = FileState.DONE, doneBytes = row.size)
                row.state == FileState.DONE || row.state == FileState.SKIPPED -> row
                row.index in active -> row.copy(state = FileState.MOVING, doneBytes = active.getValue(row.index))
                else -> row.copy(state = FileState.QUEUED)
            }
        },
    )
}

/**
 * Every nearby-transfer message the app shows is worded here, and only here. The engine
 * reports what happened; this says it in plain words and, where there is one, what to do.
 */
object NearbyText {
    const val GENERIC = "Something went wrong. Please try again."
    const val DIRECT_UNAVAILABLE =
        "The direct Wi-Fi link couldn't start. Turn Wi-Fi off and on, then open Receive again."
    const val DIRECT_JOIN_FAILED =
        "Couldn't join the other device's direct Wi-Fi link. Keep the devices close, check Receive is still open there, and scan again."
    const val NO_DIRECT_IN_CODE =
        "That code has no direct Wi-Fi link. Update Aether Files on the other device, open Receive again, and scan the new code."
    const val NEEDS_ANDROID_10 =
        "Nearby sends files over a direct Wi-Fi link, which needs Android 10 or newer."
    const val NEEDS_LOCAL_NETWORK =
        "Nearby needs the \"Nearby devices\" permission to reach the other phone. Allow it, or turn it on in Settings > Apps > Aether Files > Permissions."
    const val NEEDS_LOCATION =
        "Nearby needs precise Location permission to open the direct Wi-Fi link. Allow it, or turn it on in Settings > Apps > Aether Files > Permissions."
    const val NEEDS_STORAGE =
        "Nearby needs storage access to send and save files. Allow it, or turn it on in Settings > Apps > Aether Files > Permissions."

    fun missingPermission(missing: List<String>): String = when {
        missing.any { it.endsWith("ACCESS_LOCAL_NETWORK") || it.endsWith("NEARBY_WIFI_DEVICES") } -> NEEDS_LOCAL_NETWORK
        missing.any { it.endsWith("_LOCATION") } -> NEEDS_LOCATION
        else -> NEEDS_STORAGE
    }
    const val NOT_A_CODE = "That isn't a transfer code. Scan the code shown under Receive on the other device."
    const val CONNECTION_ENDED = "The connection ended before the files could be sent."
    const val NOTHING_TO_SEND = "Those items can't be sent from here. Pick files on this device's storage."
    const val BUSY_RECEIVING = "You're receiving files right now. You can send once this connection ends."
    const val REQUEST_GONE = "That request is no longer waiting. Ask them to send again."
    const val SKIP_UNSUPPORTED = "The other device needs an app update to skip single files."

    fun skipped(count: Long): String =
        if (count == 1L) "1 item couldn't be read and was left out." else "$count items couldn't be read and were left out."

    fun notOnDevice(count: Int): String =
        if (count == 1) {
            "1 item isn't on this device's storage and was left out."
        } else {
            "$count items aren't on this device's storage and were left out."
        }
}

fun friendlyFailure(kind: String?, peer: String?, receiving: Boolean): String {
    val who = peer?.trim()?.takeIf { it.isNotEmpty() } ?: "the other device"
    val lead = who.replaceFirstChar(Char::uppercaseChar)
    return when (kind) {
        "diskFull" -> if (receiving) {
            "There isn't enough space on this device. Free some space, then ask $who to send again."
        } else {
            "There isn't enough space on $who. Free some space there and send again."
        }
        "cannotSaveFile" -> if (receiving) {
            "A file couldn't be saved on this device. Check that there's room and that file access is allowed."
        } else {
            "$lead couldn't save a file. Check that it has room."
        }
        "cannotReadFile" -> if (receiving) {
            "$lead couldn't read one of the files. Ask them to pick it again."
        } else {
            "A file couldn't be read. It may have been moved or deleted. Pick it again and retry."
        }
        "fileDamaged" -> "A file kept arriving damaged. Check the storage on the receiving device, then send it again."
        "declined" -> "$lead said no."
        "busy" -> "$lead is connected to another device right now. Try again in a moment."
        "otherPhoneGone" -> "$lead isn't reachable any more. Check that it's on and nearby."
        "cannotReach" -> "Couldn't reach $who. Check that Receive is open there, then scan or tap again."
        "oldVersion" -> "$lead has an older version. Update the app on both devices."
        "tooBig" -> "That's too much to send in one go. Try fewer files at a time."
        NearbyState.FAILURE_CANCELLED -> "Cancelled."
        else -> NearbyText.GENERIC
    }
}

/** What a connection is called on screen, from the address it really used. */
fun linkName(route: String?): String? = when {
    route.isNullOrEmpty() -> null
    route.startsWith(WIFI_DIRECT_SUBNET) -> "Wi-Fi Direct"
    else -> "Same Wi-Fi"
}

internal const val WIFI_DIRECT_SUBNET = "192.168.49."

/** A batch is named after its first top-level item, plus how many files it holds. */
fun batchTitle(firstItem: String?, files: Long): String {
    val count = FileFormatters.count(files, "file")
    return if (firstItem.isNullOrBlank()) count else if (files <= 1L) firstItem else "$firstItem · $count"
}

/** The line under a connection that has ended: what finished and what didn't. */
fun NearbyState.endedLine(): String {
    val finished = batches.filter { it.state == BatchState.DONE }.sumOf { it.files }
    val left = batches.filter { it.state == BatchState.CANCELLED || it.state == BatchState.FAILED }.sumOf { it.files }
    val skipped = batches.sumOf { it.skippedFiles }
    val verb = if (isSending) "sent" else "received"
    val line = when {
        left == 0L && finished == 0L -> "Nothing was $verb."
        left == 0L -> {
            val what = if (skipped > 0) "Everything else" else "Everything"
            if (isSending) "$what was sent and verified." else "$what was received, verified and saved."
        }
        finished == 0L -> "Cancelled. ${FileFormatters.count(left, "file")} ${if (left == 1L) "wasn't" else "weren't"} $verb."
        else -> "${FileFormatters.count(left, "file")} ${if (left == 1L) "wasn't" else "weren't"} $verb. " +
            if (isSending) "What finished was verified." else "What finished was verified and saved."
    }
    return when (skipped) {
        0 -> line
        1 -> "1 file was skipped. $line"
        else -> "$skipped files were skipped. $line"
    }
}

/** What the notification says, built from the same state as the screen so the two never disagree. */
data class NearbyNote(val title: String, val text: String, val percent: Int?) {
    /** What changes the wording, as opposed to numbers creeping up while data moves. */
    val key: String get() = if ((percent ?: -1) >= 0) "$title|moving" else "$title|$text"
}

fun NearbyState.note(): NearbyNote {
    val who = peer?.trim()?.takeIf { it.isNotEmpty() } ?: "the other device"
    if (phase == NearbyPhase.RECONNECTING) return NearbyNote("Reconnecting to $who", "Waiting for the link to come back…", -1)
    val p = progress
    if (moving != null && p != null) {
        val files = if (p.totalFiles == 1L) "1 file" else "${p.doneFiles} of ${p.totalFiles} files"
        val speed = if (p.bytesPerSecond > 0) " · ${FileFormatters.formatBytes(p.bytesPerSecond)}/s" else ""
        return NearbyNote(
            if (isSending) "Sending to $who" else "Receiving from $who",
            "$files · ${FileFormatters.formatBytes(p.doneBytes)} of ${FileFormatters.formatBytes(p.totalBytes)}$speed",
            (p.fraction * 100).toInt(),
        )
    }
    if (!everConnected) {
        return when {
            !isSending && phase == NearbyPhase.WAITING ->
                NearbyNote("Ready to receive", "${who.replaceFirstChar(Char::uppercaseChar)} wants to send you files", null)
            !isSending -> NearbyNote("Ready to receive", "Waiting for a sender…", null)
            phase == NearbyPhase.STARTING -> NearbyNote("Connecting to $who", "Reaching the receiver…", null)
            phase == NearbyPhase.WAITING -> NearbyNote("Waiting for $who", "Waiting for them to accept…", null)
            else -> NearbyNote("Ready to send", "Scan the receiver's code or tap the phones together", null)
        }
    }
    val done = batches.filter { it.state == BatchState.DONE }.sumOf { it.files }
    val waiting = batches.count { it.state == BatchState.QUEUED }
    val title = "Connected to $who"
    return when {
        waiting > 0 -> NearbyNote(title, if (waiting == 1) "1 batch waiting" else "$waiting batches waiting", null)
        done > 0 -> NearbyNote(title, "${if (isSending) "Sent" else "Received"} ${FileFormatters.count(done, "file")}", null)
        else -> NearbyNote(title, if (isSending) "Ready to send" else "Ready to receive", null)
    }
}
