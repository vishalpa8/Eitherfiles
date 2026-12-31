package app.aetherfiles.feature.transfers.nearby

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherQrCode
import app.aetherfiles.core.designsystem.components.AetherStatusChip
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.nearby.BatchFile
import app.aetherfiles.core.nearby.BatchState
import app.aetherfiles.core.nearby.NearbyBatch
import app.aetherfiles.core.nearby.NearbyPhase
import app.aetherfiles.core.nearby.NearbyState
import app.aetherfiles.core.nearby.NearbySwitch
import app.aetherfiles.core.nearby.NearbyText
import app.aetherfiles.core.nearby.StagedFiles
import app.aetherfiles.core.nearby.TapToPair
import app.aetherfiles.core.nearby.endedLine
import app.aetherfiles.core.nearby.note
import kotlinx.coroutines.launch

/** The nearby connection as the Transfers tab shows it: its state and everything the cards can do. */
internal class NearbyUi(
    val state: NearbyState,
    val activity: Activity?,
    val send: () -> Unit,
    val receive: () -> Unit,
    val scan: () -> Unit,
    val stop: () -> Unit,
    val done: () -> Unit,
    val unstage: (StagedFiles) -> Unit,
    val cancelBatch: (NearbyBatch) -> Unit,
    val cancelAll: () -> Unit,
    val skipFile: (NearbyBatch, BatchFile) -> Unit,
    val pickFiles: () -> Unit,
    val openFolder: () -> Unit,
)

/** A question asked before something that can't be undone. */
private class Confirm(val title: String, val text: String, val action: String, val run: () -> Unit)

/**
 * Runs the nearby connection for the Transfers tab: what [entry] asked for, the permission and
 * switch checks before anything starts, tapping phones, and the dialogs that need an answer.
 */
