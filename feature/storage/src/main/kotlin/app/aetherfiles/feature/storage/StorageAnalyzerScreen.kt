package app.aetherfiles.feature.storage

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherChip
import app.aetherfiles.core.designsystem.components.AetherConfirmTrashDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileIconBadge
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherStorageMeter
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.theme.AetherSizes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.indexing.CategoryShare
import app.aetherfiles.core.indexing.CleanupGroup
import app.aetherfiles.core.indexing.CleanupKind
import app.aetherfiles.core.indexing.SizedEntry
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import java.io.File

@Composable
fun StorageAnalyzerScreen(
    onBack: () -> Unit,
    onOpenFile: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: StorageAnalyzerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingTrash by remember { mutableStateOf<FileEntry?>(null) }
    var pendingCleanup by remember { mutableStateOf<PendingCleanup?>(null) }
    var expandedGroups by remember { mutableStateOf(setOf<String>()) }

    BackHandler {
        if (!viewModel.back()) onBack()
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            viewModel.dismissMessage()
        }
    }

    val folderTitle = state.currentPath?.takeIf { state.canGoUp }?.let { File(it).name }
    val openCategory = state.openCategory
    val title = when {
        state.tab == AnalyzerTab.FOLDERS && folderTitle != null -> folderTitle
        state.tab == AnalyzerTab.TYPES && openCategory != null -> openCategory.label
        else -> "Storage Analyzer"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AetherTopBar(
                title = title,
                subtitle = state.selectedVolume?.label,
                onBack = { if (!viewModel.back()) onBack() },
                actions = {
                    if (state.index.isReady && !state.index.isIndexing) {
                        AetherIconButton(Icons.Outlined.Refresh, "Rescan storage", viewModel::rescan)
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
        ) {
            if (state.index.isIndexing) IndexingBanner(state.index.scannedCount)

            when {
                !state.index.isReady && !state.index.isIndexing -> AetherEmptyState(
                    title = "Nothing to analyze yet",
                    subtitle = "Allow file access, then come back to see what's using your space.",
                    icon = Icons.Outlined.PieChart,
                )
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(AetherSizes.ListGap),
                    ) {
                        item(key = "summary") { VolumeSummary(state, onSelectVolume = viewModel::selectVolume) }
                        item(key = "tabs") {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                            ) {
                                AnalyzerTab.entries.forEach { tab ->
                                    AetherChip(label = tab.label, selected = state.tab == tab, onClick = { viewModel.selectTab(tab) })
                                }
                            }
                        }
                        when (state.tab) {
                            AnalyzerTab.FOLDERS -> {
                                val total = state.currentTotalBytes.coerceAtLeast(1L)
                                if (!state.isLoading && state.children.isEmpty()) {
                                    item(key = "empty") {
                                        Text("This folder is empty.", color = palette.inkSecondary, modifier = Modifier.padding(AetherSpacing.md))
                                    }
                                }
                                items(state.children, key = { "c" + it.entry.reference.id }) { sized ->
                                    SizedEntryRow(
                                        entry = sized.entry,
                                        detail = buildString {
                                            append(FileFormatters.formatBytes(sized.sizeBytes))
                                            append(" · ${(sized.sizeBytes * 100 / total).toInt()}%")
                                            if (sized.entry.isDirectory) append(" · ${FileFormatters.count(sized.itemCount, "item")}")
                                        },
                                        onClick = {
                                            if (sized.entry.isDirectory) viewModel.openFolder(sized.entry) else onOpenFile(sized.entry)
                                        },
                                        onDelete = { pendingTrash = sized.entry },
                                    )
                                }
                            }
                            AnalyzerTab.LARGEST -> {
                                items(state.largestFiles, key = { "l" + it.entry.reference.id }) { sized ->
                                    SizedEntryRow(
                                        entry = sized.entry,
                                        detail = "${FileFormatters.formatBytes(sized.sizeBytes)} · ${FileFormatters.formatTimestamp(sized.entry.lastModifiedEpochMs)}",
                                        onClick = { onOpenFile(sized.entry) },
                                        onDelete = { pendingTrash = sized.entry },
                                    )
                                }
                            }
                            AnalyzerTab.TYPES -> {
                                val total = state.categories.sumOf { it.totalBytes }.coerceAtLeast(1L)
                                val category = state.openCategory
                                if (category == null) {
                                    items(state.categories, key = { "t" + it.category.name }) { share ->
                                        CategoryRow(
                                            share = share,
                                            fraction = share.totalBytes.toFloat() / total,
                                            onClick = { viewModel.openCategory(share.category) },
                                        )
                                    }
                                } else {
                                    items(state.categoryFiles, key = { "f" + it.entry.reference.id }) { sized ->
                                        SizedEntryRow(
                                            entry = sized.entry,
                                            detail = "${FileFormatters.formatBytes(sized.sizeBytes)} · ${FileFormatters.formatTimestamp(sized.entry.lastModifiedEpochMs)}",
                                            onClick = { onOpenFile(sized.entry) },
                                            onDelete = { pendingTrash = sized.entry },
                                        )
                                    }
                                }
                            }
                            AnalyzerTab.CLEANUP -> {
                                if (state.isScanningCleanup && state.cleanupGroups.isEmpty()) {
                                    item(key = "cleanup-scan") { AetherProgressBar(fraction = null) }
                                } else if (state.cleanupGroups.all { it.items.isEmpty() }) {
                                    item(key = "cleanup-none") {
                                        Text(
                                            "Nothing to clean up. No empty folders, empty files or app installers were found.",
                                            color = palette.inkSecondary,
                                            modifier = Modifier.padding(AetherSpacing.md),
                                        )
                                    }
                                }
                                val rootPath = state.selectedVolume?.path.orEmpty()
                                val rootLabel = state.selectedVolume?.label.orEmpty()
                                state.cleanupGroups.filter { it.items.isNotEmpty() }.forEach { group ->
                                    val kind = group.kind
                                    val expanded = kind.name in expandedGroups
                                    item(key = "gh" + kind.name) {
                                        CleanupHeader(
                                            group = group,
                                            busy = state.cleaning == kind,
                                            enabled = state.cleaning == null,
                                            onClearAll = { pendingCleanup = PendingCleanup(kind, group.items.map { it.entry }) },
                                        )
                                    }
                                    val shown = if (expanded) group.items else group.items.take(CLEANUP_PREVIEW)
                                    items(shown, key = { "gi" + kind.name + it.entry.reference.id }) { sized ->
                                        CleanupRow(
                                            sized = sized,
                                            rootPath = rootPath,
                                            rootLabel = rootLabel,
                                            permanent = kind.deletesPermanently,
                                            enabled = state.cleaning == null,
                                            onOpen = { onOpenFile(sized.entry) },
                                            onDelete = { pendingCleanup = PendingCleanup(kind, listOf(sized.entry)) },
                                        )
                                    }
                                    if (group.items.size > CLEANUP_PREVIEW) {
                                        item(key = "gm" + kind.name) {
                                            AetherTextButton(
                                                onClick = {
                                                    expandedGroups = if (expanded) expandedGroups - kind.name else expandedGroups + kind.name
                                                },
                                            ) {
                                                Text(
                                                    text = if (expanded) "Show less" else "Show all ${group.items.size}",
                                                    color = palette.accent,
                                                )
                                            }
                                        }
                                    }
                                    item(key = "gs" + kind.name) { Spacer(modifier = Modifier.height(AetherSpacing.sm)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    pendingTrash?.let { entry ->
        AetherConfirmTrashDialog(
            names = listOf(entry.name),
            onConfirm = {
                pendingTrash = null
                viewModel.moveToTrash(entry)
            },
            onDismiss = { pendingTrash = null },
        )
    }

    pendingCleanup?.let { pending ->
        val kind = pending.kind
        val single = pending.entries.singleOrNull()
        val what = if (single != null) "\"${single.name}\"" else FileFormatters.count(pending.entries.size, "item")
        AetherDialog(
            onDismissRequest = { pendingCleanup = null },
            title = {
                Text(
                    text = if (kind.deletesPermanently) "Delete $what?" else "Move $what to Recycle Bin?",
                    color = palette.inkPrimary,
                )
            },
            text = {
                Text(
                    text = if (kind.deletesPermanently) {
                        if (single != null) "It holds no data, so nothing is lost." else "They hold no data, so nothing is lost."
                    } else {
                        "You can restore from the Recycle Bin."
                    },
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherButton(
                    onClick = {
                        pendingCleanup = null
                        viewModel.cleanUp(kind, pending.entries)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = palette.destructive, contentColor = palette.destructiveOn),
                ) { Text(if (kind.deletesPermanently) "Delete" else "Move") }
            },
            dismissButton = { AetherCancelButton(onClick = { pendingCleanup = null }) },
        )
    }
}

private data class PendingCleanup(val kind: CleanupKind, val entries: List<FileEntry>)

private const val CLEANUP_PREVIEW = 8

/** A cleanup group's title, what it holds, and its Delete all action. */
@Composable
private fun CleanupHeader(
    group: CleanupGroup,
    busy: Boolean,
    enabled: Boolean,
    onClearAll: () -> Unit,
) {
    val palette = AetherTheme.palette
    Column(modifier = Modifier.fillMaxWidth().padding(top = AetherSpacing.sm)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(group.kind.title, style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                Text(
                    text = buildString {
                        append(FileFormatters.count(group.items.size, "item"))
                        if (group.totalBytes > 0) append(" · ${FileFormatters.formatBytes(group.totalBytes)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
            AetherButton(
                onClick = onClearAll,
                enabled = enabled,
                colors = ButtonDefaults.buttonColors(containerColor = palette.destructive, contentColor = palette.destructiveOn),
            ) {
                Text(if (group.kind.deletesPermanently) "Delete all" else "Recycle all")
            }
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xxs))
        Text(group.kind.description, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
        if (busy) {
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            AetherProgressBar(fraction = null)
        }
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
    }
}

/** One item of a cleanup group: where it is, and a delete action for just this item. */
@Composable
private fun CleanupRow(
    sized: SizedEntry,
    rootPath: String,
    rootLabel: String,
    permanent: Boolean,
    enabled: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val entry = sized.entry
    val parent = entry.reference.id.substringBeforeLast('/').removePrefix(rootPath).trimStart('/')
    val location = parent.ifEmpty { rootLabel }
    val detail = when {
        entry.isDirectory && sized.itemCount > 0 -> "$location · ${FileFormatters.count(sized.itemCount, "empty folder")} inside"
        !entry.isDirectory && sized.sizeBytes > 0 -> "$location · ${FileFormatters.formatBytes(sized.sizeBytes)}"
        else -> location
    }
    AetherListRow(
        title = entry.name,
        subtitle = detail,
        onClick = if (entry.isDirectory) null else onOpen,
        leading = { AetherFileThumbnail(entry, entry.reference.id) },
        trailing = {
            AetherIconButton(
                icon = Icons.Outlined.DeleteOutline,
                contentDescription = if (permanent) "Delete ${entry.name}" else "Move ${entry.name} to Recycle Bin",
                onClick = onDelete,
                tint = AetherTheme.palette.inkSecondary,
                enabled = enabled,
            )
        },
    )
}

@Composable
private fun VolumeSummary(
    state: AnalyzerUiState,
    onSelectVolume: (app.aetherfiles.core.indexing.AnalyzedVolume) -> Unit,
) {
    val palette = AetherTheme.palette
    val volume = state.selectedVolume ?: return
    val used = (volume.totalBytes - volume.freeBytes).coerceAtLeast(0L)
    AetherCard(elevated = true) {
        if (state.volumes.size > 1) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            ) {
                state.volumes.forEach { v ->
                    AetherChip(label = v.label, selected = v.path == volume.path, onClick = { onSelectVolume(v) })
                }
            }
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
        }
        Text(
            text = "${FileFormatters.formatBytes(used)} used of ${FileFormatters.formatBytes(volume.totalBytes)}",
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        AetherStorageMeter(fraction = if (volume.totalBytes > 0) used.toFloat() / volume.totalBytes else 0f)
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        Text(
            text = "${FileFormatters.formatBytes(volume.freeBytes)} free · ${FileFormatters.formatBytes(volume.indexedBytes)} in your files",
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
    }
}

@Composable
private fun CategoryRow(share: CategoryShare, fraction: Float, onClick: () -> Unit) {
    val palette = AetherTheme.palette
    AetherCard(onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AetherFileIconBadge(category = share.category, isDirectory = false, size = AetherSizes.Thumbnail)
            Spacer(modifier = Modifier.width(AetherSpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Row {
                    Text(
                        text = share.category.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = FileFormatters.formatBytes(share.totalBytes),
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkPrimary,
                    )
                }
                Text(
                    text = "${FileFormatters.count(share.fileCount, "file")} · ${(fraction * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
                Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                AetherProgressBar(fraction = fraction)
            }
        }
    }
}
