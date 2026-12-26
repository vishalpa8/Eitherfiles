package app.aetherfiles.core.nearby

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

data class WifiGroup(val ssid: String, val passphrase: String, val frequency: Int)

data class TicketInfo(val name: String, val wifi: WifiGroup?)

data class ReceiveTickets(val ticket: String, val tapTicket: String)

/** One batch a queued selection was cut into, with the files it lists. */
data class QueuedBatch(val files: Long, val bytes: Long, val listed: List<ListedFile> = emptyList())

/** Batches a queued selection was cut into, and how many items couldn't be read. */
data class QueueResult(val batches: List<QueuedBatch>, val skipped: Long)

class NearbyException(message: String) : Exception(message)

/** The native transfer engine: pairing, encrypted links, batches, resume and verification. */
interface NearbyEngine {
    val events: Flow<NearbyEvent>

    fun start(dataDir: String, deviceName: String)
    fun readTicket(ticket: String): TicketInfo

    /** Opens Receive; returns the session its events carry. */
    fun receive(destDir: String, journalDir: String): Long
    fun receiveTickets(wifi: WifiGroup?): ReceiveTickets
    fun answer(request: Long, accept: Boolean): Boolean
    fun disconnectReceiving(session: Long? = null)
    fun stopReceiving(session: Long? = null)

    /** Connects to the receiver in [ticket]; returns the session its events carry. */
    fun connect(ticket: String, directAddress: String?): Long
    fun queue(paths: List<String>, session: Long? = null): QueueResult
    fun disconnect(session: Long? = null)
    fun cancelBatch(batch: Int, sending: Boolean, session: Long? = null): Boolean

    /** Leaves one file of a batch out; false when the other device's version can't. */
    fun skipFile(batch: Int, file: Int, sending: Boolean, session: Long? = null): Boolean
}

/** Talks to the Rust engine through [NearbyNative], one JSON command at a time. */
@Singleton
internal class NativeNearbyEngine @Inject constructor() : NearbyEngine {
    private val _events = MutableSharedFlow<NearbyEvent>(extraBufferCapacity = EVENT_BUFFER)
    override val events: SharedFlow<NearbyEvent> = _events

    private val pump by lazy {
        Thread({
            while (!Thread.currentThread().isInterrupted) {
                val raw = NearbyNative.nextEvent() ?: break
                val event = parseEvent(raw) ?: continue
                // Waits for a slow collector instead of dropping: a lost "completed" would leave a batch hanging.
                runBlocking { _events.emit(event) }
            }
        }, "nearby-events").apply {
            isDaemon = true
            start()
        }
    }

    override fun start(dataDir: String, deviceName: String) {
        call("start", JSONObject().put("dataDir", dataDir).put("name", deviceName))
        pump
    }

    override fun readTicket(ticket: String): TicketInfo {
        val result = call("readTicket", JSONObject().put("ticket", ticket))
        return TicketInfo(result.getString("name"), result.optJSONObject("wifi")?.toWifiGroup())
    }

    override fun receive(destDir: String, journalDir: String): Long =
        call("receive", JSONObject().put("destDir", destDir).put("journalDir", journalDir)).getLong("session")

    override fun receiveTickets(wifi: WifiGroup?): ReceiveTickets {
        val args = JSONObject().put("wifi", wifi?.let {
            JSONObject().put("ssid", it.ssid).put("passphrase", it.passphrase).put("frequency", it.frequency)
        } ?: JSONObject.NULL)
        val result = call("receiveTickets", args)
        return ReceiveTickets(result.getString("ticket"), result.getString("tapTicket"))
    }

    override fun answer(request: Long, accept: Boolean): Boolean =
        call("answer", JSONObject().put("request", request).put("accept", accept)).optBoolean("delivered")

    override fun disconnectReceiving(session: Long?) {
        call("disconnectReceiving", JSONObject().apply { if (session != null) put("session", session) })
    }

    override fun stopReceiving(session: Long?) {
        call("stopReceiving", JSONObject().apply { if (session != null) put("session", session) })
    }

