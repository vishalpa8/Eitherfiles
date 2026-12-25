package app.aetherfiles.feature.transfers.nearby

import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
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
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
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
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherStatusChip
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.theme.AetherLayout
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.nearby.BatchState
import app.aetherfiles.core.nearby.NearbyBatch
import app.aetherfiles.core.nearby.NearbyPhase
import app.aetherfiles.core.nearby.NearbyRole
import app.aetherfiles.core.nearby.NearbyState
import app.aetherfiles.core.nearby.NearbyText
import app.aetherfiles.core.nearby.StagedFiles
import app.aetherfiles.core.nearby.TapToPair
import app.aetherfiles.core.nearby.endedLine
import app.aetherfiles.core.nearby.note
import kotlinx.coroutines.launch

@Composable
fun NearbyScreen(
    entry: NearbyEntry,
    onEntryHandled: () -> Unit,
    onBack: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenFolder: (StorageReference) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: NearbyViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    // The direct Wi-Fi link needs a permission; it's asked for once, and everything works without it.
    var afterPermission by remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        afterPermission?.invoke()
        afterPermission = null
    }
    fun withDirectLink(action: () -> Unit) {
        val missing = viewModel.directLinkPermissions()
        if (missing.isEmpty()) {
            action()
        } else {
            afterPermission = action
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    LaunchedEffect(entry) {
        when (entry) {
            NearbyEntry.RECEIVE -> withDirectLink(viewModel::startReceiving)
            NearbyEntry.SEND -> {
                viewModel.prepareToSend()
                withDirectLink {}
            }
            NearbyEntry.VIEW -> Unit
        }
        if (entry != NearbyEntry.VIEW) onEntryHandled()
    }

    LaunchedEffect(state.notice) {
        val notice = state.notice ?: return@LaunchedEffect
        snackbar.showSnackbar(notice)
        viewModel.clearNotice()
    }

    // Tapping works while Send waits for a receiver; reader mode stops whenever the app is paused.
    val tapReader = activity?.takeIf { state.isSending && state.phase == NearbyPhase.READY }
    LifecycleResumeEffect(tapReader) {
        tapReader?.let { TapToPair.startReading(it) { ticket -> viewModel.connect(ticket) } }
        onPauseOrDispose { tapReader?.let(TapToPair::stopReading) }
    }

    val scan: () -> Unit = {
        if (activity != null) scope.launch { scanCode(activity)?.let(viewModel::connect) }
    }
    val finish: () -> Unit = {
        viewModel.dismiss()
        onBack()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = AetherTheme.palette.canvas,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            AetherTopBar(
                title = when (state.role) {
                    NearbyRole.SEND -> "Send"
                    NearbyRole.RECEIVE -> "Receive"
                    null -> "Nearby"
                },
                subtitle = statusLine(state),
                onBack = onBack,
            )
        },
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().widthIn(max = AetherLayout.MaxCardWidth),
                contentPadding = PaddingValues(AetherSpacing.md),
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm),
            ) {
                when (state.phase) {
                    NearbyPhase.IDLE -> item(key = "idle") {
                        EndedCard(state = state, onDone = finish, onAgain = null)
                    }
                    NearbyPhase.READY, NearbyPhase.STARTING, NearbyPhase.WAITING -> when {
                        state.isSending && state.phase == NearbyPhase.READY -> {
                            item(key = "staged") {
                                StagedCard(staged = state.staged, onAdd = onPickFiles, onRemove = viewModel::unstage)
                            }
                            item(key = "connect") { ConnectCard(activity = activity, onScan = scan) }
                        }
                        !state.isSending && state.phase != NearbyPhase.WAITING -> {
                            item(key = "code") { ReceiveCodeCard(state = state, activity = activity) }
                            item(key = "folder") { FolderLine(onOpen = { onOpenFolder(viewModel.receiveFolder) }) }
                        }
                        else -> item(key = "connecting") { ConnectingCard(state) }
                    }
                    NearbyPhase.CONNECTED, NearbyPhase.RECONNECTING -> item(key = "live") {
                        LiveCard(
                            state = state,
                            onAddFiles = onPickFiles,
                            onOpenFolder = { onOpenFolder(viewModel.receiveFolder) },
                            onDisconnect = viewModel::disconnect,
                        )
                    }
                    NearbyPhase.ENDED, NearbyPhase.FAILED -> item(key = "ended") {
                        EndedCard(
                            state = state,
                            onDone = finish,
                            onAgain = {
                                if (state.isSending) viewModel.prepareToSend() else withDirectLink(viewModel::startReceiving)
                            },
                        )
                    }
                }
                if (state.batches.isNotEmpty()) {
                    item(key = "batches_header") { AetherSectionHeader(title = "Batches") }
                    items(state.batches, key = { "batch_${it.id}" }) { batch ->
                        BatchRow(batch = batch, sending = state.isSending, onCancel = { viewModel.cancelBatch(batch.id) })
                    }
                }
            }
        }
    }

    state.request?.let { request ->
        val palette = AetherTheme.palette
        AetherDialog(
            onDismissRequest = { viewModel.answer(false) },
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
}

private fun statusLine(state: NearbyState): String? = when (state.phase) {
    NearbyPhase.IDLE -> null
    NearbyPhase.STARTING -> if (state.isSending) "Connecting…" else "Opening…"
    NearbyPhase.READY -> if (state.isSending) "Scan or tap to connect" else "Waiting for a sender"
    NearbyPhase.WAITING -> if (state.isSending) "Waiting for approval" else "Someone wants to connect"
    NearbyPhase.CONNECTED -> listOfNotNull(state.peer, state.link).joinToString(" · ").ifEmpty { "Connected" }
    NearbyPhase.RECONNECTING -> "Reconnecting…"
    NearbyPhase.ENDED -> "Disconnected"
    NearbyPhase.FAILED -> "Couldn't connect"
}

@Composable
private fun ReceiveCodeCard(state: NearbyState, activity: Activity?) {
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
                text = "Scan with Aether Files or Nearvolt on the other device",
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
    }
}

