package app.aetherfiles.feature.transfers

import app.aetherfiles.core.designsystem.components.AetherTextButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RestoreFromTrash
import app.aetherfiles.core.designsystem.components.AetherDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.derivedStateOf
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
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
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

    BackHandler { onBack() }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissMessage()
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
            Surface(color = palette.surfacePrimary) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = AetherSpacing.xs, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.inkPrimary,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Recycle Bin",
                            style = MaterialTheme.typography.titleLarge,
                            color = palette.inkPrimary,
                        )
                        Text(
                            text = "${state.totalCount} item(s) · ${FileFormatters.formatBytes(state.totalBytes)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                    }
                    if (state.totalCount > 0) {
                        AetherTextButton(onClick = { confirmEmpty = true }) {
                            Text("Empty Bin", color = palette.destructive)
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(palette.canvas),
        ) {
            if (state.isLoaded && state.items.isEmpty()) {
                AetherEmptyState(
                    title = "Recycle Bin is empty",
                    subtitle = "Deleted files stay here until you restore them, delete them, or they expire.",
                    icon = Icons.Outlined.DeleteOutline,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.items, key = { it.id }) { item ->
                        TrashRow(
                            item = item,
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
            containerColor = palette.surfaceElevated,
            title = { Text("Empty Recycle Bin?", color = palette.inkPrimary) },
            text = {
                Text(
                    text = "All ${state.totalCount} item(s) will be deleted permanently.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherTextButton(
                    onClick = {
                        confirmEmpty = false
                        viewModel.emptyTrash()
                    },
                ) { Text("Empty", color = palette.destructive) }
            },
            dismissButton = {
                AetherTextButton(onClick = { confirmEmpty = false }) {
                    Text("Cancel", color = palette.inkSecondary)
                }
            },
        )
    }

    pendingDelete?.let { item ->
        AetherDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("Delete \"${item.originalName}\" forever?", color = palette.inkPrimary) },
            text = {
                Text(
                    text = "This can't be undone.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherTextButton(
                    onClick = {
                        pendingDelete = null
                        viewModel.permanentlyDelete(item)
                    },
                ) { Text("Delete forever", color = palette.destructive) }
            },
            dismissButton = {
                AetherTextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = palette.inkSecondary)
                }
            },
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
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherTextButton(onClick = viewModel::replaceOnRestore) {
                    Text("Replace", color = palette.accent)
                }
            },
            dismissButton = {
                AetherTextButton(onClick = viewModel::dismissRestoreConflict) {
                    Text("Cancel", color = palette.inkSecondary)
                }
            },
        )
    }
}

@Composable
private fun TrashRow(
    item: TrashItem,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    val palette = AetherTheme.palette
    var menuExpanded by remember { mutableStateOf(false) }
    val ext = FileFormatters.extractExtension(item.originalName, item.isDirectory)
    val category = FileFormatters.classifyCategory(item.isDirectory, ext, item.mimeType)

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.surfacePrimary,
        border = BorderStroke(1.dp, palette.borderSubtle),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = AetherSpacing.sm, end = AetherSpacing.xxs, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AetherFileThumbnail(
                filePath = item.trashedLocalPath,
                category = category,
                isDirectory = item.isDirectory,
                isPdf = ext.equals("pdf", ignoreCase = true),
                size = 48.dp,
            )
            Spacer(modifier = Modifier.width(AetherSpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.originalName,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${FileFormatters.formatBytes(item.sizeBytes)} · ${item.remainingDays()} day(s) left",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "Item actions", tint = palette.inkSecondary)
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = palette.surfaceElevated,
                ) {
                    DropdownMenuItem(
                        text = { Text("Restore") },
                        leadingIcon = { Icon(Icons.Outlined.RestoreFromTrash, null, tint = palette.accent) },
                        onClick = {
                            menuExpanded = false
                            onRestore()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Delete", color = palette.destructive) },
                        leadingIcon = { Icon(Icons.Outlined.DeleteForever, null, tint = palette.destructive) },
                        onClick = {
                            menuExpanded = false
                            onDelete()
                        },
                    )
                }
            }
        }
    }
}
