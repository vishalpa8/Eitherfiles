package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.SheetValue
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherLayout
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme

/**
 * The app's popup: the same slots as Material's AlertDialog, shown as a sheet at the bottom of the
 * screen so every prompt sits within thumb reach.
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
) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        sheetMaxWidth = AetherLayout.MaxSheetWidth,
        containerColor = containerColor,
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        dragHandle = { SheetHandle() },
        modifier = modifier,
    ) {
        // Chips, checkboxes and switches keep a usable touch box without Material's 48dp padding.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 36.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = AetherSpacing.md, end = AetherSpacing.md, bottom = AetherSpacing.sm),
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
}

@Composable
private fun SheetHandle() {
    Box(
        modifier = Modifier
            .padding(top = AetherSpacing.xs, bottom = AetherSpacing.sm)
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
            AetherButton(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(containerColor = palette.destructive, contentColor = Color.White),
            ) { Text("Move to Recycle Bin") }
        },
        dismissButton = {
            AetherTextButton(onClick = onDismiss) { Text("Cancel", color = palette.inkSecondary) }
        },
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
        Text(text = detail, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary, maxLines = 1)
        Spacer(modifier = Modifier.height(8.dp))
        if (fraction == null) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = palette.accent,
                trackColor = palette.surfaceSecondary,
            )
        } else {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = palette.accent,
                trackColor = palette.surfaceSecondary,
                drawStopIndicator = {},
            )
        }
    }
}
