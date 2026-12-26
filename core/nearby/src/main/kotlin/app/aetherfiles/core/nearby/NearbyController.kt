package app.aetherfiles.core.nearby

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.media.MediaScannerConnection
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import app.aetherfiles.core.model.FileChangeNotifier
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one nearby connection, sending or receiving. Every entry point (Send in the
 * browser, Send and Receive in Transfers) goes through here, and every screen and the
 * notification show [state]. A connection outlives the screen that opened it, so files
 * can be picked in the browser and added while it stays open.
 *
 * State changes run on the main thread: a session's id is recorded in the same step
 * that opens it, so none of its events can arrive first and be dropped.
 */
@Singleton
class NearbyController @Inject internal constructor(
    @ApplicationContext private val context: Context,
    private val engine: NearbyEngine,
    private val wifiDirect: WifiDirectLink,
    private val fileChanges: FileChangeNotifier,
    private val storage: StorageRegistry,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(NearbyState())
    val state: StateFlow<NearbyState> = _state.asStateFlow()

    private val queueLock = Mutex()
    private var started = false
    private var joinedGroup = false
    private var idleTimeout: Job? = null
    private var notifiedKey = ""
    private var notifiedAtMs = 0L

    /**
     * Files the receive folder held before, so every file a connection saves, renamed ones
     * and those of batches that didn't finish included, can be told apart and indexed.
     */
    private var savedBefore: Set<String>? = null
    private val indexLock = Mutex()

    val receiveDir: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), RECEIVE_FOLDER)

    init {
        scope.launch { engine.events.collect(::onEvent) }
    }

    /** Runtime permissions that let the fast direct Wi-Fi link work; everything else works without them. */
    fun directLinkPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }.filterNot(::granted)

    /**
     * Switches the person has to turn on before a transfer can start: Wi-Fi always, and Location
     * on versions where Wi-Fi Direct needs it. Wi-Fi takes a moment to come up after being
     * turned on, so a radio still starting is waited for.
     */
    suspend fun switchesOff(): List<NearbySwitch> {
        val wifi = context.getSystemService(WifiManager::class.java)
        var tries = 0
        while (wifi?.wifiState == WifiManager.WIFI_STATE_ENABLING && tries++ < WIFI_SETTLE_TRIES) delay(WIFI_SETTLE_MS)
        val location = context.getSystemService(LocationManager::class.java)
        return buildList {
            if (wifi != null && !wifi.isWifiEnabled) add(NearbySwitch.WIFI)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                location != null && !LocationManagerCompat.isLocationEnabled(location)
            ) {
                add(NearbySwitch.LOCATION)
            }
        }
    }

    fun startReceiving() = scope.launch {
        if (_state.value.phase.isOpen) end()
        _state.value = NearbyState(role = NearbyRole.RECEIVE, phase = NearbyPhase.STARTING)
        prepare()
        receiveDir.mkdirs()
        scope.launch { indexLock.withLock { savedBefore = withContext(Dispatchers.IO) { savedFiles() } } }
        val session = attempt { engine.receive(receiveDir.path, journalDir()) } ?: return@launch
        _state.update { it.copy(session = session) }
        val tickets = attempt { engine.receiveTickets(null) } ?: return@launch
        TapToPair.serve(tickets.tapTicket)
        _state.update { it.copy(phase = NearbyPhase.READY, ticket = tickets.ticket) }
        NearbyService.start(context, _state.value.note())
        armIdleTimeout(session)
        val group = if (directLinkPermissions().isEmpty()) wifiDirect.createGroup() else null
        if (_state.value.session != session || !_state.value.phase.isOpen) {
            if (group != null) wifiDirect.removeGroup()
            return@launch
        }
        if (group == null) {
            _state.update { it.copy(directUnavailable = true) }
            return@launch
        }
        val withGroup = attempt { engine.receiveTickets(group) } ?: return@launch
        TapToPair.serve(withGroup.tapTicket)
        _state.update { if (it.session == session) it.copy(ticket = withGroup.ticket) else it }
    }

    fun answer(accept: Boolean) {
        val request = _state.value.request ?: return
        val delivered = runCatching { engine.answer(request.id, accept) }.getOrDefault(false)
        _state.update {
            when {
                !delivered -> it.copy(request = null, peer = null, phase = NearbyPhase.READY, notice = NearbyText.REQUEST_GONE)
                accept -> it.copy(request = null, phase = NearbyPhase.WAITING)
                else -> it.copy(request = null, phase = NearbyPhase.READY)
            }
        }
    }

    /**
     * Opens Send without a receiver yet: the screen then scans or taps for its code. A Receive
     * code nobody has used yet gives way; one someone is sending through doesn't.
     */
    fun prepareToSend(): Boolean {
        val current = _state.value
        if (current.busyReceiving) {
            _state.update { it.copy(notice = NearbyText.BUSY_RECEIVING) }
            return false
        }
        if (current.isSending && current.phase.isOpen) return true
        if (current.phase.isOpen) cleanUp(wasSending = false)
        _state.value = NearbyState(role = NearbyRole.SEND, phase = NearbyPhase.READY, staged = current.staged)
        return true
    }

    /** Connects to the receiver whose code was scanned or tapped. */
    fun connect(ticket: String) = scope.launch {
        prepare()
        val info = runCatching { engine.readTicket(ticket) }.getOrNull()
        if (info == null) {
            _state.update { it.copy(notice = NearbyText.NOT_A_CODE) }
            return@launch
        }
        val staged = _state.value.staged
        _state.value = NearbyState(role = NearbyRole.SEND, phase = NearbyPhase.STARTING, peer = info.name, staged = staged)
        NearbyService.start(context, _state.value.note())
        val direct = info.wifi?.takeIf { directLinkPermissions().isEmpty() }?.let { wifiDirect.join(it) }
        joinedGroup = direct != null
        if (_state.value.phase != NearbyPhase.STARTING || !_state.value.isSending) {
            cleanUp(wasSending = true)
            return@launch
        }
        val session = attempt { engine.connect(ticket, direct) } ?: return@launch
        _state.update { it.copy(session = session) }
    }

    /** Sends browser items: files, and folders with everything inside, from this device's storage. */
    fun send(entries: List<FileEntry>) = scope.launch {
        val local = entries.mapNotNull { entry -> storage.localPathOf(entry.reference)?.let { entry.name to it } }
        if (local.isEmpty()) {
            _state.update { it.copy(notice = NearbyText.NOTHING_TO_SEND) }
            return@launch
        }
        val left = entries.size - local.size
        if (!_state.value.canQueue && !_state.value.isSending && !prepareToSend()) return@launch
        if (left > 0) _state.update { it.copy(notice = NearbyText.notOnDevice(left)) }
        val files = StagedFiles(local.map { it.second }, FileFormatters.selectionTitle(local.map { it.first }))
        if (_state.value.canQueue) {
            queue(files)
        } else {
            _state.update { it.copy(staged = it.staged + files) }
        }
    }

    fun unstage(files: StagedFiles) = _state.update { it.copy(staged = it.staged - files) }

    fun cancelBatch(id: Int) {
        runCatching { engine.cancelBatch(id, _state.value.isSending) }
    }

    /** Stops everything still to come: waiting batches first, so none starts in place of the moving one. */
    fun cancelAll() {
        val state = _state.value
        val unfinished = state.unfinished.sortedBy { it.state == BatchState.MOVING }
        unfinished.forEach { runCatching { engine.cancelBatch(it.id, state.isSending) } }
    }

    fun skipFile(batch: Int, file: Int) {
        val sending = _state.value.isSending
        val done = runCatching { engine.skipFile(batch, file, sending) }.getOrDefault(false)
        if (!done && sending) _state.update { it.copy(notice = NearbyText.SKIP_UNSUPPORTED) }
    }

    /**
     * Ends the connection; the other device is told. One that never reached anyone just
     * closes, with the files it was holding, so Send and Receive show again.
     */
    fun disconnect() = scope.launch {
        val state = _state.value
        when {
            state.isSending && state.phase == NearbyPhase.READY -> _state.value = NearbyState()
            state.phase.isOpen && !state.everConnected -> {
                end()
                _state.value = NearbyState()
            }
            state.phase.isOpen -> end()
            else -> dismiss()
        }
    }

    /** Clears an ended connection off the screen. */
    fun dismiss() {
        if (!_state.value.phase.isOpen) _state.value = NearbyState()
    }

    fun clearNotice() = _state.update { it.copy(notice = null) }

    private suspend fun queue(files: StagedFiles) = queueLock.withLock {
        val result = withContext(Dispatchers.IO) { runCatching { engine.queue(files.paths) } }
        result.onSuccess { queued ->
            _state.update { state ->
                state.withQueued(files.title, queued.batches)
                    .copy(notice = if (queued.skipped > 0) NearbyText.skipped(queued.skipped) else state.notice)
            }
        }.onFailure { error ->
            _state.update { it.copy(notice = if (it.canQueue) friendlyQueueError(error) else NearbyText.CONNECTION_ENDED) }
        }
    }

    private fun friendlyQueueError(error: Throwable): String =
        if (error.message?.contains("no files") == true) NearbyText.NOTHING_TO_SEND else NearbyText.GENERIC

    private fun onEvent(event: NearbyEvent) {
        val before = _state.value
        val after = before.reduce(event, System.currentTimeMillis())
        if (after === before) return
        _state.value = after
        when (event.kind) {
            NearbyEvent.Kind.CONNECTED -> onConnected(after, event)
            NearbyEvent.Kind.COMPLETED, NearbyEvent.Kind.BATCH_FAILED -> if (!after.isSending) indexReceived()
            NearbyEvent.Kind.DISCONNECTED, NearbyEvent.Kind.FAILED -> cleanUp(after.isSending)
            else -> Unit
        }
        notify(after)
    }

    private fun onConnected(state: NearbyState, event: NearbyEvent) {
        idleTimeout?.cancel()
        if (state.isSending) {
            val staged = state.staged
            if (staged.isNotEmpty()) {
                _state.update { it.copy(staged = emptyList()) }
                scope.launch { staged.forEach { queue(it) } }
            }
        } else {
            TapToPair.serve(null)
            scope.launch { wifiDirect.removeGroupIfUnused(event.route) }
        }
    }

    /**
     * Makes newly saved files show up everywhere: in the browser at once, and in gallery and
     * music apps. The last time, when the connection closes, also forgets the folder's files.
     */
    private fun indexReceived(last: Boolean = false) = scope.launch {
        indexLock.withLock {
            val before = savedBefore ?: return@withLock
            val now = withContext(Dispatchers.IO) { savedFiles() }
            savedBefore = if (last) null else now
            val added = now - before
            if (added.isEmpty()) return@withLock
            val folders = buildSet {
                add(receiveDir.path)
                added.mapNotNullTo(this) { File(it).parent }
            }
            fileChanges.notifyChanged(folders.map { StorageReference(LocalStorageProvider.PROVIDER_ID, it) })
            MediaScannerConnection.scanFile(context, added.toTypedArray(), null, null)
        }
    }

    /** Every finished file in the receive folder; files still arriving end in [PART_SUFFIX]. */
    private fun savedFiles(): Set<String> = receiveDir.walkTopDown()
        .filter { it.isFile && !it.name.endsWith(PART_SUFFIX) }
        .mapTo(HashSet()) { it.path }

    /** Numbers creeping up go to the notification once a second; a change of wording goes at once. */
    private fun notify(state: NearbyState) {
        if (!state.phase.isOpen) return
        val note = state.note()
        val now = System.currentTimeMillis()
        if (note.key == notifiedKey && now - notifiedAtMs < NOTIFY_INTERVAL_MS) return
        notifiedKey = note.key
        notifiedAtMs = now
        NearbyService.update(context, note)
    }

    /** Receive closes itself when nobody connects for a while, so an open code doesn't drain the battery. */
    private fun armIdleTimeout(session: Long) {
        idleTimeout?.cancel()
        idleTimeout = scope.launch {
            delay(RECEIVE_IDLE_MS)
            val state = _state.value
            if (state.session == session && !state.everConnected && state.phase.isOpen) {
                end()
                _state.update { it.copy(notice = "Receive closed to save battery. Open it again when you're ready.") }
            }
        }
    }

    private fun end() {
        val sending = _state.value.isSending
        runCatching { if (sending) engine.disconnect() else engine.stopReceiving() }
        _state.update { it.copy(phase = NearbyPhase.ENDED, request = null, progress = null) }
        cleanUp(sending)
    }

    /** Lets go of everything a connection held: the service, the tap code and the Wi-Fi Direct group. */
    private fun cleanUp(wasSending: Boolean) {
        idleTimeout?.cancel()
        TapToPair.serve(null)
        NearbyService.stop(context)
        notifiedKey = ""
        if (!wasSending) {
            indexReceived(last = true)
            runCatching { engine.stopReceiving() }
            wifiDirect.removeGroup()
        } else if (joinedGroup) {
            joinedGroup = false
            wifiDirect.removeGroup()
        }
    }

    private suspend fun prepare() {
        if (started) return
        engine.start(context.filesDir.path, deviceName())
        started = true
        if (directLinkPermissions().isEmpty()) wifiDirect.removeLeftover()
    }

    /** Runs [action]; on failure the connection shows a plain message instead. */
    private inline fun <T> attempt(action: () -> T): T? = try {
        action()
    } catch (_: Exception) {
        _state.update { it.copy(phase = NearbyPhase.FAILED, error = NearbyText.GENERIC, notice = null) }
        cleanUp(_state.value.isSending)
        null
    }

    private fun journalDir(): String = File(context.filesDir, "nearby-journals").apply { mkdirs() }.path

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** The name the other device shows: the one set in Settings, else maker and model. */
    private fun deviceName(): String =
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() }
            ?: run {
                val maker = Build.MANUFACTURER.replaceFirstChar(Char::uppercaseChar)
                if (Build.MODEL.startsWith(maker, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
            }

    private companion object {
        const val RECEIVE_FOLDER = "Aether Files"
        const val PART_SUFFIX = ".nvpart"
        const val NOTIFY_INTERVAL_MS = 1_000L
        const val RECEIVE_IDLE_MS = 10 * 60_000L
        const val WIFI_SETTLE_TRIES = 30
        const val WIFI_SETTLE_MS = 100L
    }
}

/** A system switch a nearby transfer can't work without. */
enum class NearbySwitch { WIFI, LOCATION }