@Composable
internal fun rememberNearbyUi(
    entry: NearbyEntry,
    onEntryHandled: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenFolder: (StorageReference) -> Unit,
    snackbar: SnackbarHostState,
    viewModel: NearbyViewModel,
): NearbyUi {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()

    // Before a transfer starts: the required permissions (local network on Android 17+, storage
    // before Android 11) and the direct Wi-Fi link's permission (Wi-Fi works without it) are asked
    // for, then Wi-Fi, and Location where Wi-Fi Direct needs it, have to be on.
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    var afterSettings by remember { mutableStateOf<(() -> Unit)?>(null) }
    var switchPrompt by remember { mutableStateOf<Pair<NearbySwitch, () -> Unit>?>(null) }
    fun checkSwitches(action: () -> Unit) {
        scope.launch {
            val off = viewModel.switchesOff().firstOrNull()
            if (off == null) action() else switchPrompt = off to action
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val action = afterPermission
        afterPermission = null
        val stillMissing = viewModel.requiredPermissions()
        if (stillMissing.isNotEmpty()) {
            scope.launch { snackbar.showSnackbar(NearbyText.missingPermission(stillMissing)) }
        } else {
            action?.let(::checkSwitches)
        }
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        afterSettings?.let(::checkSwitches)
        afterSettings = null
    }
    fun whenReady(action: () -> Unit) {
        val missing = viewModel.requiredPermissions() + viewModel.directLinkPermissions()
        if (missing.isEmpty()) {
            checkSwitches(action)
        } else {
            afterPermission = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    val scan: () -> Unit = {
        if (activity is ComponentActivity) {
            scope.launch {
                when (val result = scanCode(activity)) {
                    is ScanResult.Code -> viewModel.connect(result.value)
                    ScanResult.Closed -> Unit
                    is ScanResult.Failed -> snackbar.showSnackbar(result.message)
                }
            }
        }
    }
    // Send goes straight to the scanner unless a receiver is already connected.
    val send: () -> Unit = {
        if (viewModel.prepareToSend()) {
            whenReady {
                val now = viewModel.state.value
                if (now.isSending && now.phase == NearbyPhase.READY) scan()
            }
        }
    }
    val receive: () -> Unit = { whenReady(viewModel::startReceiving) }

    LaunchedEffect(entry) {
        when (entry) {
            NearbyEntry.RECEIVE -> receive()
            NearbyEntry.SEND -> send()
            NearbyEntry.VIEW -> Unit
        }
        if (entry != NearbyEntry.VIEW) onEntryHandled()
    }

    LaunchedEffect(state.notice) {
        val notice = state.notice ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(notice)
        } finally {
            viewModel.clearNotice()
        }
    }

    // Tapping works while Send waits for a receiver; reader mode stops whenever the app is paused.
    val tapReader = activity?.takeIf { state.isSending && state.phase == NearbyPhase.READY }
    LifecycleResumeEffect(tapReader) {
        // The NFC reader calls back on a binder thread; the controller's state is only changed on the main thread.
        tapReader?.let { reader -> TapToPair.startReading(reader) { ticket -> reader.runOnUiThread { viewModel.connect(ticket) } } }
        onPauseOrDispose { tapReader?.let(TapToPair::stopReading) }
    }

    var confirm by remember { mutableStateOf<Confirm?>(null) }
    val who = state.peer ?: "the other device"
    val stop: () -> Unit = {
        val live = state.phase == NearbyPhase.CONNECTED || state.phase == NearbyPhase.RECONNECTING
        if (live && state.unfinished.isNotEmpty()) {
            confirm = Confirm(
                title = "Disconnect from $who?",
                text = if (state.isSending) {
                    "Files that haven't finished won't be sent. What was already sent stays on $who."
                } else {
                    "Files that haven't finished won't be saved. What already arrived stays in Download/Aether Files."
                },
                action = "Disconnect",
                run = viewModel::disconnect,
            )
        } else {
            viewModel.disconnect()
        }
    }
    val cancelBatch: (NearbyBatch) -> Unit = { batch ->
        if (batch.state == BatchState.MOVING) {
            confirm = Confirm(
                title = "Cancel ${batch.title}?",
                text = "Files of it that already finished stay. The rest ${if (state.isSending) "won't be sent" else "won't be saved"}.",
                action = "Cancel it",
                run = { viewModel.cancelBatch(batch.id) },
            )
        } else {
            viewModel.cancelBatch(batch.id)
        }
    }
    val cancelAll: () -> Unit = {
        val count = state.unfinished.size
        confirm = Confirm(
            title = if (state.isSending) "Cancel everything left to send?" else "Cancel everything left to receive?",
            text = "$count batches stop. Files that already finished stay, and you stay connected.",
            action = "Cancel all",
            run = viewModel::cancelAll,
        )
    }
    val skipFile: (NearbyBatch, BatchFile) -> Unit = { batch, file ->
        confirm = Confirm(
            title = "Skip ${file.name}?",
            text = "It ${if (state.isSending) "won't be sent" else "won't be saved"}. The other files carry on.",
            action = "Skip",
            run = { viewModel.skipFile(batch.id, file.index) },
        )
    }

    LaunchedEffect(state.phase.isOpen, state.unfinished.isEmpty()) {
        if (!state.phase.isOpen || state.unfinished.isEmpty()) confirm = null
    }
    confirm?.let { question ->
        val palette = AetherTheme.palette
        AetherDialog(
            onDismissRequest = { confirm = null },
            title = { Text(question.title, color = palette.inkPrimary) },
            text = { Text(question.text, color = palette.inkSecondary) },
            confirmButton = {
                AetherButton(
                    onClick = {
                        confirm = null
                        question.run()
                    },
                ) { Text(question.action) }
            },
            dismissButton = { AetherCancelButton(onClick = { confirm = null }, label = "Keep going") },
        )
    }

    // Asked until answered: dismissing by accident would leave the sender waiting with no answer.
    state.request?.let { request ->
        val palette = AetherTheme.palette
        AetherDialog(
            onDismissRequest = {},
            title = { Text("Accept files from ${request.from}?", color = palette.inkPrimary) },
            text = {
                Text(
                    text = request.code?.let { "Check that ${request.from} shows the code $it." }
                        ?: "${request.from} wants to send you files.",
                    color = palette.inkSecondary,
                )
            },
            confirmButton = { AetherButton(onClick = { viewModel.answer(true) }) { Text("Accept") } },
            dismissButton = { AetherCancelButton(onClick = { viewModel.answer(false) }, label = "Decline") },
        )
    }

    switchPrompt?.let { (switch, action) ->
        val palette = AetherTheme.palette
        AetherDialog(
            onDismissRequest = { switchPrompt = null },
            title = { Text(if (switch == NearbySwitch.WIFI) "Turn on Wi-Fi" else "Turn on Location", color = palette.inkPrimary) },
            text = {
                Text(
                    text = if (switch == NearbySwitch.WIFI) {
                        "Wi-Fi is off. Nearby transfers need it to send and receive."
                    } else {
                        "This Android version needs Location on to connect devices. It's never used to find where you are."
                    },
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherButton(
                    onClick = {
                        switchPrompt = null
                        afterSettings = action
                        val primary = switch.settingsIntent()
                        val launched = try {
                            settingsLauncher.launch(primary)
                            true
                        } catch (_: ActivityNotFoundException) {
                            val fallback = switch.fallbackSettingsIntent()
                            try {
                                settingsLauncher.launch(fallback)
                                true
                            } catch (_: ActivityNotFoundException) {
                                false
                            }
                        }
                        if (!launched) {
                            afterSettings = null
                            scope.launch {
                                snackbar.showSnackbar("Open your device settings to turn it on, then try again.")
                            }
                        }
                    },
                ) { Text("Turn on") }
            },
            dismissButton = { AetherCancelButton(onClick = { switchPrompt = null }, label = "Not now") },
        )
    }

    return NearbyUi(
        state = state,
        activity = activity,
        send = send,
        receive = receive,
        scan = { whenReady(scan) },
        stop = stop,
        done = viewModel::dismiss,
        unstage = viewModel::unstage,
        cancelBatch = cancelBatch,
        cancelAll = cancelAll,
        skipFile = skipFile,
        pickFiles = onPickFiles,
        openFolder = { onOpenFolder(viewModel.receiveFolder) },
    )
}

private fun NearbySwitch.settingsIntent(): Intent = when (this) {
    NearbySwitch.WIFI -> Intent(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS,
    )
    NearbySwitch.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
}

private fun NearbySwitch.fallbackSettingsIntent(): Intent = when (this) {
    NearbySwitch.WIFI -> Intent(Settings.ACTION_WIFI_SETTINGS)
    NearbySwitch.LOCATION -> Intent(Settings.ACTION_SETTINGS)
}

/** The top of the Transfers tab: Send and Receive, or the connection they opened. */
internal fun LazyListScope.nearbyItems(ui: NearbyUi) {
    val state = ui.state
    when (state.phase) {
        NearbyPhase.IDLE -> item(key = "nearby_start") { StartCard(onSend = ui.send, onReceive = ui.receive) }
        NearbyPhase.READY, NearbyPhase.STARTING, NearbyPhase.WAITING -> when {
            state.isSending && state.phase == NearbyPhase.READY -> {
                item(key = "nearby_staged") { StagedCard(staged = state.staged, onAdd = ui.pickFiles, onRemove = ui.unstage) }
                item(key = "nearby_connect") { ConnectCard(activity = ui.activity, onScan = ui.scan, onCancel = ui.stop) }
            }
            !state.isSending && state.phase != NearbyPhase.WAITING -> item(key = "nearby_code") {
                ReceiveCodeCard(state = state, activity = ui.activity, onOpenFolder = ui.openFolder, onStop = ui.stop)
            }
            else -> item(key = "nearby_connecting") { ConnectingCard(state = state, onCancel = ui.stop) }
        }
        NearbyPhase.CONNECTED, NearbyPhase.RECONNECTING -> item(key = "nearby_live") {
            LiveCard(
                state = state,
                onAddFiles = ui.pickFiles,
                onOpenFolder = ui.openFolder,
                onCancelAll = ui.cancelAll,
                onDisconnect = ui.stop,
            )
        }
        NearbyPhase.ENDED, NearbyPhase.FAILED -> item(key = "nearby_ended") {
            EndedCard(state = state, onDone = ui.done, onAgain = if (state.isSending) ui.send else ui.receive)
        }
    }
}

/** What the open connection is doing, in a few words, for the tab's subtitle. */
internal fun NearbyState.statusLine(): String? = when (phase) {
    NearbyPhase.IDLE -> null
    NearbyPhase.STARTING -> if (isSending) "Connecting…" else "Opening…"
    NearbyPhase.READY -> if (isSending) "Scan or tap to connect" else "Waiting for a sender"
    NearbyPhase.WAITING -> if (isSending) "Waiting for approval" else "Someone wants to connect"
    NearbyPhase.CONNECTED -> listOfNotNull(peer, link).joinToString(" · ").ifEmpty { "Connected" }
    NearbyPhase.RECONNECTING -> "Reconnecting…"
    NearbyPhase.ENDED -> "Disconnected"
    NearbyPhase.FAILED -> "Couldn't connect"
}

@Composable
private fun StartCard(onSend: () -> Unit, onReceive: () -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(modifier = Modifier.fillMaxWidth()) {
        Text("Send to a nearby device", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
        Text(
            text = "Phone to phone over Wi-Fi, no internet needed.",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
            AetherButton(onClick = onSend) {
                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                Text("Send")
            }
            AetherOutlinedButton(onClick = onReceive) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp), tint = palette.accent)
                Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                Text("Receive", color = palette.accent)
            }
        }
    }
}

@Composable
private fun ReceiveCodeCard(state: NearbyState, activity: Activity?, onOpenFolder: () -> Unit, onStop: () -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            val ticket = state.ticket
            Box(modifier = Modifier.widthIn(max = QR_SIZE).fillMaxWidth(0.8f), contentAlignment = Alignment.Center) {
                if (ticket != null) {
                    AetherQrCode(text = ticket, contentDescription = "Code to scan on the sending device")
                } else {
                    CircularProgressIndicator(color = palette.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
                }
            }
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            Text(
                text = "Scan this code on the other device",
                style = MaterialTheme.typography.titleSmall,
                color = palette.inkPrimary,
                textAlign = TextAlign.Center,
            )
            if (activity != null && TapToPair.isAvailable(activity)) {
                Text(
                    text = "Or hold the two devices back to back.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    textAlign = TextAlign.Center,
                )
            }
            if (state.directUnavailable) {
                Spacer(modifier = Modifier.height(AetherSpacing.xs))
                Text(
                    text = NearbyText.DIRECT_UNAVAILABLE,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.warmAccent,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        Row(modifier = Modifier.fillMaxWidth().padding(start = AetherSpacing.xxs), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Saved to Download/Aether Files",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
                modifier = Modifier.weight(1f),
            )
            AetherTextButton(onClick = onOpenFolder) { Text("Open", color = palette.accent) }
            AetherCancelButton(onClick = onStop, label = "Stop")
        }
    }
}

@Composable
private fun StagedCard(staged: List<StagedFiles>, onAdd: () -> Unit, onRemove: (StagedFiles) -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(modifier = Modifier.fillMaxWidth()) {
        Text("Files to send", style = MaterialTheme.typography.titleSmall, color = palette.inkPrimary)
        if (staged.isEmpty()) {
            Text(
                text = "Pick files or folders in Browse, then tap Send. They go out as soon as you connect.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
        }
        staged.forEach { files ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = files.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                AetherIconButton(Icons.Outlined.Close, "Remove ${files.title}", { onRemove(files) }, tint = palette.inkSecondary)
            }
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        AetherOutlinedButton(onClick = onAdd) {
            Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp), tint = palette.accent)
            Spacer(modifier = Modifier.width(AetherSpacing.xxs))
            Text(if (staged.isEmpty()) "Choose files" else "Add more", color = palette.accent)
        }
    }
}

@Composable
private fun ConnectCard(activity: Activity?, onScan: () -> Unit, onCancel: () -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(modifier = Modifier.fillMaxWidth()) {
        Text("Connect to the receiver", style = MaterialTheme.typography.titleSmall, color = palette.inkPrimary)
        Text(
            text = "Open Receive on the other device, then scan its code" +
                if (activity != null && TapToPair.isAvailable(activity)) " or hold the devices back to back." else ".",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs), verticalAlignment = Alignment.CenterVertically) {
            AetherButton(onClick = onScan) {
                Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                Text("Scan code")
            }
            AetherCancelButton(onClick = onCancel)
        }
    }
}

