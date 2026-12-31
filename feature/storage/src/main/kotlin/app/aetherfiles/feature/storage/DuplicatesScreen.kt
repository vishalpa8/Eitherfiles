package app.aetherfiles.feature.storage

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherConfirmTrashDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.theme.AetherLayout
import app.aetherfiles.core.designsystem.theme.AetherShapes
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
    var confirmTrash by remember { mutableStateOf(false) }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            viewModel.dismissMessage()
        }
    }

    val subtitle = when {
        state.groups.isNotEmpty() -> "${FileFormatters.count(state.groups.size, "set")} · ${FileFormatters.formatBytes(state.wastedBytes)} can be freed"
        state.isScanning -> "Looking for identical files…"
        else -> null
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AetherTopBar(
                title = "Duplicate Files",
                subtitle = subtitle,
                onBack = onBack,
                actions = {
                    if (state.isScanning) {
                        AetherIconButton(Icons.Outlined.Close, "Cancel scan", viewModel::cancelScan)
                    } else if (state.index.isReady && !state.index.isIndexing) {
                        AetherIconButton(Icons.Outlined.Refresh, "Scan again", viewModel::scan)
                    }
                },
            )
        },
        bottomBar = {
            if (state.selectedCount > 0 && !state.isScanning) {
                Surface(color = palette.surfacePrimary, modifier = Modifier.fillMaxWidth()) {
                    AetherButton(
                        onClick = { confirmTrash = true },
                        modifier = Modifier
                            .wrapContentWidth(Alignment.CenterHorizontally)
                            .padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm)
                            .widthIn(max = AetherLayout.MaxActionWidth)
                            .fillMaxWidth(),
                    ) {
                        Text("Move ${state.selectedCount} to Recycle Bin · ${FileFormatters.formatBytes(state.selectedBytes)}")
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
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                    ) {
                        // One item per file: a group can hold thousands of copies, too tall for a single item.
                        state.groups.forEach { group ->
                            item(key = "h_" + group.files.first().reference.id) { DuplicateGroupHeader(group) }
                            itemsIndexed(group.files, key = { _, file -> "f_" + file.reference.id }) { index, file ->
                                DuplicateFileRow(
                                    file = file,
                                    isOriginal = index == 0,
                                    isSelected = file.reference.id in state.selectedPaths,
                                    onToggle = { viewModel.toggle(group, file.reference.id) },
                                    onOpen = onOpenFile,
                                )
                            }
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
        if (selected.isEmpty()) {
            confirmTrash = false
        } else {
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
}

@Composable
private fun DuplicateGroupHeader(group: DuplicateGroup) {
    Text(
        text = "${group.files.size} copies · ${FileFormatters.formatBytes(group.sizeBytes)} each",
        style = MaterialTheme.typography.labelMedium,
        color = AetherTheme.palette.inkSecondary,
        modifier = Modifier.padding(start = AetherSpacing.xs, top = AetherSpacing.sm),
    )
}

@Composable
private fun DuplicateFileRow(
    file: FileEntry,
    isOriginal: Boolean,
    isSelected: Boolean,
    onToggle: () -> Unit,
    onOpen: (FileEntry) -> Unit,
) {
    val palette = AetherTheme.palette
    Surface(color = palette.surfacePrimary, shape = AetherShapes.small, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpen(file) }
                .padding(start = AetherSpacing.md, end = AetherSpacing.xs, top = AetherSpacing.xs, bottom = AetherSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AetherFileThumbnail(file, file.reference.id)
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
                        "Original".takeIf { isOriginal },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onToggle() },
                modifier = Modifier.semantics { contentDescription = "Move ${file.name} to Recycle Bin" },
            )
        }
    }
}
