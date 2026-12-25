package app.aetherfiles.feature.browser

import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherPasswordField
import app.aetherfiles.core.designsystem.components.AetherTextButton
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.aetherfiles.core.designsystem.components.AetherDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.SortDirection
import app.aetherfiles.core.model.SortField
import app.aetherfiles.core.model.SortSpec

@Composable
internal fun CreateItemDialog(
    isFolder: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = AetherTheme.palette
    var name by remember { mutableStateOf("") }
    val validationError = remember(name) {
        if (name.isEmpty()) null else FileFormatters.validateFileName(name).exceptionOrNull()?.message
    }

    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = {
            Text(
                text = if (isFolder) "New Folder" else "New File",
                color = palette.inkPrimary,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    isError = validationError != null,
                    label = { Text(if (isFolder) "Folder name" else "File name (e.g. notes.txt)") },
                    supportingText = validationError?.let { msg -> { Text(msg) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            AetherButton(
                enabled = name.isNotBlank() && validationError == null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.accentOn,
                ),
                onClick = { onConfirm(name.trim()) },
            ) {
                Text("Create")
            }
        },
        dismissButton = {
            AetherTextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.inkSecondary)
            }
        },
    )
}

@Composable
internal fun RenameDialog(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = AetherTheme.palette
    var name by remember(entry) { mutableStateOf(entry.name) }
    val validationError = remember(name) {
        if (name.isEmpty()) "Name cannot be empty."
        else FileFormatters.validateFileName(name).exceptionOrNull()?.message
    }

    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Rename", color = palette.inkPrimary) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                isError = validationError != null,
                label = { Text("New name") },
                supportingText = validationError?.let { msg -> { Text(msg) } },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            AetherButton(
                enabled = name.isNotBlank() && name.trim() != entry.name && validationError == null,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.accentOn,
                ),
                onClick = { onConfirm(name.trim()) },
            ) {
                Text("Rename")
            }
        },
        dismissButton = {
            AetherTextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.inkSecondary)
            }
        },
    )
}

@Composable
internal fun SortDialog(
    sortSpec: SortSpec,
    onUpdateSort: (SortSpec) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AetherTheme.palette
    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Sort Order", color = palette.inkPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm),
            ) {
                Text("Sort by", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SortField.entries.forEach { field ->
                        FilterChip(
                            selected = sortSpec.field == field,
                            onClick = { onUpdateSort(sortSpec.copy(field = field)) },
                            label = { Text(field.label) },
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SortDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = sortSpec.direction == dir,
                            onClick = { onUpdateSort(sortSpec.copy(direction = dir)) },
                            label = {
                                Text(
                                    when {
                                        sortSpec.field == SortField.MODIFIED && dir == SortDirection.DESCENDING -> "Newest first"
                                        sortSpec.field == SortField.MODIFIED && dir == SortDirection.ASCENDING -> "Oldest first"
                                        else -> dir.label
                                    },
                                )
                            },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Folders first", style = MaterialTheme.typography.bodyMedium, color = palette.inkPrimary)
                    Switch(
                        checked = sortSpec.foldersFirst,
                        onCheckedChange = { onUpdateSort(sortSpec.copy(foldersFirst = it)) },
                    )
                }
            }
        },
        confirmButton = {
            AetherButton(
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.accentOn,
                ),
                onClick = onDismiss,
            ) {
                Text("Done")
            }
        },
    )
}

@Composable
internal fun FilePropertiesDialog(
    metadata: FileMetadata,
    onDismiss: () -> Unit,
) {
    val palette = AetherTheme.palette
    val entry = metadata.entry
    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = {
            Text(
                text = entry.name,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = palette.inkPrimary,
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PropertyRow("Type", if (entry.isDirectory) "Folder" else (entry.mimeType ?: entry.category.label))
                PropertyRow("Location", metadata.canonicalPath ?: metadata.contentUriString ?: entry.reference.displayPath)
                if (!entry.isDirectory) {
                    PropertyRow("Size", "${FileFormatters.formatBytes(entry.sizeBytes)} (${entry.sizeBytes} bytes)")
                } else if (entry.childCount != null) {
                    PropertyRow("Items", "${entry.childCount} direct items")
                }
                PropertyRow("Modified", FileFormatters.formatTimestamp(entry.lastModifiedEpochMs, includeTime = true))
                metadata.createdEpochMs?.let {
                    PropertyRow("Created", FileFormatters.formatTimestamp(it, includeTime = true))
                }
                PropertyRow(
                    "Access",
                    buildString {
                        append(if (metadata.isReadable) "Readable" else "Not readable")
                        append(" · ")
                        append(if (metadata.isWritable) "Writable" else "Read-only")
                        if (metadata.isSymbolicLink) append(" · Symlink")
                    },
                )
            }
        },
        confirmButton = {
            AetherTextButton(onClick = onDismiss) {
                Text("Close", color = palette.accent)
            }
        },
    )
}

