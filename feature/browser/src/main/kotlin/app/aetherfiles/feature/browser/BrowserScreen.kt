package app.aetherfiles.feature.browser

import app.aetherfiles.core.designsystem.components.AetherTextButton
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DriveFileRenameOutline
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.ViewColumn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBreadcrumbBar
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherConfirmTrashDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.AetherRecentSearchRow
import app.aetherfiles.core.designsystem.components.firstPage
import app.aetherfiles.core.designsystem.components.rememberLoadOnScrollCount
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.ClipboardMode
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.ViewMode
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.feature.viewer.PdfLockUnlockDialog

@Composable
fun BrowserScreen(
    isWideScreen: Boolean,
    isDrawerOpen: Boolean,
    initialLocation: StorageReference?,
    browseRequestId: Int,
    onOpenDrawer: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenFileExternal: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BrowserViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var dualPaneRequested by remember(isWideScreen) { mutableStateOf(isWideScreen) }
    val showDualPane = isWideScreen && dualPaneRequested

    var isSearchActive by remember { mutableStateOf(false) }
    var showSortDialog by remember { mutableStateOf(false) }
    var createDialogState by remember { mutableStateOf<Pair<PaneId, Boolean>?>(null) }
    var renameDialogState by remember { mutableStateOf<Pair<PaneId, FileEntry>?>(null) }
    var compressDialogState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    var extractDialogState by remember { mutableStateOf<Pair<PaneId, FileEntry>?>(null) }
    var mergePdfsState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    var imagesToPdfState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    var showFabMenu by remember { mutableStateOf(false) }
    var pendingTrash by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }

    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.refreshAll()
    }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshAll()
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refreshAll()
        onPauseOrDispose { }
    }

    LaunchedEffect(browseRequestId) {
        viewModel.handleBrowseRequest(browseRequestId, initialLocation)
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearSnackbar()
    }

    val activePane = state.pane(state.activePane)
    val canBrowseLocal = state.permissionState?.canBrowseLocalDirectly == true

    val closeSearch: () -> Unit = {
        isSearchActive = false
        viewModel.recordSearch(activePane.folderFilter.query)
        viewModel.clearCurrentFolderFilter(state.activePane)
    }

    // Back order: clear selection, close search, go to parent folder, then hand off to the app back stack.
    BackHandler(enabled = !isDrawerOpen && (activePane.hasSelection || isSearchActive || activePane.canNavigateUp)) {
        when {
            activePane.hasSelection -> viewModel.clearSelection(state.activePane)
            isSearchActive -> closeSearch()
            activePane.canNavigateUp -> viewModel.navigateUp(state.activePane)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            val clipboard = state.clipboard
            if (!activePane.hasSelection && (clipboard != null || activePane.capabilities.canCreateChild)) {
                if (clipboard != null) {
                    // Smart contextual quick-actions FAB when Copy / Cut is active
                    Column(
                        horizontalAlignment = Alignment.End,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (activePane.capabilities.canCreateChild) {
                                SmallFloatingActionButton(
                                    onClick = { createDialogState = state.activePane to true },
                                    containerColor = palette.surfaceElevated,
                                    contentColor = palette.inkPrimary,
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New folder")
                                }
                            }
                            SmallFloatingActionButton(
                                onClick = viewModel::clearClipboard,
                                containerColor = palette.surfaceElevated,
                                contentColor = palette.destructive,
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(Icons.Outlined.Close, contentDescription = "Cancel clipboard")
                            }
                        }
                        if (activePane.capabilities.canCreateChild) {
                            ExtendedFloatingActionButton(
                                onClick = { viewModel.pasteClipboardHere(state.activePane) },
                                containerColor = palette.accent,
                                contentColor = palette.accentOn,
                                shape = RoundedCornerShape(16.dp),
                                icon = { Icon(Icons.Outlined.ContentPaste, contentDescription = null) },
                                text = {
                                    val label = if (clipboard.mode == ClipboardMode.COPY) {
                                        "Paste (${clipboard.entries.size})"
                                    } else {
                                        "Move Here (${clipboard.entries.size})"
                                    }
                                    Text(label)
                                },
                            )
                        }
                    }
                } else {
                    Box {
                        FloatingActionButton(
                            onClick = { showFabMenu = true },
                            containerColor = palette.accent,
                            contentColor = palette.accentOn,
                            shape = RoundedCornerShape(16.dp),
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = "Quick actions")
                        }
                        DropdownMenu(
                            expanded = showFabMenu,
                            onDismissRequest = { showFabMenu = false },
                            containerColor = palette.surfaceElevated,
                        ) {
                            DropdownMenuItem(
                                text = { Text("New Folder", color = palette.inkPrimary) },
                                leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, null, tint = palette.accent) },
                                onClick = {
                                    showFabMenu = false
                                    createDialogState = state.activePane to true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("New File", color = palette.inkPrimary) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.NoteAdd, null, tint = palette.accent) },
                                onClick = {
                                    showFabMenu = false
                                    createDialogState = state.activePane to false
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (activePane.hasSelection) {
                SelectionActionBar(
                    selected = activePane.selectedEntries,
                    showDualPaneActions = showDualPane,
                    onClear = { viewModel.clearSelection(state.activePane) },
                    onSelectAll = { viewModel.selectAll(state.activePane) },
                    onCopy = { viewModel.copyToClipboard(state.activePane, activePane.selectedEntries) },
                    onCut = { viewModel.cutToClipboard(state.activePane, activePane.selectedEntries) },
                    onCopyOtherPane = { viewModel.transferSelectionToOtherPane(state.activePane, move = false) },
                    onMoveOtherPane = { viewModel.transferSelectionToOtherPane(state.activePane, move = true) },
                    onRename = {
                        activePane.selectedEntries.singleOrNull()?.let { renameDialogState = state.activePane to it }
                    },
                    onProperties = {
                        activePane.selectedEntries.singleOrNull()?.let(viewModel::inspectProperties)
                    },
                    onFavorite = {
                        activePane.selectedEntries.singleOrNull()?.let(viewModel::toggleFavorite)
                    },
                    onShare = {
                        val uris = activePane.selectedEntries.mapNotNull {
                            viewModel.resolveShareableUri(it.reference)
                        }
                        if (uris.isNotEmpty()) {
                            val shareIntent = if (uris.size == 1) {
                                Intent(Intent.ACTION_SEND).apply {
                                    type = activePane.selectedEntries.first().mimeType ?: "*/*"
                                    putExtra(Intent.EXTRA_STREAM, uris.first())
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            } else {
                                Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                    type = "*/*"
                                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            }
                            runCatching { context.startActivity(Intent.createChooser(shareIntent, "Share via")) }
                        }
                    },
                    onDelete = { pendingTrash = state.activePane to activePane.selectedEntries },
                    onCompress = { compressDialogState = state.activePane to activePane.selectedEntries },
                    onLockUnlockPdf = {
                        activePane.selectedEntries.singleOrNull()?.let {
                            viewModel.startPdfLockOrUnlock(state.activePane, it)
                        }
                    },
                    onMergePdfs = { mergePdfsState = state.activePane to activePane.selectedEntries },
                    onImagesToPdf = { imagesToPdfState = state.activePane to activePane.selectedEntries },
                )
            } else if (isSearchActive) {
                BrowserSearchBar(
                    folderLabel = activePane.breadcrumbs.lastOrNull()?.label ?: "this folder",
                    query = activePane.folderFilter.query,
                    recentSearches = state.recentSearches,
                    onOpenDrawer = onOpenDrawer,
                    onQueryChange = { viewModel.updateFolderQuery(state.activePane, it) },
                    onSubmit = { viewModel.recordSearch(activePane.folderFilter.query) },
                    onClose = closeSearch,
                )
            } else {
                BrowserTopBar(
                    title = activePane.breadcrumbs.lastOrNull()?.label ?: "Browse",
                    canNavigateUp = activePane.canNavigateUp,
                    hasActiveFilter = activePane.folderFilter.isActive,
                    viewMode = state.viewMode,
                    isWideScreen = isWideScreen,
                    dualPaneEnabled = showDualPane,
                    onOpenDrawer = onOpenDrawer,
                    onNavigateUp = { viewModel.navigateUp(state.activePane) },
                    onOpenSearch = { isSearchActive = true },
                    onOpenSort = { showSortDialog = true },
                    onToggleViewMode = {
                        viewModel.setViewMode(if (state.viewMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST)
                    },
                    onToggleDualPane = { dualPaneRequested = !dualPaneRequested },
                )
            }

            if (isSearchActive && activePane.folderFilter.isActive && !activePane.hasSelection) {
                SearchStatusLine(
                    matchCount = activePane.visibleEntries.size,
                    isSearching = activePane.isNestedSearching,
                )
            }

            if (activePane.isNestedSearching) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.accent,
                    trackColor = palette.surfaceSecondary,
                )
            }

            // Active background transfer progress strip
            if (state.activeOperations.isNotEmpty()) {
                val op = state.activeOperations.first()
                Surface(
                    onClick = onOpenTransfers,
                    color = palette.accentSubtle,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = AetherSpacing.md, vertical = 8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "${op.title} · ${op.currentItemName ?: ""}",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${(op.fraction * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium,
                                color = palette.accent,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            progress = { op.fraction },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(3.dp)),
                            color = palette.accent,
                            trackColor = palette.surfaceElevated,
                        )
                    }
                }
            }

            // Main single-pane or adaptive dual-pane body
            if (state.toolBusyMessage != null) {
                Surface(color = palette.surfacePrimary) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.md, vertical = 6.dp)) {
                        Text(
                            text = state.toolBusyMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth().height(3.dp),
                            color = palette.accent,
                            trackColor = palette.surfaceSecondary,
                        )
                    }
                }
            }

            if (showDualPane) {
                Row(modifier = Modifier.fillMaxSize()) {
                    BrowserPaneContent(
                        pane = state.primaryPane,
                        isActive = state.activePane == PaneId.PRIMARY,
                        viewMode = state.viewMode,
                        favoriteKeys = state.favoriteKeys,
                        canBrowseLocalDirectly = canBrowseLocal,
                        showPaneHeader = true,
                        onFocusPane = { viewModel.setActivePane(PaneId.PRIMARY) },
                        onOpenDrawer = onOpenDrawer,
                        onNavigateUp = { viewModel.navigateUp(PaneId.PRIMARY) },
                        onBreadcrumbClick = { viewModel.openDirectory(PaneId.PRIMARY, it) },
                        onEntryClick = { entry ->
                            if (state.primaryPane.hasSelection) {
                                viewModel.toggleSelection(PaneId.PRIMARY, entry)
                            } else if (entry.isDirectory) {
                                viewModel.openDirectory(PaneId.PRIMARY, entry.reference)
                            } else {
                                viewModel.recordSearch(activePane.folderFilter.query)
                                onOpenFileExternal(entry)
                            }
                        },
                        onEntryLongClick = { viewModel.toggleSelection(PaneId.PRIMARY, it) },
                        onSetSelection = { viewModel.setSelection(PaneId.PRIMARY, it) },
                        onCopyEntry = { viewModel.copyToClipboard(PaneId.PRIMARY, listOf(it)) },
                        onCutEntry = { viewModel.cutToClipboard(PaneId.PRIMARY, listOf(it)) },
                        onRenameEntry = { renameDialogState = PaneId.PRIMARY to it },
                        onDeleteEntry = { pendingTrash = PaneId.PRIMARY to listOf(it) },
                        onPropertiesEntry = viewModel::inspectProperties,
                        onToggleFavorite = viewModel::toggleFavorite,
                        isArchiveEntry = viewModel::isArchiveEntry,
                        onExtractArchive = { extractDialogState = PaneId.PRIMARY to it },
                        onPdfLockUnlock = { viewModel.startPdfLockOrUnlock(PaneId.PRIMARY, it) },
                        onRetry = viewModel::refreshAll,
                        onGrantPermission = {
                            val intent = viewModel.buildAllFilesIntent()
                            if (intent != null) allFilesLauncher.launch(intent)
                            else mediaPermLauncher.launch(viewModel.runtimeMediaPermissions())
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                    VerticalDivider(color = palette.border)
                    BrowserPaneContent(
                        pane = state.secondaryPane,
                        isActive = state.activePane == PaneId.SECONDARY,
                        viewMode = state.viewMode,
                        favoriteKeys = state.favoriteKeys,
                        canBrowseLocalDirectly = canBrowseLocal,
                        showPaneHeader = true,
                        onFocusPane = { viewModel.setActivePane(PaneId.SECONDARY) },
                        onOpenDrawer = onOpenDrawer,
                        onNavigateUp = { viewModel.navigateUp(PaneId.SECONDARY) },
                        onBreadcrumbClick = { viewModel.openDirectory(PaneId.SECONDARY, it) },
                        onEntryClick = { entry ->
                            if (state.secondaryPane.hasSelection) {
                                viewModel.toggleSelection(PaneId.SECONDARY, entry)
                            } else if (entry.isDirectory) {
                                viewModel.openDirectory(PaneId.SECONDARY, entry.reference)
                            } else {
                                viewModel.recordSearch(activePane.folderFilter.query)
                                onOpenFileExternal(entry)
                            }
                        },
                        onEntryLongClick = { viewModel.toggleSelection(PaneId.SECONDARY, it) },
                        onSetSelection = { viewModel.setSelection(PaneId.SECONDARY, it) },
                        onCopyEntry = { viewModel.copyToClipboard(PaneId.SECONDARY, listOf(it)) },
                        onCutEntry = { viewModel.cutToClipboard(PaneId.SECONDARY, listOf(it)) },
                        onRenameEntry = { renameDialogState = PaneId.SECONDARY to it },
                        onDeleteEntry = { pendingTrash = PaneId.SECONDARY to listOf(it) },
                        onPropertiesEntry = viewModel::inspectProperties,
                        onToggleFavorite = viewModel::toggleFavorite,
                        isArchiveEntry = viewModel::isArchiveEntry,
                        onExtractArchive = { extractDialogState = PaneId.SECONDARY to it },
                        onPdfLockUnlock = { viewModel.startPdfLockOrUnlock(PaneId.SECONDARY, it) },
                        onRetry = viewModel::refreshAll,
                        onGrantPermission = {
                            val intent = viewModel.buildAllFilesIntent()
                            if (intent != null) allFilesLauncher.launch(intent)
                            else mediaPermLauncher.launch(viewModel.runtimeMediaPermissions())
                        },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                    )
                }
            } else {
                BrowserPaneContent(
                    pane = state.primaryPane,
                    isActive = true,
                    viewMode = state.viewMode,
                    favoriteKeys = state.favoriteKeys,
                    canBrowseLocalDirectly = canBrowseLocal,
                    showPaneHeader = false,
                    onFocusPane = { viewModel.setActivePane(PaneId.PRIMARY) },
                    onOpenDrawer = onOpenDrawer,
                    onNavigateUp = { viewModel.navigateUp(PaneId.PRIMARY) },
                    onBreadcrumbClick = { viewModel.openDirectory(PaneId.PRIMARY, it) },
                    onEntryClick = { entry ->
                        if (state.primaryPane.hasSelection) {
                            viewModel.toggleSelection(PaneId.PRIMARY, entry)
                        } else if (entry.isDirectory) {
                            viewModel.openDirectory(PaneId.PRIMARY, entry.reference)
                        } else {
                            viewModel.recordSearch(activePane.folderFilter.query)
                            onOpenFileExternal(entry)
                        }
                    },
                    onEntryLongClick = { viewModel.toggleSelection(PaneId.PRIMARY, it) },
                        onSetSelection = { viewModel.setSelection(PaneId.PRIMARY, it) },
                    onCopyEntry = { viewModel.copyToClipboard(PaneId.PRIMARY, listOf(it)) },
                    onCutEntry = { viewModel.cutToClipboard(PaneId.PRIMARY, listOf(it)) },
                    onRenameEntry = { renameDialogState = PaneId.PRIMARY to it },
                    onDeleteEntry = { pendingTrash = PaneId.PRIMARY to listOf(it) },
                    onPropertiesEntry = viewModel::inspectProperties,
                    onToggleFavorite = viewModel::toggleFavorite,
                    isArchiveEntry = viewModel::isArchiveEntry,
                    onExtractArchive = { extractDialogState = PaneId.PRIMARY to it },
                    onPdfLockUnlock = { viewModel.startPdfLockOrUnlock(PaneId.PRIMARY, it) },
                    onRetry = viewModel::refreshAll,
                    onGrantPermission = {
                        val intent = viewModel.buildAllFilesIntent()
                        if (intent != null) allFilesLauncher.launch(intent)
                        else mediaPermLauncher.launch(viewModel.runtimeMediaPermissions())
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    // Dialogs
    pendingTrash?.let { (paneId, entries) ->
        AetherConfirmTrashDialog(
            names = entries.map { it.name },
            onConfirm = {
                pendingTrash = null
                viewModel.moveToTrash(paneId, entries)
            },
            onDismiss = { pendingTrash = null },
        )
    }

    createDialogState?.let { (paneId, isFolder) ->
        CreateItemDialog(
            isFolder = isFolder,
            onDismiss = { createDialogState = null },
            onConfirm = { name ->
                if (isFolder) viewModel.createFolder(paneId, name)
                else viewModel.createFile(paneId, name)
                createDialogState = null
            },
        )
    }

    renameDialogState?.let { (paneId, entry) ->
        RenameDialog(
            entry = entry,
            onDismiss = { renameDialogState = null },
            onConfirm = { newName ->
                viewModel.renameEntry(paneId, entry, newName)
                renameDialogState = null
            },
        )
    }

    if (showSortDialog) {
        SortDialog(
            sortSpec = state.sortSpec,
            onUpdateSort = viewModel::updateSort,
            onDismiss = { showSortDialog = false },
        )
    }

    state.inspectedMetadata?.let { meta ->
        FilePropertiesDialog(
            metadata = meta,
            onDismiss = viewModel::dismissProperties,
        )
    }

    state.pendingConflict?.let { conflict ->
        ConflictResolutionDialog(
            prompt = conflict,
            onResolve = viewModel::resolveConflict,
        )
    }

    state.pendingPdfLock?.let { prompt ->
        PdfLockUnlockDialog(
            isLocked = prompt.isLocked,
            fileName = prompt.entry.name,
            onDismiss = viewModel::dismissPdfLockPrompt,
            onConfirm = { password, inPlace -> viewModel.confirmPdfLockOrUnlock(password, inPlace) },
        )
    }

    compressDialogState?.let { (paneId, entries) ->
        val defaultName = if (entries.size == 1) entries.first().name.substringBeforeLast('.') else "Archive"
        CompressZipDialog(
            defaultName = defaultName.ifBlank { "Archive" },
            itemCount = entries.size,
            onDismiss = { compressDialogState = null },
            onConfirm = { name, password ->
                compressDialogState = null
                viewModel.compressSelection(paneId, entries, name, password)
            },
        )
    }

    extractDialogState?.let { (paneId, entry) ->
        ExtractArchiveDialog(
            archiveName = entry.name,
            onDismiss = { extractDialogState = null },
            onExtract = { toSubfolder ->
                extractDialogState = null
                viewModel.extractArchive(paneId, entry, toSubfolder)
            },
        )
    }

    state.pendingExtractPassword?.let { prompt ->
        ArchivePasswordDialog(
            archiveName = prompt.entry.name,
            error = prompt.error,
            onDismiss = viewModel::dismissExtractPasswordPrompt,
            onConfirm = { pwd ->
                viewModel.extractArchive(prompt.paneId, prompt.entry, prompt.toSubfolder, password = pwd)
            },
        )
    }

    mergePdfsState?.let { (paneId, entries) ->
        OutputFileNameDialog(
            title = "Merge ${entries.size} PDFs",
            label = "Output PDF name",
            defaultName = "Merged",
            confirmLabel = "Merge",
            onDismiss = { mergePdfsState = null },
            onConfirm = { name ->
                mergePdfsState = null
                viewModel.mergePdfs(paneId, entries, name)
            },
        )
    }

    imagesToPdfState?.let { (paneId, entries) ->
        OutputFileNameDialog(
            title = "Create PDF from ${entries.size} image(s)",
            label = "PDF name",
            defaultName = "Images",
            confirmLabel = "Create PDF",
            onDismiss = { imagesToPdfState = null },
            onConfirm = { name ->
                imagesToPdfState = null
                viewModel.createPdfFromImages(paneId, entries, name)
            },
        )
    }
}

@Composable
private fun BrowserTopBar(
    title: String,
    canNavigateUp: Boolean,
    hasActiveFilter: Boolean,
    viewMode: ViewMode,
    isWideScreen: Boolean,
    dualPaneEnabled: Boolean,
    onOpenDrawer: () -> Unit,
    onNavigateUp: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSort: () -> Unit,
    onToggleViewMode: () -> Unit,
    onToggleDualPane: () -> Unit,
) {
    val palette = AetherTheme.palette
    Surface(color = palette.surfacePrimary) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AetherSpacing.xs, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Open navigation menu",
                        tint = palette.inkPrimary,
                    )
                }
                if (canNavigateUp) {
                    IconButton(onClick = onNavigateUp) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Parent folder",
                            tint = palette.inkPrimary,
                        )
                    }
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                )
                IconButton(onClick = onOpenSearch) {
                    Icon(
                        imageVector = Icons.Outlined.Search,
                        contentDescription = "Search this folder",
                        tint = if (hasActiveFilter) palette.accent else palette.inkPrimary,
                    )
                }
                IconButton(onClick = onOpenSort) {
                    Icon(
                        Icons.AutoMirrored.Outlined.Sort,
                        contentDescription = "Sort order",
                        tint = palette.inkPrimary,
                    )
                }
                IconButton(onClick = onToggleViewMode) {
                    Icon(
                        imageVector = if (viewMode == ViewMode.LIST) Icons.Outlined.GridView else Icons.AutoMirrored.Outlined.ViewList,
                        contentDescription = "Switch layout",
                        tint = palette.inkPrimary,
                    )
                }
                if (isWideScreen) {
                    IconButton(onClick = onToggleDualPane) {
                        Icon(
                            imageVector = Icons.Outlined.ViewColumn,
                            contentDescription = "Toggle dual pane",
                            tint = if (dualPaneEnabled) palette.accent else palette.inkSecondary,
                        )
                    }
                }
            }
            HorizontalDivider(color = palette.border)
        }
    }
}

