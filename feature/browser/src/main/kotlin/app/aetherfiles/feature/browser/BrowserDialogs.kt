package app.aetherfiles.feature.browser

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.BatchRenameRule
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.FileMetadata
import app.aetherfiles.core.model.RenamePreview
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

    AlertDialog(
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
            Button(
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
            TextButton(onClick = onDismiss) {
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

    AlertDialog(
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
            Button(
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
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.inkSecondary)
            }
        },
    )
}

@Composable
internal fun BatchRenameDialog(
    entries: List<FileEntry>,
    buildPreview: (BatchRenameRule) -> List<RenamePreview>,
    onDismiss: () -> Unit,
    onApply: (List<RenamePreview>) -> Unit,
) {
    val palette = AetherTheme.palette
    var rule by remember(entries) { mutableStateOf(BatchRenameRule()) }
    val previews = remember(entries, rule) { buildPreview(rule) }
    val changed = previews.count { it.isChanged }
    val problems = previews.count { it.problem != null }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Rename ${entries.size} items", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    OutlinedTextField(
                        value = rule.find,
                        onValueChange = { rule = rule.copy(find = it) },
                        singleLine = true,
                        label = { Text("Find") },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = rule.replace,
                        onValueChange = { rule = rule.copy(replace = it) },
                        singleLine = true,
                        label = { Text("Replace") },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    OutlinedTextField(
                        value = rule.prefix,
                        onValueChange = { rule = rule.copy(prefix = it) },
                        singleLine = true,
                        label = { Text("Add before") },
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = rule.suffix,
                        onValueChange = { rule = rule.copy(suffix = it) },
                        singleLine = true,
                        label = { Text("Add after") },
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "Number them (1, 2, 3…)",
                        color = palette.inkPrimary,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = rule.addNumbers, onCheckedChange = { rule = rule.copy(addNumbers = it) })
                }
                HorizontalDivider(color = palette.border)
                LazyColumn(
                    modifier = Modifier.heightIn(max = 220.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(previews, key = { it.entry.reference.stableKey }) { preview ->
                        Column {
                            Text(
                                text = preview.newName,
                                color = when {
                                    preview.problem != null -> palette.destructive
                                    preview.isChanged -> palette.inkPrimary
                                    else -> palette.inkMuted
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = preview.problem ?: "was ${preview.entry.name}",
                                color = if (preview.problem != null) palette.destructive else palette.inkMuted,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = changed > 0 && problems == 0,
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.accentOn,
                ),
                onClick = { onApply(previews) },
            ) {
                Text(if (changed > 0) "Rename $changed" else "Rename")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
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
    AlertDialog(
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
            Button(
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
    AlertDialog(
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
            TextButton(onClick = onDismiss) {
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

    AlertDialog(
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
                        Button(
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                            onClick = { onResolve(ConflictDecision(ConflictResolution.KEEP_BOTH, applyToAll = applyToAll)) },
                        ) { Text("Keep Both") }
                        OutlinedButton(
                            modifier = Modifier.weight(1f),
                            onClick = { onResolve(ConflictDecision(ConflictResolution.SKIP, applyToAll = applyToAll)) },
                        ) { Text("Skip", color = palette.inkPrimary) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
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
                        Button(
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

    AlertDialog(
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
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Password (optional)") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(name.trim(), password.takeIf { it.isNotEmpty() }) },
            ) { Text("Compress") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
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
    AlertDialog(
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
                    OutlinedButton(
                        onClick = { onExtract(false) },
                        modifier = Modifier.weight(1f),
                    ) { Text("Extract here", color = palette.inkPrimary) }
                    Button(
                        onClick = { onExtract(true) },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                        modifier = Modifier.weight(1f),
                    ) { Text("To folder") }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text("Archive password", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(archiveName, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Password") },
                    isError = error != null,
                    supportingText = error?.let { msg -> { Text(msg) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = password.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(password) },
            ) { Text("Extract") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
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
    AlertDialog(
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
            Button(
                enabled = name.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(name.trim()) },
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
        },
    )
}
