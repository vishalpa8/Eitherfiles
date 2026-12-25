package app.aetherfiles.feature.storage

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters

/** A file or folder from the index, with a delete action; [detail] says how much space it takes. */
@Composable
internal fun SizedEntryRow(
    entry: FileEntry,
    detail: String,
    onClick: () -> Unit,
    onDelete: () -> Unit,
) {
    AetherListRow(
        title = entry.name,
        subtitle = detail,
        onClick = onClick,
        leading = { AetherFileThumbnail(entry, entry.reference.id) },
        trailing = {
            AetherIconButton(Icons.Outlined.DeleteOutline, "Delete ${entry.name}", onDelete, tint = AetherTheme.palette.inkSecondary)
        },
    )
}

@Composable
internal fun StorageStatusText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = AetherTheme.palette.inkSecondary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
    )
}

@Composable
internal fun IndexingBanner(scannedCount: Int) {
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs)) {
        Text(
            text = if (scannedCount > 0) "Scanning storage… ${FileFormatters.count(scannedCount, "item")}" else "Scanning storage…",
            style = MaterialTheme.typography.bodySmall,
            color = AetherTheme.palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.xxs))
        AetherProgressBar(fraction = null)
    }
}