@Composable
private fun BrowserSearchBar(
    folderLabel: String,
    query: String,
    recentSearches: List<String>,
    onOpenDrawer: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onClose: () -> Unit,
) {
    val palette = AetherTheme.palette
    Surface(color = palette.surfacePrimary) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AetherSpacing.xs, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Open navigation menu",
                        tint = palette.inkPrimary,
                    )
                }
                AetherCompactSearchField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = "Search in $folderLabel",
                    onSearch = onSubmit,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Outlined.Close, contentDescription = "Close search", tint = palette.inkPrimary)
                }
            }
            if (query.isEmpty()) {
                AetherRecentSearchRow(searches = recentSearches, onSelect = onQueryChange)
            }
            HorizontalDivider(color = palette.border)
        }
    }
}

@Composable
private fun SearchStatusLine(
    matchCount: Int,
    isSearching: Boolean,
) {
    val palette = AetherTheme.palette
    Text(
        text = when {
            isSearching -> "Searching… $matchCount found"
            matchCount == 1 -> "1 match"
            else -> "$matchCount matches"
        },
        style = MaterialTheme.typography.labelMedium,
        color = palette.inkSecondary,
        maxLines = 1,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AetherSpacing.md, vertical = 4.dp),
    )
}

@Composable
private fun SelectionActionBar(
    selected: List<FileEntry>,
    showDualPaneActions: Boolean,
    onClear: () -> Unit,
    onSelectAll: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onCopyOtherPane: () -> Unit,
    onMoveOtherPane: () -> Unit,
    onRename: () -> Unit,
    onProperties: () -> Unit,
    onFavorite: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onCompress: () -> Unit,
    onLockUnlockPdf: () -> Unit,
    onMergePdfs: () -> Unit,
    onImagesToPdf: () -> Unit,
) {
    val palette = AetherTheme.palette
    var showOverflow by remember { mutableStateOf(false) }

    Surface(color = palette.accentSubtle) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = AetherSpacing.xs, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Outlined.Close, contentDescription = "Clear selection", tint = palette.inkPrimary)
                }
                Text(
                    text = "${selected.size} selected",
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = if (showDualPaneActions) onCopyOtherPane else onCopy) {
                    Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy", tint = palette.inkPrimary)
                }
                IconButton(onClick = if (showDualPaneActions) onMoveOtherPane else onCut) {
                    Icon(
                        imageVector = if (showDualPaneActions) Icons.AutoMirrored.Outlined.DriveFileMove else Icons.Outlined.ContentCut,
                        contentDescription = "Move",
                        tint = palette.inkPrimary,
                    )
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Outlined.DeleteOutline, contentDescription = "Delete", tint = palette.destructive)
                }
                Box {
                    IconButton(onClick = { showOverflow = true }) {
                        Icon(Icons.Outlined.MoreVert, contentDescription = "More actions", tint = palette.inkPrimary)
                    }
                    DropdownMenu(
                        expanded = showOverflow,
                        onDismissRequest = { showOverflow = false },
                        containerColor = palette.surfaceElevated,
                    ) {
                        DropdownMenuItem(
                            text = { Text("Select All") },
                            leadingIcon = { Icon(Icons.Outlined.SelectAll, null) },
                            onClick = {
                                showOverflow = false
                                onSelectAll()
                            },
                        )
                        if (selected.size == 1 && selected.first().capabilities.canRename) {
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                                onClick = {
                                    showOverflow = false
                                    onRename()
                                },
                            )
                        }
                        if (selected.size == 1) {
                            DropdownMenuItem(
                                text = { Text("Properties") },
                                leadingIcon = { Icon(Icons.Outlined.Info, null) },
                                onClick = {
                                    showOverflow = false
                                    onProperties()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Toggle Favorite") },
                                leadingIcon = { Icon(Icons.Outlined.StarOutline, null) },
                                onClick = {
                                    showOverflow = false
                                    onFavorite()
                                },
                            )
                        }
                        if (selected.none { it.isDirectory }) {
                            DropdownMenuItem(
                                text = { Text("Share") },
                                leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                onClick = {
                                    showOverflow = false
                                    onShare()
                                },
                            )
                        }
                        val allLocal = selected.isNotEmpty() && selected.all {
                            it.reference.providerId == LocalStorageProvider.PROVIDER_ID
                        }
                        if (allLocal) {
                            DropdownMenuItem(
                                text = { Text("Compress to ZIP") },
                                leadingIcon = { Icon(Icons.Outlined.FolderZip, null) },
                                onClick = {
                                    showOverflow = false
                                    onCompress()
                                },
                            )
                            val allPdfs = selected.all { !it.isDirectory && it.extension.equals("pdf", ignoreCase = true) }
                            val allImages = selected.all { !it.isDirectory && it.category == FileCategory.IMAGES }
                            if (allPdfs && selected.size == 1) {
                                DropdownMenuItem(
                                    text = { Text("Lock / Unlock PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                                    onClick = {
                                        showOverflow = false
                                        onLockUnlockPdf()
                                    },
                                )
                            }
                            if (allPdfs && selected.size >= 2) {
                                DropdownMenuItem(
                                    text = { Text("Merge PDFs") },
                                    leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null) },
                                    onClick = {
                                        showOverflow = false
                                        onMergePdfs()
                                    },
                                )
                            }
                            if (allImages) {
                                DropdownMenuItem(
                                    text = { Text("Create PDF") },
                                    leadingIcon = { Icon(Icons.Outlined.PictureAsPdf, null) },
                                    onClick = {
                                        showOverflow = false
                                        onImagesToPdf()
                                    },
                                )
                            }
                        }
                    }
                }
            }
            HorizontalDivider(color = palette.border)
        }
    }
}

