package app.aetherfiles.share

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileFormatters

private const val MAX_LISTED = 5

@Composable
fun IncomingShareDialog(
    state: IncomingShareUiState,
    onSave: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AetherTheme.palette
    val items = state.items
    AetherDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.Download, contentDescription = null, tint = palette.accent) },
        title = {
            Text(
                text = if (items.size == 1) "Save \"${items.first().name}\"?" else "Save ${items.size} files?",
                color = palette.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                state.note?.let { Text(it, color = palette.inkPrimary) }
                Text("They'll be saved in your Download folder.", color = palette.inkSecondary)
                items.take(MAX_LISTED).forEach { item ->
                    val size = item.sizeBytes?.let { " · ${FileFormatters.formatBytes(it)}" }.orEmpty()
                    Text(
                        text = item.name + size,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (items.size > MAX_LISTED) {
                    Text(
                        text = "and ${items.size - MAX_LISTED} more",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.busy) {
                    CircularProgressIndicator(strokeWidth = 2.dp, color = palette.accent)
                } else {
                    if (state.canOpen) {
                        AetherOutlinedButton(onClick = onOpen) { Text("Open") }
                    }
                    AetherButton(onClick = onSave) { Text("Save") }
                }
            }
        },
        dismissButton = if (state.busy) null else ({ AetherCancelButton(onClick = onDismiss) }),
    )
}
