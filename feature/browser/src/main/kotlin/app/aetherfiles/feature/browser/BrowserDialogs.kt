package app.aetherfiles.feature.browser

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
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
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherButtonDefaults
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherChip
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherPasswordField
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.components.AetherTextField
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
    var name by remember { mutableStateOf("") }
    val validationError = remember(name) {
        if (name.isEmpty()) null else FileFormatters.validateFileName(name).exceptionOrNull()?.message
    }
    NameDialog(
        title = if (isFolder) "New folder" else "New file",
        label = if (isFolder) "Folder name" else "File name (e.g. notes.txt)",
        name = name,
        onNameChange = { name = it },
        error = validationError,
        confirmLabel = "Create",
        canConfirm = name.isNotBlank() && validationError == null,
        onDismiss = onDismiss,
        onConfirm = { onConfirm(name.trim()) },
    )
}

@Composable
internal fun RenameDialog(
    entry: FileEntry,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var name by remember(entry) { mutableStateOf(entry.name) }
    val validationError = remember(name) {
        if (name.isEmpty()) "Name cannot be empty." else FileFormatters.validateFileName(name).exceptionOrNull()?.message
    }
    NameDialog(
        title = "Rename",
        label = "New name",
        name = name,
        onNameChange = { name = it },
        error = validationError,
        confirmLabel = "Rename",
        canConfirm = name.isNotBlank() && name.trim() != entry.name && validationError == null,
        onDismiss = onDismiss,
        onConfirm = { onConfirm(name.trim()) },
    )
}

/**
 * Names the file a tool makes, such as a ZIP or a PDF, with an optional password that has to be
 * typed twice. Compress, Merge PDFs and Create PDF all ask the same way.
 */
@Composable
internal fun ToolOutputDialog(
    title: String,
    defaultName: String,
    extension: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (name: String, password: String?) -> Unit,
) {
    var name by remember { mutableStateOf(defaultName) }
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    val nameError = remember(name) {
        if (name.isBlank()) null else FileFormatters.validateFileName(name.trim()).exceptionOrNull()?.message
    }
    val mismatch = confirmPassword.isNotEmpty() && password != confirmPassword
    val canConfirm = name.isNotBlank() && nameError == null && (password.isEmpty() || password == confirmPassword)

    AetherDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = AetherTheme.palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                AetherTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "File name (.$extension)",
                    isError = nameError != null,
                    supportingText = nameError,
                )
                AetherPasswordField(value = password, onValueChange = { password = it }, label = "Password (optional)")
                if (password.isNotEmpty()) {
                    AetherPasswordField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = "Confirm password",
                        isError = mismatch,
                        supportingText = if (mismatch) "Passwords don't match" else null,
                    )
                }
            }
        },
        confirmButton = {
            AetherButton(
                enabled = canConfirm,
                onClick = { onConfirm(name.trim(), password.takeIf { it.isNotEmpty() }) },
            ) { Text(confirmLabel) }
        },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
    )
}

