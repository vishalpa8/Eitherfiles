package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.aetherfiles.core.designsystem.theme.AetherLayout
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.ConflictDecision
import app.aetherfiles.core.model.ConflictPrompt
import app.aetherfiles.core.model.ConflictResolution
import app.aetherfiles.core.model.FileFormatters

/**
 * The app's popup: the same slots as Material's AlertDialog, shown centred on screen. Pass
 * [asBottomSheet] for pickers and detail panels (sort order, properties) that belong at the bottom.
 * [text] must not scroll by itself; the popup already scrolls its whole body.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AetherDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    containerColor: Color = AetherTheme.palette.surfaceElevated,
    asBottomSheet: Boolean = false,
) {
    if (asBottomSheet) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
            sheetMaxWidth = AetherLayout.MaxSheetWidth,
            containerColor = containerColor,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            dragHandle = { SheetHandle() },
            modifier = modifier,
        ) {
            DialogBody(
                confirmButton = confirmButton,
                dismissButton = dismissButton,
                icon = icon,
                title = title,
                text = text,
                modifier = Modifier.imePadding(),
                contentPadding = PaddingValues(start = AetherSpacing.md, end = AetherSpacing.md, bottom = AetherSpacing.sm),
            )
        }
    } else {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = containerColor,
                shadowElevation = 6.dp,
                modifier = modifier
                    .padding(horizontal = AetherSpacing.lg, vertical = AetherSpacing.lg)
                    .widthIn(max = AetherLayout.MaxDialogWidth)
                    .fillMaxWidth(),
            ) {
                DialogBody(
                    confirmButton = confirmButton,
                    dismissButton = dismissButton,
                    icon = icon,
                    title = title,
                    text = text,
                    modifier = Modifier,
                    contentPadding = PaddingValues(
                        start = AetherSpacing.lg,
                        end = AetherSpacing.md,
                        top = AetherSpacing.lg,
                        bottom = AetherSpacing.md,
                    ),
                )
            }
        }
    }
}

@Composable
private fun DialogBody(
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)?,
    icon: (@Composable () -> Unit)?,
    title: (@Composable () -> Unit)?,
    text: (@Composable () -> Unit)?,
    modifier: Modifier,
    contentPadding: PaddingValues,
) {
    // Chips, checkboxes and switches keep a usable touch box without Material's 48dp padding.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
        ) {
            icon?.let { Box(modifier = Modifier.align(Alignment.CenterHorizontally)) { it() } }
            title?.let { ProvideTextStyle(MaterialTheme.typography.titleMedium) { it() } }
            text?.let { ProvideTextStyle(MaterialTheme.typography.bodyMedium) { it() } }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = AetherSpacing.xxs),
                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dismissButton?.invoke()
                confirmButton()
            }
        }
    }
}

@Composable
private fun SheetHandle() {
    Box(
        modifier = Modifier
            .padding(top = AetherSpacing.xs, bottom = AetherSpacing.xs)
            .size(width = 32.dp, height = 4.dp)
            .background(AetherTheme.palette.borderSubtle, RoundedCornerShape(2.dp)),
    )
}

/** Asks before items go to the Recycle Bin. */
@Composable
fun AetherConfirmTrashDialog(
    names: List<String>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = AetherTheme.palette
    AetherDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = palette.destructive) },
        title = {
            Text(
                text = if (names.size == 1) "Move \"${names.first()}\" to Recycle Bin?" else "Move ${names.size} items to Recycle Bin?",
                color = palette.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Text(
                text = "You can restore from the Recycle Bin until the item expires.",
                color = palette.inkSecondary,
            )
        },
        confirmButton = {
            AetherButton(onClick = onConfirm, colors = AetherButtonDefaults.destructiveColors()) {
                Text("Move to Recycle Bin")
            }
        },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
    )
}

/**
 * Global transfer conflict prompt hosted at the app root so navigating away from Browse
 * (for example to the Transfers tab) can never deadlock an active Copy or Move.
 */
@Composable
fun AetherConflictResolutionDialog(
    prompt: ConflictPrompt,
    onResolve: (ConflictDecision) -> Unit,
) {
    val palette = AetherTheme.palette
    var applyToAll by remember(prompt.promptId) { mutableStateOf(false) }
    var customName by remember(prompt.promptId) { mutableStateOf(prompt.sourceEntry.name) }
    val customNameError = remember(customName) {
        if (customName.isBlank()) null else FileFormatters.validateFileName(customName).exceptionOrNull()?.message
    }
    val decide: (ConflictResolution) -> Unit = { onResolve(ConflictDecision(it, applyToAll = applyToAll)) }

    // Require an explicit button tap so brushing the scrim never silently skips a file.
    AetherDialog(
        onDismissRequest = {},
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
                Row(
                    modifier = Modifier.toggleable(value = applyToAll, role = Role.Checkbox, onValueChange = { applyToAll = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = applyToAll, onCheckedChange = null)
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

/**
 * A slim progress card for long Recycle Bin work (moving in, restoring, deleting). A null [fraction]
 * shows an indeterminate bar while the size is still being measured.
 */
@Composable
fun AetherOperationProgressCard(
    title: String,
    detail: String,
    fraction: Float?,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    AetherCard(elevated = true, modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = palette.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = detail,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        AetherProgressBar(fraction = fraction)
    }
}