    override fun connect(ticket: String, directAddress: String?): Long =
        call("connect", JSONObject().put("ticket", ticket).put("directAddress", directAddress ?: JSONObject.NULL))
            .getLong("session")

    override fun queue(paths: List<String>, session: Long?): QueueResult {
        val args = JSONObject().put("paths", JSONArray(paths)).apply {
            if (session != null) put("session", session)
        }
        val result = call("queue", args)
        val batches = result.getJSONArray("batches")
        return QueueResult(
            batches = List(batches.length()) { i ->
                val batch = batches.getJSONObject(i)
                QueuedBatch(batch.getLong("files"), batch.getLong("bytes"), batch.optJSONArray("listed").toListed())
            },
            skipped = result.optLong("skipped"),
        )
    }

    override fun disconnect(session: Long?) {
        call("disconnect", JSONObject().apply { if (session != null) put("session", session) })
    }

    override fun cancelBatch(batch: Int, sending: Boolean, session: Long?): Boolean =
        call(
            "cancelBatch",
            JSONObject().put("batch", batch).put("sending", sending).apply {
                if (session != null) put("session", session)
            },
        ).optBoolean("done")

    override fun skipFile(batch: Int, file: Int, sending: Boolean, session: Long?): Boolean =
        call(
            "skipFile",
            JSONObject().put("batch", batch).put("file", file).put("sending", sending).apply {
                if (session != null) put("session", session)
            },
        ).optBoolean("done")

    private fun call(method: String, args: JSONObject = JSONObject()): JSONObject {
        val raw = NearbyNative.call(method, args.toString())
            ?: throw NearbyException("The transfer engine returned no response for $method.")
        val result = JSONObject(raw)
        if (result.has("error")) throw NearbyException(result.getString("error"))
        return result
    }

    private fun JSONObject.toWifiGroup() = WifiGroup(getString("ssid"), getString("passphrase"), getInt("frequency"))

    private fun parseEvent(text: String): NearbyEvent? = runCatching {
        val json = JSONObject(text)
        val kind = NearbyEvent.Kind.fromWire(json.getString("kind")) ?: return null
        val active = json.optJSONArray("active")
        NearbyEvent(
            session = json.getLong("session"),
            kind = kind,
            text = json.optStringOrNull("text"),
            code = json.optStringOrNull("code"),
            route = json.optStringOrNull("route"),
            failure = json.optStringOrNull("failure"),
            request = if (json.has("request")) json.getLong("request") else null,
            batch = if (json.has("batch")) json.getInt("batch") else null,
            doneBytes = json.optLong("doneBytes"),
            totalBytes = json.optLong("totalBytes"),
            doneFiles = json.optLong("doneFiles"),
            totalFiles = json.optLong("totalFiles"),
            listed = json.optJSONArray("files").toListed(),
            active = if (active == null) {
                emptyList()
            } else {
                List(active.length()) { i -> active.getJSONArray(i).let { it.getInt(0) to it.getLong(1) } }
            },
            finished = json.optJSONArray("finished").toInts(),
            skipped = json.optJSONArray("skipped").toInts(),
        )
    }.getOrNull()

    private fun JSONObject.optStringOrNull(name: String): String? = if (has(name) && !isNull(name)) getString(name) else null

    private fun JSONArray?.toListed(): List<ListedFile> =
        if (this == null) emptyList() else List(length()) { i -> getJSONObject(i).let { ListedFile(it.getString("path"), it.getLong("size")) } }

    private fun JSONArray?.toInts(): List<Int> = if (this == null) emptyList() else List(length(), ::getInt)

    private companion object {
        const val EVENT_BUFFER = 256
    }
}

/** The Rust library's two entry points. */
internal object NearbyNative {
    init {
        System.loadLibrary("aether_nearby")
    }

    /** Runs one command; always returns a JSON object, `{"error": ...}` when it failed. */
    @JvmStatic
    external fun call(method: String, args: String): String?

    /** Blocks until the engine has an event and returns it as JSON. */
    @JvmStatic
    external fun nextEvent(): String?
}