/** One name field with Cancel and a confirm button: the shape of every "name this" prompt. */
@Composable
private fun NameDialog(
    title: String,
    label: String,
    name: String,
    onNameChange: (String) -> Unit,
    error: String?,
    confirmLabel: String,
    canConfirm: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AetherDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = AetherTheme.palette.inkPrimary) },
        text = {
            AetherTextField(value = name, onValueChange = onNameChange, label = label, isError = error != null, supportingText = error)
        },
        confirmButton = { AetherButton(enabled = canConfirm, onClick = onConfirm) { Text(confirmLabel) } },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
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
        title = { Text("Sort order", color = palette.inkPrimary) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            ) {
                Text("Sort by", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                ) {
                    SortField.entries.forEach { field ->
                        AetherChip(
                            label = field.label,
                            selected = sortSpec.field == field,
                            onClick = { onUpdateSort(sortSpec.copy(field = field)) },
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    SortDirection.entries.forEach { dir ->
                        AetherChip(
                            label = when {
                                sortSpec.field == SortField.MODIFIED && dir == SortDirection.DESCENDING -> "Newest first"
                                sortSpec.field == SortField.MODIFIED && dir == SortDirection.ASCENDING -> "Oldest first"
                                else -> dir.label
                            },
                            selected = sortSpec.direction == dir,
                            onClick = { onUpdateSort(sortSpec.copy(direction = dir)) },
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
        confirmButton = { AetherButton(onClick = onDismiss) { Text("Done") } },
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
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            ) {
                PropertyRow("Type", if (entry.isDirectory) "Folder" else (entry.mimeType ?: entry.category.label))
                PropertyRow("Location", metadata.canonicalPath ?: metadata.contentUriString ?: entry.reference.displayPath)
                if (!entry.isDirectory) {
                    PropertyRow("Size", "${FileFormatters.formatBytes(entry.sizeBytes)} (${entry.sizeBytes} bytes)")
                } else {
                    entry.childCount?.let { PropertyRow("Contains", FileFormatters.count(it, "item")) }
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
            AetherTextButton(onClick = onDismiss) { Text("Close", color = palette.accent) }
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
    val customNameError = remember(customName) {
        if (customName.isBlank()) null else FileFormatters.validateFileName(customName).exceptionOrNull()?.message
    }
    val decide: (ConflictResolution) -> Unit = { onResolve(ConflictDecision(it, applyToAll = applyToAll)) }

    AetherDialog(
        onDismissRequest = { onResolve(ConflictDecision(ConflictResolution.SKIP)) },
        title = { Text("Item already exists", color = palette.inkPrimary) },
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
                AetherTextField(
                    value = customName,
                    onValueChange = { customName = it },
                    label = "Custom name (optional)",
                    isError = customNameError != null,
                    supportingText = customNameError,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = applyToAll, onCheckedChange = { applyToAll = it })
                    Text("Apply to remaining conflicts", style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    AetherButton(modifier = Modifier.weight(1f), onClick = { decide(ConflictResolution.KEEP_BOTH) }) {
                        Text("Keep both")
                    }
                    AetherOutlinedButton(modifier = Modifier.weight(1f), onClick = { decide(ConflictResolution.SKIP) }) {
                        Text("Skip", color = palette.inkPrimary)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    AetherOutlinedButton(
                        modifier = Modifier.weight(1f),
                        enabled = customName.isNotBlank() && customName.trim() != prompt.sourceEntry.name && customNameError == null,
                        onClick = {
                            onResolve(ConflictDecision(resolution = ConflictResolution.RENAME, customName = customName.trim()))
                        },
                    ) { Text("Rename", color = palette.accent) }
                    AetherButton(
                        modifier = Modifier.weight(1f),
                        colors = AetherButtonDefaults.destructiveColors(),
                        onClick = { decide(ConflictResolution.REPLACE) },
                    ) { Text("Replace") }
                }
            }
        },
        confirmButton = {},
    )
}

@Composable
internal fun ExtractArchiveDialog(
    archives: List<FileEntry>,
    onDismiss: () -> Unit,
    onExtract: (toSubfolder: Boolean) -> Unit,
) {
    val palette = AetherTheme.palette
    AetherDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (archives.size == 1) "Extract archive" else "Extract ${FileFormatters.count(archives.size, "archive")}",
                color = palette.inkPrimary,
            )
        },
        text = {
            Text(
                text = FileFormatters.selectionTitle(archives.map { it.name }),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        dismissButton = {
            AetherOutlinedButton(onClick = { onExtract(false) }) { Text("Extract here", color = palette.inkPrimary) }
        },
        confirmButton = { AetherButton(onClick = { onExtract(true) }) { Text("To new folder") } },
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
                )
            }
        },
        confirmButton = {
            AetherButton(enabled = password.isNotEmpty(), onClick = { onConfirm(password) }) { Text("Extract") }
        },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
    )
}
