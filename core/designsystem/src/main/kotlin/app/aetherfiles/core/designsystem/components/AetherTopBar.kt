package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme

/**
 * The bar on top of every page: a back button on pages opened from somewhere, or the menu button on
 * the main tabs, then the title with an optional subtitle, then actions.
 */
@Composable
fun AetherTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    onOpenMenu: (() -> Unit)? = null,
    titleIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    AetherBar(modifier = modifier) {
        when {
            onBack != null -> AetherIconButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack)
            onOpenMenu != null -> AetherIconButton(Icons.Outlined.Menu, "Open navigation menu", onOpenMenu)
            else -> Spacer(Modifier.width(AetherSpacing.sm))
        }
        if (titleIcon != null) {
            Spacer(Modifier.width(AetherSpacing.xxs))
            titleIcon()
            Spacer(Modifier.width(AetherSpacing.xxs))
        }
        Column(modifier = Modifier.weight(1f).padding(start = AetherSpacing.xxs)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = AetherTheme.palette.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = AetherTheme.palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions()
    }
}

/** The surface and spacing every top bar shares, for bars with custom content such as a search field. */
@Composable
fun AetherBar(
    modifier: Modifier = Modifier,
    color: Color = AetherTheme.palette.surfacePrimary,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = AetherTheme.palette
    Surface(color = color, modifier = modifier) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AetherSpacing.xxs, vertical = AetherSpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
            HorizontalDivider(color = palette.border)
        }
    }
}
