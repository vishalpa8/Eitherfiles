package app.aetherfiles.feature.storage

import app.aetherfiles.core.designsystem.components.AetherButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import app.aetherfiles.core.designsystem.theme.AetherLayout
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherConfirmTrashDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.firstPage
import app.aetherfiles.core.designsystem.components.rememberLoadOnScrollCount
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.indexing.DuplicateGroup
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters

@Composable
fun DuplicatesScreen(
    onBack: () -> Unit,
    onOpenFile: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: DuplicatesViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var confirmTrash by remember { mutableStateOf(false) }

    BackHandler { onBack() }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissMessage()
    }

    val subtitle = when {
        state.groups.isNotEmpty() -> "${state.groups.size} sets · ${FileFormatters.formatBytes(state.wastedBytes)} can be freed"
        state.isScanning -> "Looking for identical files…"
        else -> null
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            StorageTopBar(
                title = "Duplicate Files",
                subtitle = subtitle,
                onBack = onBack,
                actions = {
                    if (!state.isScanning && state.index.isReady && !state.index.isIndexing) {
                        IconButton(onClick = viewModel::scan) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Scan again", tint = palette.inkPrimary)
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (state.selectedPaths.isNotEmpty()) {
                Surface(color = palette.surfacePrimary, modifier = Modifier.fillMaxWidth()) {
                    AetherButton(
                        onClick = { confirmTrash = true },
                        colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                        modifier = Modifier
                            .wrapContentWidth(Alignment.CenterHorizontally)
                            .padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm)
                            .widthIn(max = AetherLayout.MaxActionWidth)
                            .fillMaxWidth(),
                    ) {
                        Text("Move ${state.selectedPaths.size} to Recycle Bin · ${FileFormatters.formatBytes(state.selectedBytes)}")
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
        ) {
            when {
                state.index.isIndexing -> {
                    IndexingBanner(state.index.scannedCount)
                    StorageStatusText("Duplicates show up here as soon as the scan finishes.")
                }
                !state.index.isReady -> AetherEmptyState(
                    title = "Nothing to check yet",
                    subtitle = "Allow file access, then come back to find duplicate files.",
                    icon = Icons.Outlined.ContentCopy,
                )
                state.groups.isEmpty() && state.isScanning -> StorageStatusText(
                    if (state.totalSizes > 0) "Comparing files… ${state.checkedSizes} of ${state.totalSizes}" else "Comparing files…",
                )
                state.groups.isEmpty() && state.hasScanned -> AetherEmptyState(
                    title = "No duplicates found",
                    subtitle = "Every file over 100 KB is unique.",
                    icon = Icons.Outlined.ContentCopy,
                )
                else -> {
                    val shown = rememberLoadOnScrollCount(
                        total = state.groups.size,
                        resetKey = state.hasScanned,
                        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
                        pageSize = 30,
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.groups.firstPage(shown), key = { g -> g.files.first().reference.id }) { group ->
                            DuplicateGroupCard(
                                group = group,
                                selectedPaths = state.selectedPaths,
                                onToggle = { path -> viewModel.toggle(group, path) },
                                onOpen = onOpenFile,
                            )
                        }
                        if (state.isScanning) {
                            item(key = "scanning") {
                                Text(
                                    text = "Still checking… ${state.checkedSizes} of ${state.totalSizes}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.inkSecondary,
                                    modifier = Modifier.padding(AetherSpacing.sm),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmTrash) {
        val selected = state.groups.flatMap { it.files }.filter { it.reference.id in state.selectedPaths }
        AetherConfirmTrashDialog(
            names = selected.map { it.name },
            onConfirm = {
                confirmTrash = false
                viewModel.moveSelectedToTrash()
            },
            onDismiss = { confirmTrash = false },
        )
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    selectedPaths: Set<String>,
    onToggle: (String) -> Unit,
    onOpen: (FileEntry) -> Unit,
) {
    val palette = AetherTheme.palette
    AetherCard(contentPadding = PaddingValues(vertical = AetherSpacing.xs)) {
        Text(
            text = "${group.files.size} copies · ${FileFormatters.formatBytes(group.sizeBytes)} each",
            style = MaterialTheme.typography.labelMedium,
            color = palette.inkSecondary,
            modifier = Modifier.padding(horizontal = AetherSpacing.md, vertical = 6.dp),
        )
        group.files.forEachIndexed { index, file ->
            if (index > 0) HorizontalDivider(color = palette.borderSubtle)
            val path = file.reference.id
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(file) }
                    .padding(start = AetherSpacing.md, end = AetherSpacing.xs, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AetherFileThumbnail(
                    filePath = path,
                    category = file.category,
                    isDirectory = false,
                    isPdf = file.extension == "pdf",
                    size = 40.dp,
                )
                Spacer(modifier = Modifier.width(AetherSpacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = listOfNotNull(
                            file.parentReference?.id?.substringAfterLast('/'),
                            FileFormatters.formatTimestamp(file.lastModifiedEpochMs),
                            "Original".takeIf { index == 0 },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Checkbox(checked = path in selectedPaths, onCheckedChange = { onToggle(path) })
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
    }
}
