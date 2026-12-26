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
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.feature.transfers.nearby.BatchRow
import app.aetherfiles.feature.transfers.nearby.NearbyEntry
import app.aetherfiles.feature.transfers.nearby.NearbyViewModel
import app.aetherfiles.feature.transfers.nearby.nearbyItems
import app.aetherfiles.feature.transfers.nearby.rememberNearbyUi
import app.aetherfiles.feature.transfers.nearby.statusLine

/**
 * Everything that moves files, in one place: Send and Receive with a nearby device at the top,
 * then one list of nearby batches and copy and move operations.
 */
@Composable
fun TransfersScreen(
    nearbyEntry: NearbyEntry,
    onNearbyEntryHandled: () -> Unit,
    onOpenDrawer: () -> Unit,
    onPickFiles: () -> Unit,
    onOpenFolder: (StorageReference) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TransfersViewModel = hiltViewModel(),
    nearbyViewModel: NearbyViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val nearby = rememberNearbyUi(
        entry = nearbyEntry,
        onEntryHandled = onNearbyEntryHandled,
        onPickFiles = onPickFiles,
        onOpenFolder = onOpenFolder,
        snackbar = snackbar,
        viewModel = nearbyViewModel,
    )
    val batches = nearby.state.batches

    AetherTabPage(
        title = "Transfers",
        subtitle = nearby.state.statusLine() ?: "Send, receive, copy and move",
        onOpenMenu = onOpenDrawer,
        modifier = modifier,
        snackbarHostState = snackbar,
    ) {
        nearbyItems(nearby)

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

        if (state.activeOperations.isEmpty() && state.pendingOperations.isEmpty() && batches.isEmpty()) {
            item(key = "empty") {
                AetherEmptyState(
                    title = "Nothing moving right now",
                    subtitle = "Files you send, receive, copy or move show here while they go.",
                    icon = Icons.Outlined.SwapHoriz,
                )
            }
            return@AetherTabPage
        }

        item(key = "activity_header") { AetherSectionHeader(title = "Activity") }
        items(state.activeOperations, key = { "active_${it.operationId}" }) { op ->
            ActiveTransferCard(
                progress = op,
                onPause = { viewModel.pauseOperation(op.operationId) },
                onCancel = { viewModel.cancelOperation(op.operationId) },
            )
        }
        items(batches, key = { "batch_${it.id}" }) { batch ->
            BatchRow(
                batch = batch,
                sending = nearby.state.isSending,
                onCancel = { nearby.cancelBatch(batch) },
                onSkip = { file -> nearby.skipFile(batch, file) },
            )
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
