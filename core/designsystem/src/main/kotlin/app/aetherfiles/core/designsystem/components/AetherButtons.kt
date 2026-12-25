package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherTheme

/**
 * Compact sizing shared by every button in the app. Material pads each button out to a 48dp touch
 * box, which made rows of buttons and popups look bloated, so [CompactButton] turns that off and the
 * button is exactly [MinHeight] tall.
 */
object AetherButtonDefaults {
    val MinHeight = 32.dp
    val Shape: Shape = RoundedCornerShape(8.dp)
    val ContentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp)
    val TextContentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
}

@Composable
private fun CompactButton(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp, content = content)
}

@Composable
fun AetherButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = AetherButtonDefaults.Shape,
    colors: ButtonColors = ButtonDefaults.buttonColors(
        containerColor = AetherTheme.palette.accent,
        contentColor = AetherTheme.palette.accentOn,
    ),
    contentPadding: PaddingValues = AetherButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    CompactButton {
        Button(
            onClick = onClick,
            modifier = modifier.heightIn(min = AetherButtonDefaults.MinHeight),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            content = content,
        )
    }
}

@Composable
fun AetherOutlinedButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = AetherButtonDefaults.Shape,
    colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
    border: BorderStroke? = BorderStroke(1.dp, AetherTheme.palette.borderSubtle),
    contentPadding: PaddingValues = AetherButtonDefaults.ContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    CompactButton {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = AetherButtonDefaults.MinHeight),
            enabled = enabled,
            shape = shape,
            colors = colors,
            border = border,
            contentPadding = contentPadding,
            content = content,
        )
    }
}

@Composable
fun AetherTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape = AetherButtonDefaults.Shape,
    colors: ButtonColors = ButtonDefaults.textButtonColors(),
    contentPadding: PaddingValues = AetherButtonDefaults.TextContentPadding,
    content: @Composable RowScope.() -> Unit,
) {
    CompactButton {
        TextButton(
            onClick = onClick,
            modifier = modifier.heightIn(min = AetherButtonDefaults.MinHeight),
            enabled = enabled,
            shape = shape,
            colors = colors,
            contentPadding = contentPadding,
            content = content,
        )
    }
}
