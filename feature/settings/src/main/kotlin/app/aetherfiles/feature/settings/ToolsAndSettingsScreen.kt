package app.aetherfiles.feature.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBanner
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherChip
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherStatusChip
import app.aetherfiles.core.designsystem.components.AetherTabPage
import app.aetherfiles.core.designsystem.components.AetherUpdateCard
import app.aetherfiles.core.designsystem.components.rememberUpdateInstaller
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.SortDirection
import app.aetherfiles.core.model.SortField
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.ViewMode
import app.aetherfiles.core.storage.saf.SafStorageProvider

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
    val triggerInstall = rememberUpdateInstaller(viewModel::canRequestPackageInstalls, viewModel::installUpdate)

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        viewModel.refreshPermissions()
        if (results.isNotEmpty() && results.values.none { it }) {
            viewModel.showMessage("Permission denied. Enable Storage access in Android App Settings to browse files.")
        }
    }

    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.refreshPermissions()
        viewModel.mediaPermissionsIfAllFilesDeclined()?.let(mediaPermLauncher::launch)
    }

    val safFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) viewModel.addSafFolder(uri)
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshPermissions()
        onPauseOrDispose { }
    }

    AetherTabPage(
        title = "Tools & Settings",
        subtitle = "Utilities and preferences",
        onOpenMenu = onOpenDrawer,
        modifier = modifier,
    ) {
        if (state.message != null) {
            item(key = "msg") {
                AetherBanner(message = state.message.orEmpty(), onDismiss = viewModel::dismissMessage)
            }
        }

        item(key = "tools_row") {
            Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                ToolTile(Icons.Outlined.Search, "Global Search", "Find by name or type", onOpenSearch)
                ToolTile(Icons.Outlined.DeleteOutline, "Recycle Bin", "Restore deleted", onOpenRecycleBin)
            }
        }
        item(key = "storage_tools_row") {
            Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                ToolTile(Icons.Outlined.PieChart, "Storage Analyzer", "What's using space", onOpenAnalyzer)
                ToolTile(Icons.Outlined.ContentCopy, "Duplicates", "Free up copies", onOpenDuplicates)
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
                        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Outlined.VerifiedUser,
                                contentDescription = null,
                                tint = if (perms.canBrowseLocalDirectly) palette.accent else palette.warmAccent,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(AetherSpacing.xs))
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
                            AetherStatusChip("Granted", palette.accent, palette.accentSubtle)
                        }
                    }
                    if (!perms.canBrowseLocalDirectly) {
                        Spacer(modifier = Modifier.height(AetherSpacing.xs))
                        Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                            AetherButton(
                                onClick = {
                                    val intent = viewModel.buildAllFilesIntent()
                                    if (intent != null) {
                                        try {
                                            allFilesLauncher.launch(intent)
                                        } catch (_: ActivityNotFoundException) {
                                            viewModel.showMessage("Open App Settings to grant storage access.")
                                        }
                                    } else {
                                        mediaPermLauncher.launch(viewModel.runtimeMediaPermissions())
                                    }
                                },
                            ) {
                                Text("Allow Access")
                            }
                            AetherOutlinedButton(
                                onClick = {
                                    runCatching {
                                        allFilesLauncher.launch(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                Uri.fromParts("package", context.packageName, null),
                                            ),
                                        )
                                    }
                                },
                            ) {
                                Text("App Settings", color = palette.inkSecondary)
                            }
                        }
                    }
                }
            }
        }

        // Granted SAF Folders (External / Document Provider Access)
        item(key = "saf_header") {
            AetherSectionHeader(
                title = "Granted Folders",
                actionLabel = "Add folder",
                onActionClick = {
                    try {
                        safFolderLauncher.launch(null)
                    } catch (_: ActivityNotFoundException) {
                        viewModel.showMessage("No folder picker is available on this device.")
                    }
                },
            )
        }
        if (state.safGrants.isEmpty()) {
            item(key = "saf_empty") {
                AetherCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.CreateNewFolder, null, tint = palette.inkMuted, modifier = Modifier.size(20.dp))
                        Spacer(modifier = Modifier.width(AetherSpacing.xs))
                        Text(
                            text = "Grant access to SD cards, USB drives, or cloud document folders.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                }
            }
        } else {
            items(state.safGrants, key = { "saf_${it.treeUri}" }) { grant ->
                AetherListRow(
                    title = grant.label,
                    onClick = { onOpenLocation(viewModel.rootReferenceFor(grant)) },
                    leading = { Icon(Icons.Outlined.FolderOpen, null, tint = palette.accent) },
                    trailing = {
                        AetherIconButton(
                            Icons.Outlined.Close,
                            "Revoke access to ${grant.label}",
                            { viewModel.revokeSafFolder(grant) },
                            tint = palette.inkSecondary,
                        )
                    },
                )
            }
        }

        // Favorites Manager
        if (state.favorites.isNotEmpty()) {
            item(key = "favorites_header") {
                AetherSectionHeader(title = "Favorites")
            }
            items(state.favorites, key = { it.reference.stableKey }) { fav ->
                AetherListRow(
                    title = fav.label,
                    onClick = { onOpenLocation(fav.reference) },
                    leading = { Icon(Icons.Outlined.Star, null, tint = palette.warmAccent) },
                    trailing = {
                        AetherIconButton(
                            Icons.Outlined.Close,
                            "Remove ${fav.label} from favorites",
                            { viewModel.removeFavorite(fav.reference) },
                            tint = palette.inkSecondary,
                        )
                    },
                )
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
                Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    ViewMode.entries.forEach { mode ->
                        AetherChip(
                            label = if (mode == ViewMode.LIST) "List" else "Grid",
                            selected = prefs.defaultViewMode == mode,
                            onClick = { viewModel.setDefaultViewMode(mode) },
                        )
                    }
                }

                Spacer(modifier = Modifier.height(AetherSpacing.sm))
                Text("Default Sort", style = MaterialTheme.typography.titleSmall, color = palette.inkSecondary)
                Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                ) {
                    SortField.entries.forEach { field ->
                        AetherChip(
                            label = field.label,
                            selected = prefs.defaultSortField == field,
                            onClick = { viewModel.setDefaultSortField(field) },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    SortDirection.entries.forEach { dir ->
                        AetherChip(
                            label = when {
                                prefs.defaultSortField == SortField.MODIFIED && dir == SortDirection.DESCENDING -> "Newest first"
                                prefs.defaultSortField == SortField.MODIFIED && dir == SortDirection.ASCENDING -> "Oldest first"
                                else -> dir.label
                            },
                            selected = prefs.defaultSortDirection == dir,
                            onClick = { viewModel.setDefaultSortDirection(dir) },
                        )
                    }
                }
            }
        }

        item(key = "about") {
            AetherUpdateCard(
                state = state.updateState,
                onInstall = triggerInstall,
                title = "Aether Files $appVersionName",
                onCheck = viewModel::checkForUpdate,
            )
        }
    }
}

@Composable
private fun RowScope.ToolTile(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(onClick = onClick, modifier = Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = palette.accent, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(AetherSpacing.xs))
            Column {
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
            }
        }
    }
}