@Composable
private fun BrowserPaneContent(
    pane: BrowserPaneState,
    isActive: Boolean,
    viewMode: ViewMode,
    favoriteKeys: Set<String>,
    canBrowseLocalDirectly: Boolean,
    showPaneHeader: Boolean,
    onFocusPane: () -> Unit,
    onOpenDrawer: () -> Unit,
    onNavigateUp: () -> Unit,
    onBreadcrumbClick: (StorageReference) -> Unit,
    onEntryClick: (FileEntry) -> Unit,
    onEntryLongClick: (FileEntry) -> Unit,
    onSetSelection: (Set<String>) -> Unit,
    onCopyEntry: (FileEntry) -> Unit,
    onCutEntry: (FileEntry) -> Unit,
    onRenameEntry: (FileEntry) -> Unit,
    onDeleteEntry: (FileEntry) -> Unit,
    onPropertiesEntry: (FileEntry) -> Unit,
    onToggleFavorite: (FileEntry) -> Unit,
    isArchiveEntry: (FileEntry) -> Boolean,
    onExtractArchive: (FileEntry) -> Unit,
    onPdfLockUnlock: (FileEntry) -> Unit,
    onRetry: () -> Unit,
    onGrantPermission: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    Column(
        modifier = modifier
            .background(if (isActive) palette.canvas else palette.surfaceSecondary.copy(alpha = 0.45f)),
    ) {
        if (showPaneHeader) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (isActive) palette.surfacePrimary else palette.surfaceSecondary)
                    .padding(horizontal = AetherSpacing.sm, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (pane.paneId == PaneId.PRIMARY) "Left Pane" else "Right Pane",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isActive) palette.accent else palette.inkSecondary,
                )
                AetherTextButton(
                    onClick = {
                        onFocusPane()
                        onOpenDrawer()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text("Locations", color = palette.accent, style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        if (pane.breadcrumbs.isNotEmpty()) {
            AetherBreadcrumbBar(
                segments = pane.breadcrumbs,
                onSegmentClick = {
                    onFocusPane()
                    onBreadcrumbClick(it.reference)
                },
            )
        }

        val folderKey = pane.currentDirectory?.stableKey.orEmpty()
        val scrollMemory = remember { mutableMapOf<String, Pair<Int, Int>>() }
        var dragBaseSelection by remember { mutableStateOf(emptySet<String>()) }
        var dragAnchorKey by remember { mutableStateOf<String?>(null) }
        val onDragSelectStart: (String) -> Unit = { key ->
            onFocusPane()
            dragBaseSelection = pane.selectedKeys
            dragAnchorKey = key
            onSetSelection(pane.selectedKeys + key)
        }
        val onDragSelectExtend: (String) -> Unit = { key ->
            dragAnchorKey?.let { anchor ->
                onSetSelection(dragBaseSelection + keysBetween(pane.visibleEntries, anchor, key))
            }
        }

        when {
            pane.isLoading && pane.visibleEntries.isEmpty() -> AetherLoadingState(message = "Reading folder...")
            pane.isPermissionError && !canBrowseLocalDirectly -> AetherEmptyState(
                title = "Storage access is off",
                subtitle = "Aether Files needs All Files Access to show this folder.",
                icon = Icons.Outlined.Lock,
                actionLabel = "Turn On",
                onActionClick = onGrantPermission,
            )
            pane.isPermissionError && canBrowseLocalDirectly -> {
                AetherEmptyState(
                    title = "Protected system folder",
                    subtitle = "Android restricts direct access to system app folders such as Android/data.",
                    icon = Icons.Outlined.Lock,
                    actionLabel = if (pane.canNavigateUp) "Go Back" else null,
                    onActionClick = if (pane.canNavigateUp) onNavigateUp else null,
                )
            }
            pane.errorMessage != null -> AetherErrorState(
                title = "Unable to open folder",
                message = pane.errorMessage,
                onRetry = onRetry,
            )
            pane.visibleEntries.isEmpty() -> AetherEmptyState(
                title = if (pane.folderFilter.isActive) "No matching items" else "This folder is empty",
                subtitle = if (pane.folderFilter.isActive) {
                    "Try adjusting your search or filter criteria."
                } else {
                    "Create a new folder or file, or open the left menu to switch storage."
                },
            )
            viewMode == ViewMode.LIST -> {
                val listState = remember(folderKey) {
                    val (index, offset) = scrollMemory[folderKey] ?: (0 to 0)
                    LazyListState(index, offset)
                }
                DisposableEffect(folderKey) {
                    onDispose {
                        scrollMemory[folderKey] = listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset
                    }
                }
                val shownCount = rememberLoadOnScrollCount(
                    total = pane.visibleEntries.size,
                    resetKey = pane.currentDirectory to pane.folderFilter.query,
                    lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
                    minimumCount = (scrollMemory[folderKey]?.first ?: 0) + 60,
                )
                val dragSelect = rememberDragToSelect(
                    keyAt = listState::keyAt,
                    onStart = onDragSelectStart,
                    onExtend = onDragSelectExtend,
                    scrollBy = { listState.scrollBy(it) },
                )
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().dragToSelect(dragSelect),
                    contentPadding = PaddingValues(
                        start = AetherSpacing.md,
                        end = AetherSpacing.md,
                        top = AetherSpacing.xxs,
                        bottom = 104.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(pane.visibleEntries.firstPage(shownCount), key = { it.reference.stableKey }) { entry ->
                        FileListRow(
                            entry = entry,
                            isSelected = entry.reference.stableKey in pane.selectedKeys,
                            isFavorite = entry.reference.stableKey in favoriteKeys,
                            onClick = {
                                onFocusPane()
                                onEntryClick(entry)
                            },
                            onLongClick = {
                                onFocusPane()
                                onEntryLongClick(entry)
                            },
                            onCopy = { onCopyEntry(entry) },
                            onCut = { onCutEntry(entry) },
                            onRename = { onRenameEntry(entry) },
                            onDelete = { onDeleteEntry(entry) },
                            onProperties = { onPropertiesEntry(entry) },
                            onToggleFavorite = { onToggleFavorite(entry) },
                            isArchive = isArchiveEntry(entry),
                            onExtract = { onExtractArchive(entry) },
                            onPdfLockUnlock = { onPdfLockUnlock(entry) },
                        )
                    }
                }
            }
            else -> {
                val gridState = remember(folderKey) {
                    val (index, offset) = scrollMemory[folderKey] ?: (0 to 0)
                    LazyGridState(index, offset)
                }
                DisposableEffect(folderKey) {
                    onDispose {
                        scrollMemory[folderKey] = gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
                    }
                }
                val shownCount = rememberLoadOnScrollCount(
                    total = pane.visibleEntries.size,
                    resetKey = pane.currentDirectory to pane.folderFilter.query,
                    lastVisibleIndex = { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
                    minimumCount = (scrollMemory[folderKey]?.first ?: 0) + 60,
                )
                val dragSelect = rememberDragToSelect(
                    keyAt = gridState::keyAt,
                    onStart = onDragSelectStart,
                    onExtend = onDragSelectExtend,
                    scrollBy = { gridState.scrollBy(it) },
                )
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    modifier = Modifier.fillMaxSize().dragToSelect(dragSelect),
                    contentPadding = PaddingValues(
                        start = AetherSpacing.md,
                        end = AetherSpacing.md,
                        top = AetherSpacing.xxs,
                        bottom = 104.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(pane.visibleEntries.firstPage(shownCount), key = { it.reference.stableKey }) { entry ->
                        FileGridTile(
                            entry = entry,
                            isSelected = entry.reference.stableKey in pane.selectedKeys,
                            onClick = {
                                onFocusPane()
                                onEntryClick(entry)
                            },
                            onLongClick = {
                                onFocusPane()
                                onEntryLongClick(entry)
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun keysBetween(entries: List<FileEntry>, fromKey: String, toKey: String): Set<String> {
    val from = entries.indexOfFirst { it.reference.stableKey == fromKey }
    val to = entries.indexOfFirst { it.reference.stableKey == toKey }
    if (from < 0 || to < 0) return setOf(toKey)
    return entries.subList(minOf(from, to), maxOf(from, to) + 1).mapTo(HashSet()) { it.reference.stableKey }
}

@Composable
private fun EntryThumbnail(entry: FileEntry, size: Dp) {
    AetherFileThumbnail(
        filePath = entry.reference.id.takeIf { entry.reference.providerId == LocalStorageProvider.PROVIDER_ID },
        category = entry.category,
        isDirectory = entry.isDirectory,
        isPdf = entry.extension.equals("pdf", ignoreCase = true),
        size = size,
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    entry: FileEntry,
    isSelected: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onProperties: () -> Unit,
    onToggleFavorite: () -> Unit,
    isArchive: Boolean,
    onExtract: () -> Unit,
    onPdfLockUnlock: () -> Unit,
) {
    val palette = AetherTheme.palette
    val select = onLongClick
    var menuExpanded by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isSelected) palette.accentSubtle else palette.surfacePrimary,
        border = BorderStroke(1.dp, if (isSelected) palette.accent else palette.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .semantics { onLongClick(label = "Select") { select(); true } },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = AetherSpacing.sm, end = AetherSpacing.xxs, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isSelected) {
                Box(
                    modifier = Modifier.size(42.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = "Selected",
                        tint = palette.accent,
                        modifier = Modifier.size(26.dp),
                    )
                }
            } else {
                EntryThumbnail(entry = entry, size = 42.dp)
            }
            Spacer(modifier = Modifier.width(AetherSpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = entry.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isFavorite) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Icon(
                            imageVector = Icons.Outlined.Star,
                            contentDescription = "Favorite",
                            tint = palette.warmAccent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                val subtitle = if (entry.isDirectory) {
                    val countText = entry.childCount?.let { "$it items" } ?: "Folder"
                    "$countText · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}"
                } else {
                    "${FileFormatters.formatBytes(entry.sizeBytes)} · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Outlined.MoreVert,
                        contentDescription = "Item actions",
                        tint = palette.inkSecondary,
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = palette.surfaceElevated,
                ) {
                    DropdownMenuItem(
                        text = { Text("Copy") },
                        leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
                        onClick = {
                            menuExpanded = false
                            onCopy()
                        },
                    )
                    if (entry.capabilities.canDelete) {
                        DropdownMenuItem(
                            text = { Text("Cut / Move") },
                            leadingIcon = { Icon(Icons.Outlined.ContentCut, null) },
                            onClick = {
                                menuExpanded = false
                                onCut()
                            },
                        )
                    }
                    if (entry.capabilities.canRename) {
                        DropdownMenuItem(
                            text = { Text("Rename") },
                            leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                            onClick = {
                                menuExpanded = false
                                onRename()
                            },
                        )
                    }
                    if (!entry.isDirectory &&
                        entry.reference.providerId == LocalStorageProvider.PROVIDER_ID &&
                        entry.extension.equals("pdf", ignoreCase = true)
                    ) {
                        DropdownMenuItem(
                            text = { Text("Lock / Unlock PDF") },
                            leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                            onClick = {
                                menuExpanded = false
                                onPdfLockUnlock()
                            },
                        )
                    }
                    if (isArchive) {
                        DropdownMenuItem(
                            text = { Text("Extract") },
                            leadingIcon = { Icon(Icons.Outlined.Unarchive, null) },
                            onClick = {
                                menuExpanded = false
                                onExtract()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (isFavorite) "Remove Favorite" else "Add to Favorites") },
                        leadingIcon = { Icon(if (isFavorite) Icons.Outlined.Star else Icons.Outlined.StarOutline, null) },
                        onClick = {
                            menuExpanded = false
                            onToggleFavorite()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Properties") },
                        leadingIcon = { Icon(Icons.Outlined.Info, null) },
                        onClick = {
                            menuExpanded = false
                            onProperties()
                        },
                    )
                    if (entry.capabilities.canDelete) {
                        DropdownMenuItem(
                            text = { Text("Delete", color = palette.destructive) },
                            leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = palette.destructive) },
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
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridTile(
    entry: FileEntry,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val palette = AetherTheme.palette
    val select = onLongClick
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (isSelected) palette.accentSubtle else palette.surfacePrimary,
        border = BorderStroke(1.dp, if (isSelected) palette.accent else palette.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .semantics { onLongClick(label = "Select") { select(); true } },
    ) {
        Column(
            modifier = Modifier.padding(AetherSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                EntryThumbnail(entry = entry, size = 44.dp)
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Outlined.CheckCircle,
                        contentDescription = "Selected",
                        tint = palette.accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Text(
                text = entry.name,
                style = MaterialTheme.typography.titleSmall,
                color = palette.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (entry.isDirectory) {
                    entry.childCount?.let { "$it items" } ?: "Folder"
                } else {
                    FileFormatters.formatBytes(entry.sizeBytes)
                },
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkSecondary,
                maxLines = 1,
            )
        }
    }
}
