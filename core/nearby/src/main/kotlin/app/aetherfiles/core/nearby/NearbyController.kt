package app.aetherfiles.core.nearby

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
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
import app.aetherfiles.core.model.runSuspendCatching
import app.aetherfiles.core.storage.StorageRegistry
import app.aetherfiles.core.storage.hasFilePath
import app.aetherfiles.core.storage.local.LocalStorageProvider
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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
    private val startLock = Mutex()
    private var started = false
    private var joinedGroup = false

    /** The Wi-Fi Direct group the open connection runs over, to bring back if it drops mid-transfer. */
    private var directGroup: WifiGroup? = null
    private var healJob: Job? = null
    private var setupJob: Job? = null
    private var attemptId = 0L
    private var idleTimeout: Job? = null
    private var notifiedKey = ""
    private var notifiedAtMs = 0L

    /**
     * Files the receive folder held before, so every file a connection saves, renamed ones
     * and those of batches that didn't finish included, can be told apart and indexed.
     */
    private var savedBefore: Set<String>? = null
    private var savedBeforeSession: Long = 0L
    private var savedBeforeJob: Job? = null
    private val indexLock = Mutex()

    val receiveDir: File
        get() = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), RECEIVE_FOLDER)

    init {
        scope.launch { engine.events.collect(::onEvent) }
    }

    /**
     * Runtime permissions nothing works without: Android 17+ blocks all local-network traffic until
     * granted, and before Android 11 files can't be read for sending or saved into Download without
     * storage access.
     */
    fun requiredPermissions(): List<String> = (
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.CINNAMON_BUN -> listOf(Manifest.permission.ACCESS_LOCAL_NETWORK)
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R ->
                listOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            else -> emptyList()
        }.filterNot(::granted) + directLinkPermissions()
        ).distinct()

    /** Reports what's missing instead of starting a connection that can only fail. */
    private fun blockedByPermissions(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _state.update { it.copy(notice = NearbyText.NEEDS_ANDROID_10) }
            return true
        }
        val missing = requiredPermissions()
        if (missing.isEmpty()) return false
        _state.update { it.copy(notice = NearbyText.missingPermission(missing)) }
        return true
    }

    /**
     * Runtime permissions the Wi-Fi Direct link needs; files go over nothing else. Android 8 and 9
     * can't name a group, so Nearby isn't available there at all.
     */
    fun directLinkPermissions(): List<String> =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> emptyList()
            else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        }.filterNot(::granted)

    /**
     * Switches the person has to turn on before a transfer can start: Wi-Fi always, and Location
     * on versions where Wi-Fi Direct needs it (when Location permission is granted). Wi-Fi takes a
     * moment to come up after being turned on, so a radio still starting is waited for.
     */
    suspend fun switchesOff(): List<NearbySwitch> {
        val wifi = context.getSystemService(WifiManager::class.java)
        var tries = 0
        while (wifi?.wifiState == WifiManager.WIFI_STATE_ENABLING && tries++ < WIFI_SETTLE_TRIES) delay(WIFI_SETTLE_MS)
        val location = context.getSystemService(LocationManager::class.java)
        return buildList {
            if (wifi != null && !wifi.isWifiEnabled) add(NearbySwitch.WIFI)
            if (Build.VERSION.SDK_INT in Build.VERSION_CODES.Q until Build.VERSION_CODES.TIRAMISU &&
                directLinkPermissions().isEmpty() &&
                location != null && !LocationManagerCompat.isLocationEnabled(location)
            ) {
                add(NearbySwitch.LOCATION)
            }
        }
    }

    /** Returns true if at least one selected entry resides on local device storage. */
    fun hasLocalEntries(entries: List<FileEntry>): Boolean =
        entries.any { it.reference.hasFilePath }

    fun startReceiving(): Job {
        if (blockedByPermissions()) return Job().apply { complete() }
        // Ended before this attempt is numbered: end() cancels the setup job and moves the attempt on,
        // which from inside the new job would cancel the new attempt itself.
        if (_state.value.phase.isOpen) end()
        setupJob?.cancel()
        val myAttempt = ++attemptId
        val job = scope.launch {
            _state.value = NearbyState(role = NearbyRole.RECEIVE, phase = NearbyPhase.STARTING)
            attempt(myAttempt) { prepare() } ?: return@launch
            val dir = receiveDir
            val journals = attempt(myAttempt) {
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    journalDir()
                }
            } ?: return@launch
            val session = attempt(myAttempt) {
                openSession({ engine.receive(dir.path, journals) }) { engine.stopReceiving(it) }
            } ?: return@launch
            if (attemptId != myAttempt) {
                withContext(Dispatchers.IO) { runCatching { engine.stopReceiving(session) } }
                return@launch
            }
            _state.update { it.copy(session = session) }
            savedBeforeJob?.cancel()
            savedBeforeJob = scope.launch {
                indexLock.withLock {
                    val files = withContext(Dispatchers.IO) { savedFiles() }
                    if (_state.value.session == session) {
                        savedBefore = files
                        savedBeforeSession = session
                    }
                }
            }
            // Files only ever travel over this phone's own Wi-Fi Direct group, so the code is shown once
            // the group is up, and carries its details for the sender to join.
            val group = wifiDirect.createGroup()
            if (attemptId != myAttempt || _state.value.session != session || !_state.value.phase.isOpen) {
                if (group != null) wifiDirect.removeGroup()
                return@launch
            }
            if (group == null) {
                _state.update { it.copy(phase = NearbyPhase.FAILED, error = NearbyText.DIRECT_UNAVAILABLE, notice = null) }
                cleanUp(wasSending = false, session = session)
                return@launch
            }
            directGroup = group
            val tickets = attempt(myAttempt) {
                withContext(Dispatchers.IO) { engine.receiveTickets(group) }
            } ?: return@launch
            if (attemptId != myAttempt || _state.value.session != session) return@launch
            TapToPair.serve(tickets.tapTicket)
            _state.update { it.copy(phase = NearbyPhase.READY, ticket = tickets.ticket) }
            NearbyService.start(context, _state.value.note())
            armIdleTimeout(session)
        }
        setupJob = job
        return job
    }

    fun answer(accept: Boolean) {
        val request = _state.value.request ?: return
        val delivered = runCatching { engine.answer(request.id, accept) }.getOrDefault(false)
        _state.update {
            when {
                !delivered -> it.copy(request = null, peer = null, phase = NearbyPhase.READY, notice = NearbyText.REQUEST_GONE)
                accept -> it.copy(request = null, phase = NearbyPhase.WAITING)
                else -> it.copy(request = null, peer = null, phase = NearbyPhase.READY)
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
        if (current.phase.isOpen) {
            setupJob?.cancel()
            attemptId++
            cleanUp(wasSending = false, session = current.session)
        }
        _state.value = NearbyState(role = NearbyRole.SEND, phase = NearbyPhase.READY, staged = current.staged)
        return true
    }

    /** Connects to the receiver whose code was scanned or tapped. */
    fun connect(ticket: String): Job {
        val current = _state.value
        if (current.isSending && (current.phase == NearbyPhase.STARTING || current.phase == NearbyPhase.WAITING || current.phase == NearbyPhase.CONNECTED)) {
            return setupJob ?: scope.launch {}
        }
        setupJob?.cancel()
        val myAttempt = ++attemptId
        val job = scope.launch {
            if (blockedByPermissions()) return@launch
            attempt(myAttempt) { prepare() } ?: return@launch
            val info = withContext(Dispatchers.IO) { runSuspendCatching { engine.readTicket(ticket) } }.getOrNull()
            if (info == null) {
                if (attemptId == myAttempt) {
                    _state.update { it.copy(notice = NearbyText.NOT_A_CODE) }
                }
                return@launch
            }
            if (attemptId != myAttempt) return@launch
            // Files only ever travel over the receiver's Wi-Fi Direct group, never the router.
            val wifi = info.wifi
            if (wifi == null) {
                _state.update { it.copy(notice = NearbyText.NO_DIRECT_IN_CODE) }
                return@launch
            }
            val staged = _state.value.staged
            _state.value = NearbyState(role = NearbyRole.SEND, phase = NearbyPhase.STARTING, peer = info.name, staged = staged)
            NearbyService.start(context, _state.value.note())
            val direct = wifiDirect.join(wifi)
            joinedGroup = direct != null
            if (attemptId != myAttempt || _state.value.phase != NearbyPhase.STARTING || !_state.value.isSending) {
                if (joinedGroup) {
                    joinedGroup = false
                    wifiDirect.removeGroup()
                }
                return@launch
            }
            if (direct == null) {
                _state.update { it.copy(phase = NearbyPhase.FAILED, error = NearbyText.DIRECT_JOIN_FAILED, notice = null) }
                cleanUp(wasSending = true, session = 0L)
                return@launch
            }
            directGroup = wifi
            val session = attempt(myAttempt) {
                openSession({ engine.connect(ticket, direct) }) { engine.disconnect(it) }
            } ?: return@launch
            if (attemptId != myAttempt) {
                withContext(Dispatchers.IO) { runCatching { engine.disconnect(session) } }
                return@launch
            }
            _state.update { it.copy(session = session) }
        }
        setupJob = job
        return job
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
        val current = _state.value
        if (current.canQueue) {
            queue(files, current.session)
        } else {
            _state.update { it.copy(staged = it.staged + files) }
        }
    }

    fun unstage(files: StagedFiles) = _state.update { it.copy(staged = it.staged - files) }

    fun cancelBatch(id: Int) {
        val current = _state.value
        runCatching { engine.cancelBatch(id, current.isSending, current.session) }
    }

    /** Stops everything still to come: waiting batches first, so none starts in place of the moving one. */
    fun cancelAll() {
        val current = _state.value
        val unfinished = current.unfinished.sortedBy { it.state == BatchState.MOVING }
        unfinished.forEach { runCatching { engine.cancelBatch(it.id, current.isSending, current.session) } }
    }

    fun skipFile(batch: Int, file: Int) {
        val current = _state.value
        val sending = current.isSending
        val done = runCatching { engine.skipFile(batch, file, sending, current.session) }.getOrDefault(false)
        if (!done && sending) _state.update { it.copy(notice = NearbyText.SKIP_UNSUPPORTED) }
    }

    /**
     * Ends the connection; the other device is told. One that never reached anyone just
     * closes, with the files it was holding, so Send and Receive show again.
     */
    fun disconnect() = scope.launch {
        val state = _state.value
        when {
            state.isSending && state.phase == NearbyPhase.READY -> {
                setupJob?.cancel()
                attemptId++
                _state.value = NearbyState()
            }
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

    private suspend fun queue(files: StagedFiles, session: Long) = queueLock.withLock {
        if (_state.value.session != session || !_state.value.canQueue) {
            _state.update { it.copy(notice = NearbyText.CONNECTION_ENDED) }
            return@withLock
        }
        val result = withContext(Dispatchers.IO) { runSuspendCatching { engine.queue(files.paths, session) } }
        result.onSuccess { queued ->
            _state.update { state ->
                if (state.session != session) return@update state
                state.withQueued(files.title, queued.batches)
                    .copy(notice = if (queued.skipped > 0) NearbyText.skipped(queued.skipped) else state.notice)
            }
        }.onFailure { error ->
            _state.update {
                if (it.session != session) it
                else it.copy(notice = if (it.canQueue) friendlyQueueError(error) else NearbyText.CONNECTION_ENDED)
            }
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
            NearbyEvent.Kind.CONNECTED -> {
                healJob?.cancel()
                onConnected(after, event)
            }
            NearbyEvent.Kind.CONNECTION_LOST -> if (after.phase == NearbyPhase.RECONNECTING) healLink(after.session, after.isSending)
            NearbyEvent.Kind.COMPLETED, NearbyEvent.Kind.BATCH_FAILED -> if (!after.isSending) indexReceived(session = after.session)
            NearbyEvent.Kind.DISCONNECTED, NearbyEvent.Kind.FAILED -> cleanUp(after.isSending, session = after.session)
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
                val session = state.session
                scope.launch { staged.forEach { queue(it, session) } }
            }
        } else {
            TapToPair.serve(null)
            scope.launch { wifiDirect.removeGroupIfUnused(event.route) }
        }
    }

    /**
     * A dropped connection resumes on its own from the last byte saved, as long as the link comes back
     * while the engine keeps trying. When the Wi-Fi Direct group itself went down (the radio reset, or
     * the phones drifted apart for a moment), it is brought back: the receiver re-creates it under the
     * same name and the sender joins it again.
     */
    private fun healLink(session: Long, sending: Boolean) {
        val group = directGroup ?: return
        if (healJob?.isActive == true) return
        healJob = scope.launch {
            // A brief hiccup usually mends itself; touching the radio too early would only slow that down.
            delay(HEAL_FIRST_CHECK_MS)
            while (true) {
                val state = _state.value
                if (state.session != session || state.phase != NearbyPhase.RECONNECTING || directGroup != group) return@launch
                if (!wifiDirect.isIn(group)) {
                    if (sending) {
                        if (wifiDirect.join(group) != null) joinedGroup = true
                    } else {
                        wifiDirect.recreate(group)
                    }
                }
                delay(HEAL_RETRY_MS)
            }
        }
    }

    /**
     * Makes newly saved files show up everywhere: in the browser at once, and in gallery and
     * music apps. The last time, when the connection closes, also forgets the folder's files.
     */
    private fun indexReceived(session: Long, last: Boolean = false) = scope.launch {
        savedBeforeJob?.join()
        indexLock.withLock {
            if (savedBeforeSession != session) return@withLock
            val before = savedBefore ?: return@withLock
            val now = withContext(Dispatchers.IO) { savedFiles() }
            if (last) {
                savedBefore = null
                savedBeforeSession = 0L
            } else {
                savedBefore = now
            }
            val added = now - before
            if (added.isEmpty()) return@withLock
            val folders = buildSet {
                add(receiveDir.path)
                added.mapNotNullTo(this) { File(it).parent }
            }
            fileChanges.notifyChanged(folders.map { StorageReference(LocalStorageProvider.PROVIDER_ID, it) })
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
        setupJob?.cancel()
        attemptId++
        val current = _state.value
        val sending = current.isSending
        val session = current.session
        val hadConnection = current.everConnected
        _state.update {
            it.copy(
                phase = NearbyPhase.ENDED,
                batches = it.cancelUnfinished(),
                request = null,
                progress = null,
            )
        }
        scope.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    if (sending) engine.disconnect(session) else engine.stopReceiving(session)
                }
            }
            if (hadConnection) {
                // Give the Bye packet a brief moment to flush over TCP before tearing down Wi-Fi Direct.
                delay(BYE_FLUSH_MS)
            }
            cleanUp(wasSending = sending, session = session)
        }
    }

    /** Lets go of everything a connection held: the service, the tap code and the Wi-Fi Direct group. */
    private fun cleanUp(wasSending: Boolean, session: Long) {
        // Ignore cleanup for an older session if a newer session is already open.
        val current = _state.value
        if (current.phase.isOpen && current.session != 0L && current.session != session) return
        idleTimeout?.cancel()
        healJob?.cancel()
        directGroup = null
        TapToPair.serve(null)
        NearbyService.stop(context)
        notifiedKey = ""
        if (!wasSending) {
            indexReceived(session = session, last = true)
            scope.launch(Dispatchers.IO) { runCatching { engine.stopReceiving(session) } }
            wifiDirect.removeGroup()
        } else if (joinedGroup) {
            joinedGroup = false
            wifiDirect.removeGroup()
        }
    }

    private suspend fun prepare() {
        startLock.withLock {
            if (started) return
            val identityDir = withContext(Dispatchers.IO) {
                val noBackup = context.noBackupFilesDir.apply { mkdirs() }
                // Migrate any legacy identity.bin out of backed-up filesDir.
                val legacy = File(context.filesDir, "identity.bin")
                val target = File(noBackup, "identity.bin")
                if (legacy.exists() && !target.exists()) {
                    runCatching { legacy.copyTo(target, overwrite = false); legacy.delete() }
                }
                noBackup.path
            }
            val name = deviceName()
            withContext(Dispatchers.IO) { engine.start(identityDir, name) }
            started = true
            if (directLinkPermissions().isEmpty()) wifiDirect.removeLeftover()
        }
    }

    /** Runs [action]; on failure the connection shows a plain message instead. */
    /**
     * Opens a native session even if the attempt is cancelled meanwhile, and closes one opened for
     * nobody: otherwise it would keep listening, or keep asking the receiver to accept a sender with no screen.
     */
    private suspend fun openSession(open: () -> Long, close: (Long) -> Unit): Long {
        var opened: Long? = null
        try {
            return withContext(NonCancellable + Dispatchers.IO) { open().also { opened = it } }
        } catch (cancel: CancellationException) {
            opened?.let { session -> withContext(NonCancellable + Dispatchers.IO) { runCatching { close(session) } } }
            throw cancel
        }
    }

    private suspend inline fun <T> attempt(myAttempt: Long, action: () -> T): T? = try {
        action()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        if (attemptId == myAttempt) {
            val current = _state.value
            _state.update { it.copy(phase = NearbyPhase.FAILED, error = NearbyText.GENERIC, notice = null) }
            cleanUp(wasSending = current.isSending, session = current.session)
        }
        null
    }

    private fun journalDir(): String = File(context.noBackupFilesDir, "nearby-journals").apply { mkdirs() }.path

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
        const val BYE_FLUSH_MS = 350L
        const val HEAL_FIRST_CHECK_MS = 3_000L
        const val HEAL_RETRY_MS = 5_000L
        const val WIFI_SETTLE_TRIES = 30
        const val WIFI_SETTLE_MS = 100L
    }
}

/** A system switch a nearby transfer can't work without. */
enum class NearbySwitch { WIFI, LOCATION }