@Composable
private fun FolderLine(onOpen: () -> Unit) {
    val palette = AetherTheme.palette
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.xxs), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "Files are saved to Download/Aether Files",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
            modifier = Modifier.weight(1f),
        )
        AetherTextButton(onClick = onOpen) { Text("Open", color = palette.accent) }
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
private fun ConnectCard(activity: Activity?, onScan: () -> Unit) {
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
        AetherButton(onClick = onScan) {
            Icon(Icons.Outlined.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(AetherSpacing.xxs))
            Text("Scan code")
        }
    }
}

@Composable
private fun ConnectingCard(state: NearbyState) {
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
            )
        }
        state.code?.let { code ->
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            Text("Check that both screens show", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
            Text(code, style = MaterialTheme.typography.headlineMedium, color = palette.accent)
        }
    }
}

@Composable
private fun LiveCard(state: NearbyState, onAddFiles: () -> Unit, onOpenFolder: () -> Unit, onDisconnect: () -> Unit) {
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
        } else if (state.phase == NearbyPhase.RECONNECTING) {
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            AetherProgressBar(fraction = null)
        }
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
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
            AetherOutlinedButton(onClick = onDisconnect) { Text("Disconnect", color = palette.destructive) }
        }
    }
}

@Composable
private fun EndedCard(state: NearbyState, onDone: () -> Unit, onAgain: (() -> Unit)?) {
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
                    state.role == null -> "Nothing to show"
                    state.endedByPeer -> "${state.peer ?: "The other device"} disconnected"
                    else -> "Disconnected"
                },
                style = MaterialTheme.typography.titleSmall,
                color = palette.inkPrimary,
            )
        }
        Text(
            text = if (failed) state.error ?: NearbyText.GENERIC else if (state.role == null) "Start a transfer from Transfers or Browse." else state.endedLine(),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
            AetherButton(onClick = onDone) { Text("Done") }
            if (onAgain != null) {
                AetherOutlinedButton(onClick = onAgain) {
                    Text(if (state.isSending) "Send more" else "Receive again", color = palette.accent)
                }
            }
        }
    }
}

@Composable
private fun BatchRow(batch: NearbyBatch, sending: Boolean, onCancel: () -> Unit) {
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
                    text = batch.error ?: "${FileFormatters.count(batch.files, "file")} · ${FileFormatters.formatBytes(batch.bytes)}",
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
    }
}

private val QR_SIZE = 240.dp
