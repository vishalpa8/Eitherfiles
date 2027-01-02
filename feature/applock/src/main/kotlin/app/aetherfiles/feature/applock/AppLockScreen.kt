package app.aetherfiles.feature.applock

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherChip
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.AetherPermissionCard
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherTabPage
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.theme.AetherShapes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme

/** Choose apps to limit: each gets a time of use, then stays locked for a while; optionally a daily cap. */
@Composable
fun AppLockScreen(
    onOpenDrawer: () -> Unit,
    viewModel: AppLockViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose {}
    }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        try {
            snackbar.showSnackbar(message)
        } finally {
            viewModel.messageShown()
        }
    }

    state.editing?.let { row ->
        RuleDialog(
            row = row,
            strict = state.strict,
            onDismiss = { viewModel.edit(null) },
            onSave = { viewModel.saveRule(row.app.packageName, it) },
        )
    }

    AetherTabPage(
        title = "App Lock",
        subtitle = if (state.todayMs > 0L) "${AppLockPolicy.describe(state.todayMs)} in limited apps today" else "Limit time in chosen apps",
        onOpenMenu = onOpenDrawer,
        snackbarHostState = snackbar,
    ) {
        // Both steps are listed from the start, under the names Samsung's Settings uses as well.
        val steps = listOf(state.hasUsageAccess, state.canDrawOverlays).count { !it }
        if (!state.hasUsageAccess) {
            item(key = "usage") {
                AetherPermissionCard(
                    title = "Step 1 of 2: Usage access",
                    description = "Lets App Lock see which app is open, so it can count your time in it. It is not " +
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

        // Optional, so it comes after the two required steps and only once those are done.
        if (state.hasUsageAccess && state.canDrawOverlays && !state.keepsRunning && state.chosen.isNotEmpty()) {
            item(key = "keep") {
                AetherPermissionCard(
                    title = "Optional: keep App Lock running",
                    description = "Switch on Aether Files in Accessibility. It reads nothing on your screen: it only lets Android start App Lock again if the phone closes it, and after a restart. Force-stopping the app still switches it off.",
                    primaryActionLabel = "Open settings",
                    onPrimaryAction = { AppLockPermissions.openAccessibility(context) },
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
                    subtitle = "Switch on an app below. After 20 minutes in it, it locks for 2 hours; its Limits button changes that.",
                    icon = Icons.Outlined.Lock,
                )
            }
        } else {
            item(key = "strict") { StrictRow(state, viewModel::setStrict) }
            if (state.waiting.isNotEmpty()) {
                item(key = "waiting-header") { Header("Waiting (strict mode)") }
                items(state.waiting, key = { "waiting-${it.change.kind}-${it.change.packageName}" }) { waiting ->
                    AetherListRow(
                        title = waiting.title,
                        subtitle = waiting.detail,
                        subtitleMaxLines = 2,
                        trailing = { AetherTextButton(onClick = { viewModel.cancel(waiting.change) }) { Text("Cancel") } },
                    )
                }
            }
            item(key = "chosen-header") { Header("Locked apps (${state.chosen.size})") }
            appRows(state.chosen, viewModel::toggle, onOpen = viewModel::openLimits)
        }

        item(key = "all-header") { Header("All apps") }
        item(key = "search") {
            AetherCompactSearchField(
                value = state.query,
                onValueChange = viewModel::setQuery,
                placeholder = "Search apps",
                autoFocus = false,
            )
        }
        appRows(state.others, viewModel::toggle, onOpen = null)
    }
}

@Composable
private fun Header(title: String) {
    AetherSectionHeader(title, modifier = Modifier.semantics { heading() })
}

@Composable
private fun StrictRow(state: AppLockUiState, onChange: (Boolean) -> Unit) {
    val palette = AetherTheme.palette
    val subtitle = when {
        state.strictOffIn != null -> "Turns off in ${state.strictOffIn}, unless you cancel below"
        state.strict -> "On: removing an app, looser limits or turning this off take 1 hour"
        else -> "Removing an app, looser limits or turning this off would take 1 hour"
    }
    AetherListRow(
        title = "Strict mode",
        subtitle = subtitle,
        subtitleMaxLines = 2,
        onClick = { onChange(!state.strict || state.strictOffIn != null) },
        trailing = {
            Switch(
                checked = state.strict && state.strictOffIn == null,
                onCheckedChange = onChange,
                modifier = Modifier.semantics { contentDescription = "Strict mode" },
                colors = SwitchDefaults.colors(checkedTrackColor = palette.accent),
            )
        },
    )
}

private fun LazyListScope.appRows(rows: List<AppLockRow>, onToggle: (String, Boolean) -> Unit, onOpen: ((String) -> Unit)?) {
    items(rows, key = { it.app.packageName }) { row ->
        val palette = AetherTheme.palette
        AetherListRow(
            title = row.app.label,
            subtitle = row.status,
            subtitleMaxLines = 2,
            // A chosen app opens its limits (or says why not while locked); any other is switched on by tapping it.
            onClick = if (onOpen == null) ({ onToggle(row.app.packageName, true) }) else ({ onOpen(row.app.packageName) }),
            leading = { AppIcon(row.app) },
            trailing = {
                if (onOpen != null) {
                    // Stays tappable during a round so the tap can explain why limits can't change yet.
                    AetherIconButton(
                        icon = Icons.Outlined.Tune,
                        contentDescription = if (row.roundRunning) "Limits for ${row.app.label}, fixed until this round ends" else "Limits for ${row.app.label}",
                        onClick = { onOpen(row.app.packageName) },
                        tint = if (row.roundRunning) palette.inkSecondary.copy(alpha = 0.38f) else palette.accent,
                    )
                }
                // Also tappable during a round: switching off is refused with the reason and when it can be.
                Switch(
                    checked = row.selected,
                    onCheckedChange = { onToggle(row.app.packageName, it) },
                    modifier = Modifier.semantics { contentDescription = "Limit ${row.app.label}" },
                    colors = SwitchDefaults.colors(checkedTrackColor = palette.accent),
                )
            },
        )
    }
}

@Composable
private fun RuleDialog(row: AppLockRow, strict: Boolean, onDismiss: () -> Unit, onSave: (AppRule) -> Unit) {
    val palette = AetherTheme.palette
    var use by rememberSaveable(row.app.packageName) { mutableLongStateOf(row.rule.useLimitMs) }
    var lock by rememberSaveable(row.app.packageName) { mutableLongStateOf(row.rule.lockMs) }
    var daily by rememberSaveable(row.app.packageName) { mutableLongStateOf(row.rule.dailyLimitMs) }
    val rule = AppRule(use, lock, daily)
    AetherDialog(
        onDismissRequest = onDismiss,
        title = { Text("Limits for ${row.app.label}", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm)) {
                Choices("Use for", AppLockPolicy.USE_LIMITS, use) { use = it }
                Choices("Then lock for", AppLockPolicy.LOCK_LENGTHS, lock) { lock = it }
                if (row.dailyRunning) {
                    val lowerOnly = AppLockPolicy.DAILY_LIMITS.filter { it != 0L && it <= row.rule.dailyLimitMs }
                    Choices("At most a day", lowerOnly, daily) { daily = it }
                    Text(
                        "${row.app.label} was used today, so its daily limit can only go down until midnight.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                } else {
                    Choices("At most a day", AppLockPolicy.DAILY_LIMITS, daily) { daily = it }
                }
                if (strict && rule.isLooserThan(row.rule)) {
                    Text(
                        "Strict mode is on, so looser limits start in 1 hour.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        },
        confirmButton = { AetherButton(enabled = rule != row.rule, onClick = { onSave(rule) }) { Text("Save") } },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
    )
}

@Composable
private fun Choices(title: String, options: List<Long>, selected: Long, onSelect: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xxs)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = AetherTheme.palette.inkPrimary, modifier = Modifier.semantics { heading() })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs), verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
            options.forEach { option ->
                AetherChip(
                    label = if (option == 0L) "No limit" else AppLockPolicy.describe(option),
                    selected = option == selected,
                    onClick = { onSelect(option) },
                )
            }
        }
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