@Composable
private fun ConnectingCard(state: NearbyState, onCancel: () -> Unit) {
    val palette = AetherTheme.palette
    val who = state.peer ?: "the other device"
    AetherCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(color = palette.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(AetherSpacing.sm))
            Text(
                text = when {
                    !state.isSending -> "Waiting for $who…"
                    state.phase == NearbyPhase.WAITING -> "Waiting for $who to accept…"
                    else -> "Connecting to $who…"
                },
                style = MaterialTheme.typography.titleSmall,
                color = palette.inkPrimary,
                modifier = Modifier.weight(1f),
            )
            AetherCancelButton(onClick = onCancel)
        }
        state.code?.let { code ->
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            Text("Check that both screens show", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
            Text(code, style = MaterialTheme.typography.headlineMedium, color = palette.accent)
        }
    }
}

@Composable
private fun LiveCard(
    state: NearbyState,
    onAddFiles: () -> Unit,
    onOpenFolder: () -> Unit,
    onCancelAll: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val palette = AetherTheme.palette
    AetherCard(modifier = Modifier.fillMaxWidth(), elevated = true) {
        Text(
            text = state.peer ?: "Connected",
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val progress = state.progress
        Text(
            text = when {
                state.phase == NearbyPhase.RECONNECTING -> "The link dropped. Reconnecting…"
                progress != null && state.moving != null -> state.note().text
                state.batches.any { it.state == BatchState.QUEUED } -> "Waiting to start…"
                state.isSending -> "Connected. Add files to send more."
                else -> "Connected. Files appear here as they arrive."
            },
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        if (progress != null && state.moving != null) {
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            AetherProgressBar(fraction = progress.fraction)
            progress.timeLeft?.let {
                Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                Text(it, style = MaterialTheme.typography.labelSmall, color = palette.accent)
            }
        } else if (state.phase == NearbyPhase.RECONNECTING) {
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            AetherProgressBar(fraction = null)
        }
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
        ) {
            if (state.isSending) {
                AetherButton(onClick = onAddFiles) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                    Text("Add files")
                }
            } else {
                AetherButton(onClick = onOpenFolder) {
                    Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                    Text("Open folder")
                }
            }
            if (state.unfinished.size > 1) {
                AetherOutlinedButton(onClick = onCancelAll) { Text("Cancel all", color = palette.inkSecondary) }
            }
            AetherOutlinedButton(onClick = onDisconnect) {
                Text(
                    text = if (state.phase == NearbyPhase.RECONNECTING) "Stop reconnecting" else "Disconnect",
                    color = palette.destructive,
                )
            }
        }
    }
}

