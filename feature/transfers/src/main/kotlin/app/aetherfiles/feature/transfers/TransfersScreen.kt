package app.aetherfiles.feature.transfers

import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherTextButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cancel
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus

@Composable
fun TransfersScreen(
    onOpenDrawer: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: TransfersViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
        contentPadding = PaddingValues(
            start = AetherSpacing.md,
            end = AetherSpacing.md,
            top = AetherSpacing.md,
            bottom = AetherSpacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(AetherSpacing.md),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Open navigation menu",
                        tint = palette.inkPrimary,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Transfers",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = "Live copy, move, and paused operations",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        }

        if (state.recoveredCount > 0) {
            item(key = "recovery_banner") {
                AetherCard(elevated = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${state.recoveredCount} interrupted transfer(s) paused",
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.inkPrimary,
                            )
                            Text(
                                text = "Tap Resume below to continue from where it stopped.",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                        AetherTextButton(onClick = viewModel::dismissRecoveryBanner) {
                            Text("OK", color = palette.accent)
                        }
                    }
                }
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
                    title = "No active transfers",
                    subtitle = "Running or paused copy and move operations will appear here while in progress.",
                    icon = Icons.Outlined.SwapHoriz,
                )
            }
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
                IconButton(onClick = onPause) {
                    Icon(
                        imageVector = Icons.Outlined.Pause,
                        contentDescription = "Pause transfer",
                        tint = palette.accent,
                    )
                }
            }
            IconButton(onClick = onCancel) {
                Icon(
                    imageVector = Icons.Outlined.Cancel,
                    contentDescription = "Cancel operation",
                    tint = palette.destructive,
                )
            }
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        LinearProgressIndicator(
            progress = { progress.fraction },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(4.dp)),
            color = palette.accent,
            trackColor = palette.surfaceSecondary,
        )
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
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = statusBg,
            ) {
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusTint,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (record.isResumable) {
                AetherButton(
                    onClick = onResume,
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = palette.accent,
                        contentColor = palette.accentOn,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.PlayArrow, null)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Resume")
                }
            } else if (record.isRetryable) {
                AetherOutlinedButton(
                    onClick = onRetry,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Outlined.Refresh, null, tint = palette.accent)
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Retry", color = palette.accent)
                }
            }
            AetherOutlinedButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text("Dismiss", color = palette.inkSecondary)
            }
        }
    }
}
