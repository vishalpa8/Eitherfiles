package app.aetherfiles.feature.applock

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.AetherPermissionCard
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherTabPage
import app.aetherfiles.core.designsystem.theme.AetherShapes
import app.aetherfiles.core.designsystem.theme.AetherTheme

/** Choose apps to limit: each gets 20 minutes of use, then stays locked for 2 hours. */
@Composable
fun AppLockScreen(
    onOpenDrawer: () -> Unit,
    viewModel: AppLockViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose {}
    }

    AetherTabPage(
        title = "App Lock",
        subtitle = "20 min of use, then locked for 2 hours",
        onOpenMenu = onOpenDrawer,
    ) {
        // Both steps are listed from the start, under the names Samsung's Settings uses as well.
        val steps = listOf(state.hasUsageAccess, state.canDrawOverlays).count { !it }
        if (!state.hasUsageAccess) {
            item(key = "usage") {
                AetherPermissionCard(
                    title = "Step 1 of 2: Usage access",
                    description = "Lets App Lock see which app is open, so it can count the 20 minutes. It is not " +
                        "about mobile data, and nothing leaves your phone. In the list, find Aether Files and switch it on " +
                        "(Samsung calls this \"Usage data access\").",
                    primaryActionLabel = "Open settings",
                    onPrimaryAction = { AppLockPermissions.openUsageAccess(context) },
                )
            }
        }
        if (!state.canDrawOverlays) {
            item(key = "overlay") {
                AetherPermissionCard(
                    title = if (steps == 2) "Step 2 of 2: Display over other apps" else "Last step: Display over other apps",
                    description = "Lets App Lock show its lock screen over a locked app. In the list, find Aether Files " +
                        "and switch it on (Samsung calls this \"Appear on top\").",
                    primaryActionLabel = "Open settings",
                    onPrimaryAction = { AppLockPermissions.openOverlay(context) },
                )
            }
        }

        if (state.loading) {
            item(key = "loading") { AetherLoadingState(message = "Loading apps…") }
            return@AetherTabPage
        }

        if (state.chosen.isEmpty()) {
            item(key = "empty") {
                AetherEmptyState(
                    title = "No apps locked yet",
                    subtitle = "Switch on an app below. After 20 minutes in it, it locks for 2 hours.",
                    icon = Icons.Outlined.Lock,
                )
            }
        } else {
            item(key = "chosen-header") { AetherSectionHeader("Locked apps (${state.chosen.size})") }
            appRows(state.chosen, viewModel::toggle)
        }

        item(key = "all-header") { AetherSectionHeader("All apps") }
        item(key = "search") {
            AetherCompactSearchField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                placeholder = "Search apps",
                autoFocus = false,
            )
        }
        appRows(state.others, viewModel::toggle)
    }
}

private fun LazyListScope.appRows(rows: List<AppLockRow>, onToggle: (String, Boolean) -> Unit) {
    items(rows, key = { it.app.packageName }) { row ->
        val palette = AetherTheme.palette
        AetherListRow(
            title = row.app.label,
            subtitle = row.status,
            // A running lock can't be switched off; it ends on its own.
            onClick = if (row.locked) null else ({ onToggle(row.app.packageName, !row.selected) }),
            leading = { AppIcon(row.app) },
            trailing = {
                Switch(
                    checked = row.selected,
                    onCheckedChange = { onToggle(row.app.packageName, it) },
                    enabled = !row.locked,
                    colors = SwitchDefaults.colors(checkedTrackColor = palette.accent),
                )
            },
        )
    }
}

@Composable
private fun AppIcon(app: InstalledApp) {
    val icon = app.icon
    if (icon != null) {
        Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(40.dp).clip(AetherShapes.small))
    } else {
        Box(modifier = Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Android, contentDescription = null, tint = AetherTheme.palette.inkSecondary)
        }
    }
}