@Composable
private fun EndedCard(state: NearbyState, onDone: () -> Unit, onAgain: () -> Unit) {
    val palette = AetherTheme.palette
    val failed = state.phase == NearbyPhase.FAILED
    AetherCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (failed) Icons.Outlined.ErrorOutline else Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = if (failed) palette.destructive else palette.accent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(AetherSpacing.xs))
            Text(
                text = when {
                    failed -> "Couldn't finish"
                    state.endedByPeer -> "${state.peer ?: "The other device"} disconnected"
                    else -> "Disconnected"
                },
                style = MaterialTheme.typography.titleSmall,
                color = palette.inkPrimary,
            )
        }
        Text(
            text = if (failed) state.error ?: NearbyText.GENERIC else state.endedLine(),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
            AetherButton(onClick = onDone) { Text("Done") }
            AetherOutlinedButton(onClick = onAgain) {
                Text(if (state.isSending) "Send more" else "Receive again", color = palette.accent)
            }
        }
    }
}

/** One batch of the nearby connection, among the Transfers tab's other activity. */
@Composable
internal fun BatchRow(batch: NearbyBatch, sending: Boolean, onCancel: () -> Unit, onSkip: (BatchFile) -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = AetherSpacing.sm, vertical = AetherSpacing.xs)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = batch.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = batch.error ?: listOfNotNull(
                        FileFormatters.count(batch.files, "file"),
                        FileFormatters.formatBytes(batch.bytes),
                        batch.skippedFiles.takeIf { it > 0 }?.let { "$it skipped" },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (batch.error != null) palette.destructive else palette.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(AetherSpacing.xs))
            when (batch.state) {
                BatchState.QUEUED, BatchState.MOVING -> {
                    if (batch.state == BatchState.MOVING) {
                        AetherStatusChip(if (sending) "Sending" else "Receiving", palette.accent, palette.accentSubtle)
                    } else {
                        AetherStatusChip("Waiting", palette.inkSecondary, palette.surfaceSecondary)
                    }
                    AetherIconButton(Icons.Outlined.Close, "Cancel ${batch.title}", onCancel, tint = palette.inkSecondary)
                }
                BatchState.DONE -> AetherStatusChip(if (sending) "Sent" else "Saved", palette.accent, palette.accentSubtle)
                BatchState.FAILED -> AetherStatusChip("Failed", palette.destructive, palette.destructiveSubtle)
                BatchState.CANCELLED -> AetherStatusChip("Cancelled", palette.inkSecondary, palette.surfaceSecondary)
            }
        }
        if (batch.state == BatchState.MOVING) {
            batch.movingRows.forEach { file -> MovingFileRow(file = file, onSkip = { onSkip(file) }) }
        }
    }
}

/** A file of the moving batch on its way, which can be left out without stopping the rest. */
@Composable
private fun MovingFileRow(file: BatchFile, onSkip: () -> Unit) {
    val palette = AetherTheme.palette
    Row(modifier = Modifier.padding(top = AetherSpacing.xxs), verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = file.name,
                style = MaterialTheme.typography.labelMedium,
                color = palette.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(AetherSpacing.xxs))
            AetherProgressBar(fraction = file.fraction)
            Text(
                text = "${FileFormatters.formatBytes(file.doneBytes)} of ${FileFormatters.formatBytes(file.size)}",
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkSecondary,
            )
        }
        Spacer(modifier = Modifier.width(AetherSpacing.xs))
        AetherTextButton(onClick = onSkip) { Text("Skip", color = palette.accent) }
    }
}

private val QR_SIZE = 240.dp
