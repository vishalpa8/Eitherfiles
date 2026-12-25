package app.aetherfiles.feature.transfers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBanner
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherTabPage
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherStatusChip
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.nearby.NearbyState
import app.aetherfiles.core.nearby.endedLine
import app.aetherfiles.core.nearby.note
import app.aetherfiles.feature.transfers.nearby.NearbyEntry

@Composable
fun TransfersScreen(
    onOpenDrawer: () -> Unit,
    onOpenNearby: (NearbyEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TransfersViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    AetherTabPage(
        title = "Transfers",
        subtitle = "Send nearby, copy, move and resume",
        onOpenMenu = onOpenDrawer,
        modifier = modifier,
    ) {
        item(key = "nearby") {
            NearbyCard(state = state.nearby, onOpen = onOpenNearby)
        }

        if (state.recoveredCount > 0) {
            item(key = "recovery_banner") {
                val count = state.recoveredCount
                AetherBanner(
                    title = if (count == 1) "1 interrupted transfer was paused" else "$count interrupted transfers were paused",
                    message = "Tap Resume below to continue from where it stopped.",
                    onDismiss = viewModel::dismissRecoveryBanner,
                )
            }
        }

        if (state.activeOperations.isNotEmpty()) {
            item(key = "active_header") {
                AetherSectionHeader(title = "In Progress (${state.activeOperations.size})")
            }
            items(state.activeOperations, key = { "active_${it.operationId}" }) { op ->
                ActiveTransferCard(
                    progress = op,
                    onPause = { viewModel.pauseOperation(op.operationId) },
                    onCancel = { viewModel.cancelOperation(op.operationId) },
                )
            }
        }

        if (state.pendingOperations.isNotEmpty()) {
            item(key = "pending_header") {
                AetherSectionHeader(title = "Paused & Attention Needed")
            }
            items(state.pendingOperations, key = { "pending_${it.id}" }) { record ->
                ActionableTransferCard(
                    record = record,
                    onResume = { viewModel.resumeOperation(record.id) },
                    onRetry = { viewModel.retryOperation(record.id) },
                    onDismiss = { viewModel.cancelOperation(record.id) },
                )
            }
        }

        if (state.activeOperations.isEmpty() && state.pendingOperations.isEmpty()) {
            item(key = "empty") {
                AetherEmptyState(
                    title = "No copy or move running",
                    subtitle = "Running or paused copy and move operations appear here while in progress.",
                    icon = Icons.Outlined.SwapHoriz,
                )
            }
        }
    }
}

/** Send and Receive with a nearby device; while a connection is open, a live summary that opens it. */
@Composable
private fun NearbyCard(state: NearbyState, onOpen: (NearbyEntry) -> Unit) {
    val palette = AetherTheme.palette
    if (state.role == null) {
        AetherCard {
            Text("Send to a nearby device", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
            Text(
                text = "Phone to phone over Wi-Fi, no internet needed. Works with Aether Files and Nearvolt.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
            )
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                AetherButton(onClick = { onOpen(NearbyEntry.SEND) }) {
                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                    Text("Send")
                }
                AetherOutlinedButton(onClick = { onOpen(NearbyEntry.RECEIVE) }) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp), tint = palette.accent)
                    Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                    Text("Receive", color = palette.accent)
                }
            }
        }
        return
    }
    val note = state.note()
    AetherCard(elevated = true, onClick = { onOpen(NearbyEntry.VIEW) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (state.phase.isOpen) note.title else if (state.isSending) "Sending ended" else "Receiving ended",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (state.phase.isOpen) note.text else state.error ?: state.endedLine(),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = "Open", tint = palette.inkSecondary)
        }
        val percent = note.percent
        if (state.phase.isOpen && percent != null) {
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            AetherProgressBar(fraction = if (percent < 0) null else percent / 100f)
        }
    }
}

@Composable
private fun ActiveTransferCard(
    progress: OperationProgress,
    onPause: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = AetherTheme.palette
    AetherCard(elevated = true) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = progress.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = progress.currentItemName ?: "Preparing...",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (progress.canPause && progress.status == OperationStatus.RUNNING) {
                AetherIconButton(Icons.Outlined.Pause, "Pause transfer", onPause, tint = palette.accent)
            }
            AetherIconButton(Icons.Outlined.Cancel, "Cancel operation", onCancel, tint = palette.destructive)
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        AetherProgressBar(fraction = progress.fraction)
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "${progress.completedItems}/${progress.totalItems} items",
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkSecondary,
            )
            val speedText = if (progress.bytesPerSecond > 0L) {
                "${FileFormatters.formatBytes(progress.bytesPerSecond)}/s"
            } else {
                "${(progress.fraction * 100).toInt()}%"
            }
            Text(
                text = if (progress.totalBytes > 0L) {
                    "${FileFormatters.formatBytes(progress.completedBytes)} / ${FileFormatters.formatBytes(progress.totalBytes)} · $speedText"
                } else {
                    speedText
                },
                style = MaterialTheme.typography.labelSmall,
                color = palette.accent,
            )
        }
    }
}

@Composable
private fun ActionableTransferCard(
    record: OperationJournalRecord,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AetherTheme.palette
    val (statusLabel, statusTint, statusBg) = when (record.status) {
        OperationStatus.PAUSED -> Triple("Paused", palette.warmAccent, palette.warmSubtle)
        OperationStatus.PARTIAL_FAILURE -> Triple("Partial", palette.warmAccent, palette.warmSubtle)
        else -> Triple("Failed", palette.destructive, palette.destructiveSubtle)
    }

    AetherCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = statusTint,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(AetherSpacing.xs))
            Text(
                text = record.title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            AetherStatusChip(label = statusLabel, tint = statusTint, container = statusBg)
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xxs))
        Text(
            text = "${record.completedItems}/${record.totalItems} items" +
                if (record.totalBytes > 0L) " · ${FileFormatters.formatBytes(record.completedBytes)}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        if (!record.recoveryMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = record.recoveryMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = palette.warmAccent,
            )
        }
        if (!record.errorMessage.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = record.errorMessage.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = palette.destructive,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
            if (record.isResumable) {
                AetherButton(onClick = onResume) {
                    Icon(Icons.Outlined.PlayArrow, null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                    Text("Resume")
                }
            } else if (record.isRetryable) {
                AetherOutlinedButton(onClick = onRetry) {
                    Icon(Icons.Outlined.Refresh, null, tint = palette.accent, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                    Text("Retry", color = palette.accent)
                }
            }
            AetherOutlinedButton(onClick = onDismiss) {
                Text("Dismiss", color = palette.inkSecondary)
            }
        }
    }
}