@Composable
private fun PropertyRow(label: String, value: String) {
    val palette = AetherTheme.palette
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
        Text(text = value, style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary)
    }
}

@Composable
internal fun ConflictResolutionDialog(
    prompt: ConflictPrompt,
    onResolve: (ConflictDecision) -> Unit,
) {
    val palette = AetherTheme.palette
    var applyToAll by remember(prompt.operationId, prompt.sourceEntry.name) { mutableStateOf(false) }
    var customName by remember(prompt.operationId, prompt.sourceEntry.name) {
        mutableStateOf(prompt.sourceEntry.name)
    }

    AetherDialog(
        onDismissRequest = { onResolve(ConflictDecision(ConflictResolution.SKIP)) },
        containerColor = palette.surfaceElevated,
        title = { Text("Item Already Exists", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(
                    text = "\"${prompt.sourceEntry.name}\" already exists in the destination folder.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkPrimary,
                )
                Text(
                    text = "Source: ${FileFormatters.formatBytes(prompt.sourceEntry.sizeBytes)} · " +
                        "Existing: ${FileFormatters.formatBytes(prompt.existingTarget.sizeBytes)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
                OutlinedTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    singleLine = true,
                    label = { Text("Custom name (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = applyToAll, onCheckedChange = { applyToAll = it })
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Apply to remaining conflicts", style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary)
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AetherButton(
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                            onClick = { onResolve(ConflictDecision(ConflictResolution.KEEP_BOTH, applyToAll = applyToAll)) },
                        ) { Text("Keep Both") }
                        AetherOutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = { onResolve(ConflictDecision(ConflictResolution.SKIP, applyToAll = applyToAll)) },
                        ) { Text("Skip", color = palette.inkPrimary) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AetherOutlinedButton(
                            modifier = Modifier.weight(1f),
                            enabled = customName.isNotBlank() && customName != prompt.sourceEntry.name,
                            onClick = {
                                onResolve(
                                    ConflictDecision(
                                        resolution = ConflictResolution.RENAME,
                                        customName = customName.trim(),
                                    ),
                                )
                            },
                        ) { Text("Rename", color = palette.accent) }
                        AetherButton(
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.destructive, contentColor = palette.destructiveOn),
                            onClick = { onResolve(ConflictDecision(ConflictResolution.REPLACE, applyToAll = applyToAll)) },
                        ) { Text("Replace") }
                    }
                }
            }
        },
        confirmButton = {},
    )
}

@Composable
internal fun CompressZipDialog(
    defaultName: String,
    itemCount: Int,
    onDismiss: () -> Unit,
    onConfirm: (name: String, password: String?) -> Unit,
) {
    val palette = AetherTheme.palette
    var name by remember { mutableStateOf(defaultName) }
    var password by remember { mutableStateOf("") }

    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Compress $itemCount item(s)", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Archive name (.zip)") },
                    modifier = Modifier.fillMaxWidth(),
                )
                AetherPasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = "Password (optional)",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            AetherButton(
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(name.trim(), password.takeIf { it.isNotEmpty() }) },
            ) { Text("Compress") }
        },
        dismissButton = {
            AetherTextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
        },
    )
}

@Composable
internal fun ExtractArchiveDialog(
    archiveName: String,
    onDismiss: () -> Unit,
    onExtract: (toSubfolder: Boolean) -> Unit,
) {
    val palette = AetherTheme.palette
    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Extract archive", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm)) {
                Text(
                    text = archiveName,
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AetherOutlinedButton(
                        onClick = { onExtract(false) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Extract here", color = palette.inkPrimary) }
                    AetherButton(
                        onClick = { onExtract(true) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                        modifier = Modifier.weight(1f),
                    ) { Text("To folder") }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            AetherTextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
        },
    )
}

@Composable
internal fun ArchivePasswordDialog(
    archiveName: String,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = AetherTheme.palette
    var password by remember { mutableStateOf("") }
    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Archive password", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(archiveName, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                AetherPasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = "Password",
                    isError = error != null,
                    supportingText = error,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            AetherButton(
                enabled = password.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(password) },
            ) { Text("Extract") }
        },
        dismissButton = {
            AetherTextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
        },
    )
}

@Composable
internal fun OutputFileNameDialog(
    title: String,
    label: String,
    defaultName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = AetherTheme.palette
    var name by remember { mutableStateOf(defaultName) }
    AetherDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text(title, color = palette.inkPrimary) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(label) },
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            AetherButton(
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(name.trim()) },
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            AetherTextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
        },
    )
}
