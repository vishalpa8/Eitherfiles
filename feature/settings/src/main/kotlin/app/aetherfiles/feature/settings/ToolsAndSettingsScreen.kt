package app.aetherfiles.feature.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBanner
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherDialog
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
import app.aetherfiles.core.storage.diagnostics.DiagnosticEntry
import app.aetherfiles.core.storage.diagnostics.DiagnosticsLog
import app.aetherfiles.core.storage.saf.SafStorageProvider
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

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

    val diagnostics by viewModel.diagnostics.collectAsStateWithLifecycle()
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (showDiagnostics) {
        DiagnosticsDialog(
            entries = diagnostics,
            onDismiss = { showDiagnostics = false },
            onShare = {
                scope.launch {
                    val report = viewModel.diagnosticsReport()
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Aether Files diagnostics")
                        .putExtra(Intent.EXTRA_TEXT, report)
                    runCatching { context.startActivity(Intent.createChooser(send, "Share diagnostics")) }
                        .onFailure { viewModel.showMessage("No app to share with.") }
                }
            },
            onClear = {
                viewModel.clearDiagnostics()
                showDiagnostics = false
            },
        )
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
                SwitchRow(
                    title = "Show hidden files & folders",
                    detail = "Applies globally across Browse and Search",
                    checked = prefs.showHiddenFiles,
                    onChange = viewModel::setShowHiddenFiles,
                )

                Spacer(modifier = Modifier.height(AetherSpacing.xs))
                SwitchRow(
                    title = "Folders before files",
                    detail = "Keep directories grouped at the top",
                    checked = prefs.foldersFirst,
                    onChange = viewModel::setFoldersFirst,
                )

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

        item(key = "diagnostics_header") {
            AetherSectionHeader(title = "Diagnostics", modifier = Modifier.semantics { heading() })
        }
        item(key = "diagnostics") {
            AetherListRow(
                title = "Problem log",
                subtitle = diagnostics.firstOrNull()?.let { "${diagnostics.size} recorded · latest: ${it.message}" }
                    ?: "Nothing has gone wrong",
                subtitleMaxLines = 2,
                onClick = { showDiagnostics = true },
            )
        }

        item(key = "share_app") {
            val size = remember { AppApkProvider.shareableSize(context) }
            AetherListRow(
                title = "Share Aether Files",
                subtitle = if (size != null) {
                    "Send this app (${Formatter.formatShortFileSize(context, size)}) to anyone, e.g. with Quick Share or WhatsApp"
                } else {
                    "This copy was installed in parts, so it can't be sent as one file"
                },
                subtitleMaxLines = 2,
                leading = { Icon(Icons.Outlined.Share, null, tint = if (size != null) palette.accent else palette.inkMuted) },
                onClick = if (size == null) null else ({
                    runCatching { context.startActivity(AppApkProvider.shareIntent(context)) }
                        .onFailure { viewModel.showMessage("No app to share with.") }
                }),
            )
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

/** The whole row is the switch, so TalkBack reads its title with its state and a tap anywhere toggles it. */
@Composable
private fun SwitchRow(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val palette = AetherTheme.palette
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = palette.inkPrimary)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun DiagnosticsDialog(
    entries: List<DiagnosticEntry>,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onClear: () -> Unit,
) {
    val palette = AetherTheme.palette
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    AetherDialog(
        onDismissRequest = onDismiss,
        title = { Text("Problem log", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(
                    "Crashes and failed operations, kept only on this phone. A shared report can include file names.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
                if (entries.isEmpty()) {
                    Text("Nothing has gone wrong.", style = MaterialTheme.typography.bodyMedium, color = palette.inkPrimary)
                }
                entries.take(SHOWN_ENTRIES).forEach { entry ->
                    Column(modifier = Modifier.semantics(mergeDescendants = true) {}) {
                        Text(
                            "${format.format(Date(entry.timeMs))} · ${if (entry.kind == DiagnosticsLog.CRASH) "Crash" else "Failed"}",
                            style = MaterialTheme.typography.labelMedium,
                            color = palette.inkSecondary,
                        )
                        Text(entry.message, style = MaterialTheme.typography.bodyMedium, color = palette.inkPrimary, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (entries.size > SHOWN_ENTRIES) {
                    Text(
                        "${entries.size - SHOWN_ENTRIES} older entries are in the shared report.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        },
        confirmButton = { AetherButton(onClick = onShare) { Text("Share report") } },
        dismissButton = if (entries.isNotEmpty()) ({ AetherCancelButton(onClick = onClear, label = "Clear log") }) else null,
        asBottomSheet = true,
    )
}

private const val SHOWN_ENTRIES = 30

@Composable
private fun RowScope.ToolTile(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(onClick = onClick, modifier = Modifier.weight(1f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = palette.accent, modifier = Modifier.size(20.dp))
            Spacer(modifier = Modifier.width(AetherSpacing.xs))
            Column {
                // Half the width of the screen: with large text, two lines keep the words readable.
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.inkPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
