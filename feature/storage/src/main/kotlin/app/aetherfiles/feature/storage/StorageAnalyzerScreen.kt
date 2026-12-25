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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PieChart
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherConfirmTrashDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileIconBadge
import app.aetherfiles.core.designsystem.components.AetherStorageMeter
import app.aetherfiles.core.designsystem.components.firstPage
import app.aetherfiles.core.designsystem.components.rememberLoadOnScrollCount
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.indexing.CategoryShare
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
    val listState = rememberLazyListState()
    var pendingTrash by remember { mutableStateOf<FileEntry?>(null) }

    BackHandler {
        if (!viewModel.back()) onBack()
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissMessage()
    }

    val folderTitle = state.currentPath?.takeIf { state.canGoUp }?.let { File(it).name }
    val title = when {
        state.tab == AnalyzerTab.FOLDERS && folderTitle != null -> folderTitle
        state.tab == AnalyzerTab.TYPES && state.openCategory != null -> state.openCategory!!.label
        else -> "Storage Analyzer"
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            StorageTopBar(
                title = title,
                subtitle = state.selectedVolume?.label,
                onBack = { if (!viewModel.back()) onBack() },
                actions = {
                    if (state.index.isReady && !state.index.isIndexing) {
                        IconButton(onClick = viewModel::rescan) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Rescan", tint = palette.inkPrimary)
                        }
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
                    val shownChildren = rememberLoadOnScrollCount(
                        total = state.children.size,
                        resetKey = state.currentPath,
                        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
                    )
                    val shownCategoryFiles = rememberLoadOnScrollCount(
                        total = state.categoryFiles.size,
                        resetKey = state.openCategory,
                        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "summary") { VolumeSummary(state, onSelectVolume = viewModel::selectVolume) }
                        item(key = "tabs") {
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                AnalyzerTab.entries.forEach { tab ->
                                    FilterChip(
                                        selected = state.tab == tab,
                                        onClick = { viewModel.selectTab(tab) },
                                        label = { Text(tab.label) },
                                    )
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
                                items(state.children.firstPage(shownChildren), key = { "c" + it.entry.reference.id }) { sized ->
                                    SizedEntryRow(
                                        entry = sized.entry,
                                        detail = buildString {
                                            append(FileFormatters.formatBytes(sized.sizeBytes))
                                            append(" · ${(sized.sizeBytes * 100 / total).toInt()}%")
                                            if (sized.entry.isDirectory) append(" · ${sized.itemCount} items")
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
                                    items(state.categoryFiles.firstPage(shownCategoryFiles), key = { "f" + it.entry.reference.id }) { sized ->
                                        SizedEntryRow(
                                            entry = sized.entry,
                                            detail = "${FileFormatters.formatBytes(sized.sizeBytes)} · ${FileFormatters.formatTimestamp(sized.entry.lastModifiedEpochMs)}",
                                            onClick = { onOpenFile(sized.entry) },
                                            onDelete = { pendingTrash = sized.entry },
                                        )
                                    }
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                state.volumes.forEach { v ->
                    FilterChip(selected = v.path == volume.path, onClick = { onSelectVolume(v) }, label = { Text(v.label) })
                }
            }
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
        }
        Text(
            text = "${FileFormatters.formatBytes(used)} used of ${FileFormatters.formatBytes(volume.totalBytes)}",
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        AetherStorageMeter(fraction = if (volume.totalBytes > 0) used.toFloat() / volume.totalBytes else 0f)
        Spacer(modifier = Modifier.height(8.dp))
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
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            AetherFileIconBadge(category = share.category, isDirectory = false, size = 40.dp)
            Spacer(modifier = Modifier.padding(start = AetherSpacing.sm))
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
                    text = "${share.fileCount} files · ${(fraction * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
                Spacer(modifier = Modifier.height(6.dp))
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
}
