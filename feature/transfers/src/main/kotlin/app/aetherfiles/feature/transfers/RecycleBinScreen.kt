package app.aetherfiles.feature.transfers

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherButtonDefaults
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.theme.AetherSizes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.TrashItem

@Composable
fun RecycleBinScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: RecycleBinViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var confirmEmpty by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<TrashItem?>(null) }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            viewModel.dismissMessage()
        }
    }

    val nearEnd by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 8
        }
    }
    LaunchedEffect(nearEnd, state.items.size) {
        if (nearEnd) viewModel.loadMore()
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AetherTopBar(
                title = "Recycle Bin",
                subtitle = "${FileFormatters.count(state.totalCount, "item")} · ${FileFormatters.formatBytes(state.totalBytes)}",
                onBack = onBack,
                actions = {
                    if (state.totalCount > 0 && !state.isEmptying) {
                        AetherTextButton(onClick = { confirmEmpty = true }) {
                            Text("Empty Bin", color = palette.destructive)
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
        ) {
            when {
                !state.isLoaded -> AetherLoadingState(message = "Opening Recycle Bin…")
                state.items.isEmpty() -> AetherEmptyState(
                    title = "Recycle Bin is empty",
                    subtitle = "Deleted files stay here until you restore them, delete them, or they expire.",
                    icon = Icons.Outlined.DeleteOutline,
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(AetherSizes.ListGap),
                ) {
                    items(state.items, key = { it.id }) { item ->
                        TrashRow(
                            item = item,
                            isBusy = state.isEmptying || item.id in state.busyIds,
                            onRestore = { viewModel.restore(item) },
                            onDelete = { pendingDelete = item },
                        )
                    }
                }
            }
        }
    }

    if (confirmEmpty) {
        AetherDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Empty Recycle Bin?", color = palette.inkPrimary) },
            text = {
                Text(
                    text = "${if (state.totalCount == 1) "1 item" else "All ${state.totalCount} items"} will be " +
                        "deleted permanently. This can't be undone.",
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherButton(
                    onClick = {
                        confirmEmpty = false
                        viewModel.emptyTrash()
                    },
                    colors = AetherButtonDefaults.destructiveColors(),
                ) { Text("Empty Bin") }
            },
            dismissButton = { AetherCancelButton(onClick = { confirmEmpty = false }) },
        )
    }

    pendingDelete?.let { item ->
        AetherDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete \"${item.originalName}\" forever?", color = palette.inkPrimary) },
            text = { Text(text = "This can't be undone.", color = palette.inkSecondary) },
            confirmButton = {
                AetherButton(
                    onClick = {
                        pendingDelete = null
                        viewModel.permanentlyDelete(item)
                    },
                    colors = AetherButtonDefaults.destructiveColors(),
                ) { Text("Delete forever") }
            },
            dismissButton = { AetherCancelButton(onClick = { pendingDelete = null }) },
        )
    }

    state.restoreConflict?.let { conflict ->
        AetherDialog(
            onDismissRequest = viewModel::dismissRestoreConflict,
            title = { Text("\"${conflict.existingName}\" already exists", color = palette.inkPrimary) },
            text = {
                Text(
                    text = "\"${conflict.folderName}\" already has an item with this name, so restoring would " +
                        "create a duplicate. Replace it? The existing one will be moved to the Recycle Bin.",
                    color = palette.inkSecondary,
                )
            },
            confirmButton = { AetherButton(onClick = viewModel::replaceOnRestore) { Text("Replace") } },
            dismissButton = { AetherCancelButton(onClick = viewModel::dismissRestoreConflict) },
        )
    }
}

@Composable
private fun TrashRow(
    item: TrashItem,
    isBusy: Boolean,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = AetherTheme.palette
    val ext = FileFormatters.extractExtension(item.originalName, item.isDirectory)
    val category = FileFormatters.classifyCategory(item.isDirectory, ext, item.mimeType)
    val days = item.remainingDays()
    val expiryLabel = when {
        days <= 0 -> "Expiring soon"
        days == 1 -> "1 day left"
        else -> "$days days left"
    }
    val parentFolder = item.originalReference.displayPath
        .trimEnd('/')
        .substringBeforeLast('/', "")
        .substringAfterLast('/')
        .takeIf { it.isNotBlank() }

    AetherListRow(
        title = item.originalName,
        subtitle = listOfNotNull(
            FileFormatters.formatBytes(item.sizeBytes),
            parentFolder,
            expiryLabel,
        ).joinToString(" · "),
        leading = {
            AetherFileThumbnail(
                filePath = item.trashedLocalPath,
                category = category,
                isDirectory = item.isDirectory,
                isPdf = ext.equals("pdf", ignoreCase = true),
                size = AetherSizes.Thumbnail,
            )
        },
        trailing = {
            AetherIconButton(
                icon = Icons.Outlined.RestoreFromTrash,
                contentDescription = "Restore",
                onClick = onRestore,
                enabled = !isBusy,
                tint = palette.accent,
            )
            AetherIconButton(
                icon = Icons.Outlined.DeleteForever,
                contentDescription = "Delete forever",
                onClick = onDelete,
                enabled = !isBusy,
                tint = palette.destructive,
            )
        },
    )
}
