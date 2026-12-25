package app.aetherfiles.feature.settings

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.AppUpdateState
import app.aetherfiles.core.model.ChecksumAlgorithm
import app.aetherfiles.core.model.SortDirection
import app.aetherfiles.core.model.SortField
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.ViewMode

@Composable
fun ToolsAndSettingsScreen(
    appVersionName: String,
    onOpenDrawer: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    onOpenAnalyzer: () -> Unit,
    onOpenDuplicates: () -> Unit,
    onOpenLocation: (StorageReference) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val context = LocalContext.current

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        if (viewModel.canRequestPackageInstalls()) {
            viewModel.installUpdate()
        }
    }

    val triggerInstall: () -> Unit = {
        if (viewModel.canRequestPackageInstalls()) {
            viewModel.installUpdate()
        } else {
            unknownSourcesLauncher.launch(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
            )
        }
    }

    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.refreshPermissions()
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshPermissions()
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshPermissions()
        onPauseOrDispose { }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
        contentPadding = PaddingValues(
            start = AetherSpacing.md,
            end = AetherSpacing.md,
            top = AetherSpacing.md,
            bottom = AetherSpacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(AetherSpacing.md),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Open navigation menu",
                        tint = palette.inkPrimary,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Tools & Settings",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = "Utilities, global preferences, and advanced transfer settings",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        }

        if (state.message != null) {
            item(key = "msg") {
                AetherCard(elevated = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = state.message.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.inkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = viewModel::dismissMessage) {
                            Text("OK", color = palette.accent)
                        }
                    }
                }
            }
        }

        // Core Utilities
        item(key = "tools_row") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            ) {
                AetherCard(
                    elevated = true,
                    onClick = onOpenSearch,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.Search, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Global Search", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                    Text("Find by name or type", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                }
                AetherCard(
                    elevated = true,
                    onClick = onOpenRecycleBin,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.DeleteOutline, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Recycle Bin", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                    Text("Restore deleted", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                }
            }
        }

        item(key = "storage_tools_row") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            ) {
                AetherCard(
                    elevated = true,
                    onClick = onOpenAnalyzer,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.PieChart, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Storage Analyzer", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                    Text("What's using space", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                }
                AetherCard(
                    elevated = true,
                    onClick = onOpenDuplicates,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Outlined.ContentCopy, null, tint = palette.accent, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("Duplicates", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                    Text("Free up copies", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                }
            }
        }

        // Simple All Files & Folders Permission Status
        val perms = state.permissionState
        if (perms != null) {
            item(key = "permissions") {
                AetherCard(elevated = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.VerifiedUser,
                                contentDescription = null,
                                tint = if (perms.canBrowseLocalDirectly) palette.accent else palette.warmAccent,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "All Files & Folders Access",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = palette.inkPrimary,
                                )
                                Text(
                                    text = if (perms.canBrowseLocalDirectly) {
                                        "Granted for internal and external storage"
                                    } else {
                                        "Required to browse and manage files directly"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                )
                            }
                        }
                        if (perms.canBrowseLocalDirectly) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = palette.accentSubtle,
                            ) {
                                Text(
                                    text = "Granted",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.accent,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }
                    if (!perms.canBrowseLocalDirectly) {
                        Spacer(modifier = Modifier.height(AetherSpacing.sm))
                        Button(
                            onClick = {
                                val intent = viewModel.buildAllFilesIntent()
                                if (intent != null) allFilesLauncher.launch(intent)
                                else mediaPermLauncher.launch(viewModel.runtimeMediaPermissions())
                            },
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = palette.accent,
                                contentColor = palette.accentOn,
                            ),
                        ) {
                            Text("Allow Access")
                        }
                    }
                }
            }
        }

        // Favorites Manager
        if (state.favorites.isNotEmpty()) {
            item(key = "favorites_header") {
                AetherSectionHeader(title = "Favorites")
            }
            items(state.favorites, key = { it.reference.stableKey }) { fav ->
                Surface(
                    onClick = { onOpenLocation(fav.reference) },
                    shape = RoundedCornerShape(14.dp),
                    color = palette.surfacePrimary,
                    border = BorderStroke(1.dp, palette.borderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AetherSpacing.sm, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.StarOutline, null, tint = palette.warmAccent)
                        Spacer(modifier = Modifier.width(AetherSpacing.sm))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(fav.label, style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                        }
                        IconButton(onClick = { viewModel.removeFavorite(fav.reference) }) {
                            Icon(Icons.Outlined.DeleteOutline, "Remove favorite", tint = palette.inkSecondary)
                        }
                    }
                }
            }
        }

        // Global Display Preferences
        item(key = "prefs_header") {
            AetherSectionHeader(title = "Display & Sorting")
        }
        item(key = "prefs_card") {
            val prefs = state.preferences
            AetherCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Show hidden files & folders", style = MaterialTheme.typography.bodyMedium, color = palette.inkPrimary)
                        Text("Applies globally across Browse and Search", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                    }
                    Switch(checked = prefs.showHiddenFiles, onCheckedChange = viewModel::setShowHiddenFiles)
                }

                Spacer(modifier = Modifier.height(AetherSpacing.xs))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Folders before files", style = MaterialTheme.typography.bodyMedium, color = palette.inkPrimary)
                        Text("Keep directories grouped at the top", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                    }
                    Switch(checked = prefs.foldersFirst, onCheckedChange = viewModel::setFoldersFirst)
                }

                Spacer(modifier = Modifier.height(AetherSpacing.sm))
                Text("Default Layout", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ViewMode.entries.forEach { mode ->
                        FilterChip(
                            selected = prefs.defaultViewMode == mode,
                            onClick = { viewModel.setDefaultViewMode(mode) },
                            label = { Text(if (mode == ViewMode.LIST) "List" else "Grid") },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(AetherSpacing.sm))
                Text("Default Sort", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SortField.entries.forEach { field ->
                        FilterChip(
                            selected = prefs.defaultSortField == field,
                            onClick = { viewModel.setDefaultSort(field, prefs.defaultSortDirection) },
                            label = { Text(field.label) },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SortDirection.entries.forEach { dir ->
                        FilterChip(
                            selected = prefs.defaultSortDirection == dir,
                            onClick = { viewModel.setDefaultSort(prefs.defaultSortField, dir) },
                            label = {
                                Text(
                                    when {
                                        prefs.defaultSortField == SortField.MODIFIED && dir == SortDirection.DESCENDING -> "Newest first"
                                        prefs.defaultSortField == SortField.MODIFIED && dir == SortDirection.ASCENDING -> "Oldest first"
                                        else -> dir.label
                                    },
                                )
                            },
                        )
                    }
                }
            }
        }

        // Advanced Engine Settings (exclusively inside Tools)
        item(key = "advanced_header") {
            AetherSectionHeader(title = "Advanced Engine Settings")
        }
        item(key = "advanced_card") {
            val prefs = state.preferences
            AetherCard {
                Text("Streaming Copy Buffer", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(64, 128, 256, 512, 1024).forEach { kb ->
                        FilterChip(
                            selected = prefs.copyBufferSizeKb == kb,
                            onClick = { viewModel.setCopyBufferSizeKb(kb) },
                            label = { Text(if (kb == 1024) "1 MB" else "$kb KB") },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(AetherSpacing.sm))
                Text("Transfer Integrity Verification", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    ChecksumAlgorithm.entries.forEach { algo ->
                        FilterChip(
                            selected = prefs.checksumAlgorithm == algo,
                            onClick = { viewModel.setChecksumAlgorithm(algo) },
                            label = { Text(algo.label) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(AetherSpacing.sm))
                Text("Concurrent Transfer Jobs", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 3, 4).forEach { count ->
                        FilterChip(
                            selected = prefs.maxConcurrentTransfers == count,
                            onClick = { viewModel.setMaxConcurrentTransfers(count) },
                            label = { Text("$count") },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(AetherSpacing.sm))
                Text("Recycle Bin Retention", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(7, 14, 30, 60).forEach { days ->
                        FilterChip(
                            selected = prefs.trashRetentionDays == days,
                            onClick = { viewModel.setTrashRetentionDays(days) },
                            label = { Text("$days days") },
                        )
                    }
                }
            }
        }

        // About & Updates card (clean, minimal — only what's needed)
        item(key = "about") {
            AetherCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Aether Files $appVersionName", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                        val subtitle = when (val u = state.updateState) {
                            AppUpdateState.Checking -> "Checking for updates…"
                            AppUpdateState.UpToDate -> "You're on the latest version."
                            is AppUpdateState.Available -> "Version ${u.info.version} is available"
                            is AppUpdateState.Downloading -> "Downloading v${u.info.version} · ${(u.progress * 100).toInt()}%"
                            is AppUpdateState.Installing -> "Installing v${u.info.version}…"
                            is AppUpdateState.Error -> u.message
                            AppUpdateState.Idle -> "Local-first native Android file manager."
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.updateState is AppUpdateState.Error) palette.destructive else palette.inkSecondary,
                        )
                    }
                    when (val u = state.updateState) {
                        is AppUpdateState.Available -> {
                            Button(
                                onClick = triggerInstall,
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = palette.accent,
                                    contentColor = palette.accentOn,
                                ),
                            ) {
                                Text("Update")
                            }
                        }
                        is AppUpdateState.Error -> {
                            TextButton(
                                onClick = if (u.retryInfo != null) triggerInstall else viewModel::checkForUpdate,
                            ) {
                                Text(if (u.retryInfo != null) "Retry" else "Check", color = palette.accent)
                            }
                        }
                        AppUpdateState.Checking,
                        is AppUpdateState.Downloading,
                        is AppUpdateState.Installing,
                        -> Unit
                        AppUpdateState.Idle,
                        AppUpdateState.UpToDate,
                        -> {
                            TextButton(onClick = viewModel::checkForUpdate) {
                                Text("Check for updates", color = palette.accent)
                            }
                        }
                    }
                }
                val u = state.updateState
                if (u is AppUpdateState.Available && u.info.notes.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = u.info.notes,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (u is AppUpdateState.Downloading) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { u.progress.coerceIn(0f, 1f) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = palette.accent,
                        trackColor = palette.surfaceSecondary,
                    )
                } else if (u is AppUpdateState.Installing) {
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = palette.accent,
                        trackColor = palette.surfaceSecondary,
                    )
                }
            }
        }
    }
}
