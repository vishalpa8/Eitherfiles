package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme

/** A main tab: its bar with the menu button, then a scrolling column of cards with the shared spacing. */
@Composable
fun AetherTabPage(
    title: String,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    titleIcon: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    Column(modifier = modifier.fillMaxSize().background(AetherTheme.palette.canvas)) {
        AetherTopBar(
            title = title,
            subtitle = subtitle,
            onOpenMenu = onOpenMenu,
            titleIcon = titleIcon,
            actions = actions,
        )
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = AetherSpacing.md,
                end = AetherSpacing.md,
                top = AetherSpacing.sm,
                bottom = AetherSpacing.lg,
            ),
            verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm),
            content = content,
        )
    }
}
