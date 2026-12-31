package app.aetherfiles.feature.browser

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.Send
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
import androidx.compose.material.icons.outlined.LockOpen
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
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBar
import app.aetherfiles.core.designsystem.components.AetherBreadcrumbBar
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherConfirmTrashDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherRecentSearchRow
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.theme.AetherShapes
import app.aetherfiles.core.designsystem.theme.AetherSizes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.ClipboardMode
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.model.ViewMode
import app.aetherfiles.core.storage.hasFilePath
import app.aetherfiles.core.storage.local.LocalStorageProvider
import app.aetherfiles.core.storage.localFilePath
import app.aetherfiles.feature.viewer.PdfLockUnlockDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BrowserScreen(
    isWideScreen: Boolean,
    isDrawerOpen: Boolean,
    initialLocation: StorageReference?,
    browseRequestId: Int,
    onOpenDrawer: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenFileExternal: (FileEntry) -> Unit,
    onSend: (List<FileEntry>) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BrowserViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var dualPaneRequested by remember(isWideScreen) { mutableStateOf(isWideScreen) }
    val showDualPane = isWideScreen && dualPaneRequested

    LaunchedEffect(showDualPane) {
        if (!showDualPane && state.activePane != PaneId.PRIMARY) {
            viewModel.setActivePane(PaneId.PRIMARY)
        }
    }

    val effectiveActivePaneId = if (showDualPane) state.activePane else PaneId.PRIMARY
    val activePane = state.pane(effectiveActivePaneId)

    var isSearchActive by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(effectiveActivePaneId, activePane.currentDirectory) {
        isSearchActive = activePane.folderFilter.isActive
    }
    var showSortDialog by remember { mutableStateOf(false) }
    var createDialogState by remember { mutableStateOf<Pair<PaneId, Boolean>?>(null) }
    var renameDialogState by remember { mutableStateOf<Pair<PaneId, FileEntry>?>(null) }
    var compressDialogState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    var extractDialogState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    var mergePdfsState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    var imagesToPdfState by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }
    val fileTools: (PaneId) -> FileTools = { paneId ->
        val targetPane = state.pane(paneId)
        val writable = targetPane.capabilities.canCreateChild ||
            targetPane.currentDirectory?.providerId != LocalStorageProvider.PROVIDER_ID
        FileTools(
            isArchive = viewModel::isArchiveEntry,
            pdfLocked = viewModel::isPdfLocked,
            canWriteOutput = writable,
            compress = { compressDialogState = paneId to it },
            extract = { extractDialogState = paneId to it },
            mergePdfs = { mergePdfsState = paneId to it },
            createPdf = { imagesToPdfState = paneId to it },
            lockOrUnlock = { viewModel.startPdfLockOrUnlock(paneId, it) },
        )
    }
    var showFabMenu by remember { mutableStateOf(false) }
    var pendingTrash by remember { mutableStateOf<Pair<PaneId, List<FileEntry>>?>(null) }

    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshAll()
    }

    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        viewModel.refreshAll()
        viewModel.mediaPermissionsIfAllFilesDeclined()?.let(mediaPermLauncher::launch)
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
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            viewModel.clearSnackbar(msg)
        }
    }

    val selectedEntries = remember(activePane.visibleEntries, activePane.selectedKeys) { activePane.selectedEntries }
    val canBrowseLocal = state.permissionState?.canBrowseLocalDirectly == true

    val closeSearch: () -> Unit = {
        isSearchActive = false
        viewModel.recordSearch(activePane.folderFilter.query)
        viewModel.clearCurrentFolderFilter(effectiveActivePaneId)
    }

    // Back order: clear selection, close search, go to parent folder, then hand off to the app back stack.
    BackHandler(enabled = !isDrawerOpen && (selectedEntries.isNotEmpty() || isSearchActive || activePane.canNavigateUp)) {
        when {
            selectedEntries.isNotEmpty() -> viewModel.clearSelection(effectiveActivePaneId)
            isSearchActive -> closeSearch()
            activePane.canNavigateUp -> viewModel.navigateUp(effectiveActivePaneId)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        floatingActionButton = {
            val clipboard = state.clipboard
            if (selectedEntries.isEmpty() && (clipboard != null || activePane.capabilities.canCreateChild)) {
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
                                    onClick = { createDialogState = effectiveActivePaneId to true },
                                    containerColor = palette.surfaceElevated,
                                    contentColor = palette.inkPrimary,
                                ) {
                                    Icon(Icons.Outlined.CreateNewFolder, contentDescription = "New folder")
                                }
                            }
                            SmallFloatingActionButton(
                                onClick = viewModel::clearClipboard,
                                containerColor = palette.surfaceElevated,
                                contentColor = palette.destructive,
                            ) {
                                Icon(Icons.Outlined.Close, contentDescription = "Cancel clipboard")
                            }
                        }
                        if (activePane.capabilities.canCreateChild) {
                            ExtendedFloatingActionButton(
                                onClick = { viewModel.pasteClipboardHere(effectiveActivePaneId) },
                                containerColor = palette.accent,
                                contentColor = palette.accentOn,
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
                                    createDialogState = effectiveActivePaneId to true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("New File", color = palette.inkPrimary) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.NoteAdd, null, tint = palette.accent) },
                                onClick = {
                                    showFabMenu = false
                                    createDialogState = effectiveActivePaneId to false
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        val share: (List<FileEntry>) -> Unit = { entries ->
            coroutineScope.launch {
                val uris = withContext(Dispatchers.IO) {
                    entries.mapNotNull { viewModel.resolveShareableUri(it.reference) }
                }
                if (uris.isNotEmpty()) {
                    val shareIntent = if (uris.size == 1) {
                        Intent(Intent.ACTION_SEND).apply {
                            type = entries.first().mimeType ?: "*/*"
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
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (selectedEntries.isNotEmpty()) {
                SelectionActionBar(
                    selected = selectedEntries,
                    showDualPaneActions = showDualPane,
                    onClear = { viewModel.clearSelection(effectiveActivePaneId) },
                    onSelectAll = { viewModel.selectAll(effectiveActivePaneId) },
                    onCopy = { viewModel.copyToClipboard(effectiveActivePaneId, selectedEntries) },
                    onCut = { viewModel.cutToClipboard(effectiveActivePaneId, selectedEntries) },
                    onCopyOtherPane = { viewModel.transferSelectionToOtherPane(effectiveActivePaneId, move = false) },
                    onMoveOtherPane = { viewModel.transferSelectionToOtherPane(effectiveActivePaneId, move = true) },
                    onRename = {
                        selectedEntries.singleOrNull()?.let { renameDialogState = effectiveActivePaneId to it }
                    },
                    onProperties = {
                        selectedEntries.singleOrNull()?.let(viewModel::inspectProperties)
                    },
                    onFavorite = {
                        selectedEntries.singleOrNull()?.let(viewModel::toggleFavorite)
                    },
                    isFavorite = selectedEntries.singleOrNull()?.reference?.stableKey in state.favoriteKeys,
                    onShare = { share(selectedEntries) },
                    onDelete = { pendingTrash = effectiveActivePaneId to selectedEntries },
                    onSend = {
                        onSend(selectedEntries)
                        viewModel.clearSelection(effectiveActivePaneId)
                    },
                    tools = fileTools(effectiveActivePaneId),
                )
            } else if (isSearchActive) {
                BrowserSearchBar(
                    folderLabel = activePane.breadcrumbs.lastOrNull()?.label ?: "this folder",
                    query = activePane.folderFilter.query,
                    recentSearches = state.recentSearches,
                    onOpenDrawer = onOpenDrawer,
                    onQueryChange = { viewModel.updateFolderQuery(effectiveActivePaneId, it) },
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
                    onNavigateUp = { viewModel.navigateUp(effectiveActivePaneId) },
                    onOpenSearch = { isSearchActive = true },
                    onOpenSort = { showSortDialog = true },
                    onToggleViewMode = {
                        viewModel.setViewMode(if (state.viewMode == ViewMode.LIST) ViewMode.GRID else ViewMode.LIST)
                    },
                    onToggleDualPane = { dualPaneRequested = !dualPaneRequested },
                )
            }

            if (isSearchActive && activePane.folderFilter.isActive && selectedEntries.isEmpty()) {
                SearchStatusLine(
                    matchCount = activePane.visibleEntries.size,
                    isSearching = activePane.isNestedSearching,
                    isTruncated = activePane.nestedResultsTruncated,
                )
            }

            activePane.listingCappedAt?.let { cap ->
                if (selectedEntries.isEmpty()) ListingCappedLine(cap)
            }

            if (activePane.isNestedSearching) {
                AetherProgressBar(fraction = null, height = 2.dp)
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
                        modifier = Modifier.padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs),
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
                        Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                        AetherProgressBar(fraction = op.fraction)
                    }
                }
            }

            // Main single-pane or adaptive dual-pane body
            if (state.toolBusyMessage != null) {
                Surface(color = palette.surfacePrimary) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs)) {
                        Text(
                            text = state.toolBusyMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.inkSecondary,
                        )
                        Spacer(modifier = Modifier.height(AetherSpacing.xxs))
                        AetherProgressBar(fraction = null)
                    }
                }
            }

            // One pane, built the same way for the single view and for each side of the dual view.
            val paneContent: @Composable (PaneId, Boolean, Modifier) -> Unit = { paneId, dual, paneModifier ->
                val pane = state.pane(paneId)
                BrowserPaneContent(
                    pane = pane,
                    isActive = !dual || state.activePane == paneId,
                    viewMode = state.viewMode,
                    favoriteKeys = state.favoriteKeys,
                    canBrowseLocalDirectly = canBrowseLocal,
                    showPaneHeader = dual,
                    onFocusPane = { viewModel.setActivePane(paneId) },
                    onOpenDrawer = onOpenDrawer,
                    onNavigateUp = { viewModel.navigateUp(paneId) },
                    onBreadcrumbClick = { viewModel.openDirectory(paneId, it) },
                    onEntryClick = { entry ->
                        when {
                            pane.hasSelection -> viewModel.toggleSelection(paneId, entry)
                            entry.isDirectory -> viewModel.openDirectory(paneId, entry.reference)
                            else -> {
                                viewModel.recordSearch(activePane.folderFilter.query)
                                onOpenFileExternal(entry)
                            }
                        }
                    },
                    onEntryLongClick = { viewModel.toggleSelection(paneId, it) },
                    onSetSelection = { viewModel.setSelection(paneId, it) },
                    actions = EntryActions(
                        copy = { viewModel.copyToClipboard(paneId, listOf(it)) },
                        cut = { viewModel.cutToClipboard(paneId, listOf(it)) },
                        rename = { renameDialogState = paneId to it },
                        delete = { pendingTrash = paneId to listOf(it) },
                        properties = viewModel::inspectProperties,
                        toggleFavorite = viewModel::toggleFavorite,
                        send = { onSend(listOf(it)) },
                        share = { share(listOf(it)) },
                        tools = fileTools(paneId),
                    ),
                    onRetry = viewModel::refreshAll,
                    onGrantPermission = {
                        val intent = viewModel.buildAllFilesIntent()
                        if (intent != null) allFilesLauncher.launch(intent)
                        else mediaPermLauncher.launch(viewModel.runtimeMediaPermissions())
                    },
                    modifier = paneModifier,
                )
            }
            if (showDualPane) {
                Row(modifier = Modifier.fillMaxSize()) {
                    paneContent(PaneId.PRIMARY, true, Modifier.weight(1f).fillMaxHeight())
                    VerticalDivider(color = palette.border)
                    paneContent(PaneId.SECONDARY, true, Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                paneContent(PaneId.PRIMARY, false, Modifier.fillMaxSize())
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

    state.pendingPdfLock?.let { prompt ->
        PdfLockUnlockDialog(
            isLocked = prompt.isLocked,
            fileName = prompt.entry.name,
            onDismiss = viewModel::dismissPdfLockPrompt,
            onConfirm = { password, inPlace -> viewModel.confirmPdfLockOrUnlock(password, inPlace) },
        )
    }

    compressDialogState?.let { (paneId, entries) ->
        ToolOutputDialog(
            title = "Compress ${FileFormatters.count(entries.size, "item")}",
            defaultName = suggestedOutputName(entries, "Archive"),
            extension = "zip",
            confirmLabel = "Compress",
            onDismiss = { compressDialogState = null },
            onConfirm = { name, password ->
                compressDialogState = null
                viewModel.compressSelection(paneId, entries, name, password)
            },
        )
    }

    extractDialogState?.let { (paneId, entries) ->
        ExtractArchiveDialog(
            archives = entries,
            onDismiss = { extractDialogState = null },
            onExtract = { toSubfolder ->
                extractDialogState = null
                viewModel.extractArchives(paneId, entries, toSubfolder)
            },
        )
    }

    state.pendingExtractPassword?.let { prompt ->
        ArchivePasswordDialog(
            archiveName = prompt.entry.name,
            error = prompt.error,
            onDismiss = viewModel::dismissExtractPasswordPrompt,
            onConfirm = viewModel::submitExtractPassword,
        )
    }

    mergePdfsState?.let { (paneId, entries) ->
        ToolOutputDialog(
            title = "Merge ${entries.size} PDFs",
            defaultName = suggestedOutputName(entries, "Merged"),
            extension = "pdf",
            confirmLabel = "Merge",
            onDismiss = { mergePdfsState = null },
            onConfirm = { name, password ->
                mergePdfsState = null
                viewModel.mergePdfs(paneId, entries, name, password)
            },
        )
    }

    imagesToPdfState?.let { (paneId, entries) ->
        ToolOutputDialog(
            title = "Create PDF from ${FileFormatters.count(entries.size, "image")}",
            defaultName = suggestedOutputName(entries, "Images"),
            extension = "pdf",
            confirmLabel = "Create PDF",
            onDismiss = { imagesToPdfState = null },
            onConfirm = { name, password ->
                imagesToPdfState = null
                viewModel.createPdfFromImages(paneId, entries, name, password)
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
    AetherBar {
        AetherIconButton(Icons.Outlined.Menu, "Open navigation menu", onOpenDrawer)
        if (canNavigateUp) {
            AetherIconButton(Icons.AutoMirrored.Outlined.ArrowBack, "Parent folder", onNavigateUp)
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = palette.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = AetherSpacing.xxs),
        )
        AetherIconButton(
            Icons.Outlined.Search,
            "Search this folder",
            onOpenSearch,
            tint = if (hasActiveFilter) palette.accent else palette.inkPrimary,
        )
        AetherIconButton(Icons.AutoMirrored.Outlined.Sort, "Sort order", onOpenSort)
        AetherIconButton(
            if (viewMode == ViewMode.LIST) Icons.Outlined.GridView else Icons.AutoMirrored.Outlined.ViewList,
            if (viewMode == ViewMode.LIST) "Show as grid" else "Show as list",
            onToggleViewMode,
        )
        if (isWideScreen) {
            AetherIconButton(
                Icons.Outlined.ViewColumn,
                if (dualPaneEnabled) "Show one pane" else "Show two panes",
                onToggleDualPane,
                tint = if (dualPaneEnabled) palette.accent else palette.inkSecondary,
            )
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
    AetherBar {
        AetherIconButton(Icons.Outlined.Menu, "Open navigation menu", onOpenDrawer)
        AetherCompactSearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "Search in $folderLabel",
            onSearch = onSubmit,
            modifier = Modifier.weight(1f),
        )
        AetherIconButton(Icons.Outlined.Close, "Close search", onClose)
    }
    if (query.isEmpty()) {
        AetherRecentSearchRow(searches = recentSearches, onSelect = onQueryChange)
    }
}

@Composable
private fun SearchStatusLine(
    matchCount: Int,
    isSearching: Boolean,
    isTruncated: Boolean,
) {
    val palette = AetherTheme.palette
    Text(
        text = when {
            isSearching -> "Searching… $matchCount found"
            isTruncated -> "Showing the first $matchCount matches. Type more to narrow the search."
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
private fun ListingCappedLine(cap: Int) {
    Text(
        text = "Showing the newest ${FileFormatters.count(cap, "item")}. Open the folders in Internal storage to see the rest.",
        style = MaterialTheme.typography.labelMedium,
        color = AetherTheme.palette.inkSecondary,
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
    isFavorite: Boolean,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onSend: () -> Unit,
    tools: FileTools,
) {
    val palette = AetherTheme.palette
    var showOverflow by remember { mutableStateOf(false) }

    AetherBar(color = palette.accentSubtle) {
        AetherIconButton(Icons.Outlined.Close, "Clear selection", onClear)
        Text(
            text = "${selected.size} selected",
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
            modifier = Modifier.weight(1f).padding(horizontal = AetherSpacing.xxs),
        )
        AetherIconButton(
            Icons.Outlined.ContentCopy,
            if (showDualPaneActions) "Copy to other pane" else "Copy",
            if (showDualPaneActions) onCopyOtherPane else onCopy,
        )
        // Same rule as the single-item menu: moving removes the original, so both need delete rights.
        val canRemove = selected.all { it.capabilities.canDelete }
        if (canRemove) {
            AetherIconButton(
                if (showDualPaneActions) Icons.AutoMirrored.Outlined.DriveFileMove else Icons.Outlined.ContentCut,
                if (showDualPaneActions) "Move to other pane" else "Move",
                if (showDualPaneActions) onMoveOtherPane else onCut,
            )
        }
        if (selected.all { it.reference.hasFilePath }) {
            AetherIconButton(Icons.AutoMirrored.Outlined.Send, "Send to nearby device", onSend)
        }
        if (canRemove) {
            AetherIconButton(Icons.Outlined.DeleteOutline, "Delete", onDelete, tint = palette.destructive)
        }
        Box {
            AetherIconButton(Icons.Outlined.MoreVert, "More actions", { showOverflow = true })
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
                FileToolItems(selected, tools, close = { showOverflow = false })
                if (selected.size == 1) {
                    DropdownMenuItem(
                        text = { Text(if (isFavorite) "Remove Favorite" else "Add to Favorites") },
                        leadingIcon = { Icon(if (isFavorite) Icons.Outlined.Star else Icons.Outlined.StarOutline, null) },
                        onClick = {
                            showOverflow = false
                            onFavorite()
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Properties") },
                        leadingIcon = { Icon(Icons.Outlined.Info, null) },
                        onClick = {
                            showOverflow = false
                            onProperties()
                        },
                    )
                }
            }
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
    actions: EntryActions,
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
                    .clickable(onClick = onFocusPane)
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
        var dragDeselecting by remember { mutableStateOf(false) }
        val onDragSelectStart: (String) -> Unit = { key ->
            onFocusPane()
            dragBaseSelection = pane.selectedKeys
            dragAnchorKey = key
            dragDeselecting = key in pane.selectedKeys
            onSetSelection(if (dragDeselecting) pane.selectedKeys - key else pane.selectedKeys + key)
        }
        val onDragSelectExtend: (String) -> Unit = { key ->
            dragAnchorKey?.let { anchor ->
                val range = keysBetween(pane.visibleEntries, anchor, key)
                onSetSelection(if (dragDeselecting) dragBaseSelection - range else dragBaseSelection + range)
            }
        }

        val focusableStateBox: @Composable (@Composable () -> Unit) -> Unit = { content ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onFocusPane,
                    ),
            ) {
                content()
            }
        }

        when {
            pane.isLoading && pane.visibleEntries.isEmpty() -> focusableStateBox {
                AetherLoadingState(message = "Reading folder...")
            }
            pane.isPermissionError && !canBrowseLocalDirectly -> focusableStateBox {
                AetherEmptyState(
                    title = "Storage access is off",
                    subtitle = "Aether Files needs All Files Access to show this folder.",
                    icon = Icons.Outlined.Lock,
                    actionLabel = "Turn On",
                    onActionClick = onGrantPermission,
                )
            }
            pane.isPermissionError && canBrowseLocalDirectly -> focusableStateBox {
                AetherEmptyState(
                    title = "Protected system folder",
                    subtitle = "Android restricts direct access to system app folders such as Android/data.",
                    icon = Icons.Outlined.Lock,
                    actionLabel = if (pane.canNavigateUp) "Go Back" else null,
                    onActionClick = if (pane.canNavigateUp) onNavigateUp else null,
                )
            }
            pane.errorMessage != null -> focusableStateBox {
                AetherErrorState(
                    title = "Unable to open folder",
                    message = pane.errorMessage,
                    onRetry = onRetry,
                )
            }
            pane.visibleEntries.isEmpty() -> focusableStateBox {
                AetherEmptyState(
                    title = if (pane.folderFilter.isActive) "No matching items" else "This folder is empty",
                    subtitle = if (pane.folderFilter.isActive) {
                        "Try adjusting your search or filter criteria."
                    } else {
                        "Create a new folder or file, or open the left menu to switch storage."
                    },
                )
            }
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
                    verticalArrangement = Arrangement.spacedBy(AetherSizes.ListGap),
                ) {
                    items(pane.visibleEntries, key = { it.reference.stableKey }) { entry ->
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
                            actions = actions,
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
                    horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                ) {
                    items(pane.visibleEntries, key = { it.reference.stableKey }) { entry ->
                        FileGridTile(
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
                            actions = actions,
                        )
                    }
                }
            }
        }
    }
}

/** What an item's menu can do, built once per pane so each action is wired in one place. */
private class EntryActions(
    val copy: (FileEntry) -> Unit,
    val cut: (FileEntry) -> Unit,
    val rename: (FileEntry) -> Unit,
    val delete: (FileEntry) -> Unit,
    val properties: (FileEntry) -> Unit,
    val toggleFavorite: (FileEntry) -> Unit,
    val send: (FileEntry) -> Unit,
    val share: (FileEntry) -> Unit,
    val tools: FileTools,
)

/** Zip, unzip, merge, convert, lock and unlock, shared by an item's menu and the selection bar. */
private class FileTools(
    val isArchive: (FileEntry) -> Boolean,
    val pdfLocked: suspend (FileEntry) -> Boolean?,
    val canWriteOutput: Boolean,
    val compress: (List<FileEntry>) -> Unit,
    val extract: (List<FileEntry>) -> Unit,
    val mergePdfs: (List<FileEntry>) -> Unit,
    val createPdf: (List<FileEntry>) -> Unit,
    val lockOrUnlock: (FileEntry) -> Unit,
)

/** The tools [fileToolsFor] allows for [entries]; PDFs are checked for a password first. */
@Composable
private fun FileToolItems(entries: List<FileEntry>, tools: FileTools, close: () -> Unit) {
    val pdfs = if (entries.isNotEmpty() && entries.all { it.isPdf }) entries else emptyList()
    val pdfLocked by produceState(initialValue = emptyMap<String, Boolean>(), pdfs) {
        value = buildMap { pdfs.forEach { pdf -> tools.pdfLocked(pdf)?.let { put(pdf.reference.stableKey, it) } } }
    }
    fileToolsFor(entries, tools.isArchive, pdfLocked, canWriteOutput = tools.canWriteOutput).forEach { tool ->
        val (label, icon) = when (tool) {
            FileTool.EXTRACT -> "Extract" to Icons.Outlined.Unarchive
            FileTool.COMPRESS -> "Compress to ZIP" to Icons.Outlined.FolderZip
            FileTool.MERGE_PDFS -> "Merge PDFs" to Icons.Outlined.PictureAsPdf
            FileTool.CREATE_PDF -> "Create PDF" to Icons.Outlined.PictureAsPdf
            FileTool.LOCK_PDF -> "Lock PDF" to Icons.Outlined.Lock
            FileTool.UNLOCK_PDF -> "Unlock PDF" to Icons.Outlined.LockOpen
        }
        DropdownMenuItem(
            text = { Text(label) },
            leadingIcon = { Icon(icon, null) },
            onClick = {
                close()
                when (tool) {
                    FileTool.EXTRACT -> tools.extract(entries)
                    FileTool.COMPRESS -> tools.compress(entries)
                    FileTool.MERGE_PDFS -> tools.mergePdfs(entries)
                    FileTool.CREATE_PDF -> tools.createPdf(entries)
                    FileTool.LOCK_PDF, FileTool.UNLOCK_PDF -> tools.lockOrUnlock(entries.single())
                }
            },
        )
    }
}

private fun keysBetween(entries: List<FileEntry>, fromKey: String, toKey: String): Set<String> {
    val from = entries.indexOfFirst { it.reference.stableKey == fromKey }
    val to = entries.indexOfFirst { it.reference.stableKey == toKey }
    if (from < 0 || to < 0) return setOf(toKey)
    return entries.subList(minOf(from, to), maxOf(from, to) + 1).mapTo(HashSet()) { it.reference.stableKey }
}

@Composable
private fun EntryOverflowMenu(
    entry: FileEntry,
    isFavorite: Boolean,
    expanded: Boolean,
    onDismiss: () -> Unit,
    actions: EntryActions,
) {
    val palette = AetherTheme.palette
    val menuAction: ((FileEntry) -> Unit) -> () -> Unit = { action ->
        {
            onDismiss()
            action(entry)
        }
    }
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
    ) {
        DropdownMenuItem(
            text = { Text("Copy") },
            leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) },
            onClick = menuAction(actions.copy),
        )
        if (entry.capabilities.canDelete) {
            DropdownMenuItem(
                text = { Text("Cut / Move") },
                leadingIcon = { Icon(Icons.Outlined.ContentCut, null) },
                onClick = menuAction(actions.cut),
            )
        }
        if (entry.reference.hasFilePath) {
            DropdownMenuItem(
                text = { Text("Send to nearby device") },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Send, null) },
                onClick = menuAction(actions.send),
            )
        }
        if (entry.capabilities.canRename) {
            DropdownMenuItem(
                text = { Text("Rename") },
                leadingIcon = { Icon(Icons.Outlined.DriveFileRenameOutline, null) },
                onClick = menuAction(actions.rename),
            )
        }
        if (!entry.isDirectory) {
            DropdownMenuItem(
                text = { Text("Share") },
                leadingIcon = { Icon(Icons.Outlined.Share, null) },
                onClick = menuAction(actions.share),
            )
        }
        DropdownMenuItem(
            text = { Text(if (isFavorite) "Remove Favorite" else "Add to Favorites") },
            leadingIcon = { Icon(if (isFavorite) Icons.Outlined.Star else Icons.Outlined.StarOutline, null) },
            onClick = menuAction(actions.toggleFavorite),
        )
        DropdownMenuItem(
            text = { Text("Properties") },
            leadingIcon = { Icon(Icons.Outlined.Info, null) },
            onClick = menuAction(actions.properties),
        )
        // Placed above async FileToolItems so late-arriving PDF lock checks never shift Delete under a tap.
        if (entry.capabilities.canDelete) {
            DropdownMenuItem(
                text = { Text("Delete", color = palette.destructive) },
                leadingIcon = { Icon(Icons.Outlined.DeleteOutline, null, tint = palette.destructive) },
                onClick = menuAction(actions.delete),
            )
        }
        FileToolItems(listOf(entry), actions.tools, close = onDismiss)
    }
}

@Composable
private fun FileListRow(
    entry: FileEntry,
    isSelected: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    actions: EntryActions,
) {
    val palette = AetherTheme.palette
    var menuExpanded by remember { mutableStateOf(false) }
    val detail = if (entry.isDirectory) {
        entry.childCount?.let { FileFormatters.count(it, "item") } ?: "Folder"
    } else {
        FileFormatters.formatBytes(entry.sizeBytes)
    }

    AetherListRow(
        title = entry.name,
        subtitle = "$detail · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}",
        selected = isSelected,
        onClick = onClick,
        onLongClick = onLongClick,
        leading = {
            if (isSelected) {
                Box(modifier = Modifier.size(AetherSizes.Thumbnail), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.CheckCircle, "Selected", tint = palette.accent, modifier = Modifier.size(24.dp))
                }
            } else {
                AetherFileThumbnail(entry, entry.localFilePath)
            }
        },
        titleBadge = if (isFavorite) {
            {
                Spacer(modifier = Modifier.width(AetherSpacing.xxs))
                Icon(Icons.Outlined.Star, "Favorite", tint = palette.warmAccent, modifier = Modifier.size(14.dp))
            }
        } else {
            null
        },
        trailing = {
            Box {
                AetherIconButton(Icons.Outlined.MoreVert, "Actions for ${entry.name}", { menuExpanded = true }, tint = palette.inkSecondary)
                EntryOverflowMenu(
                    entry = entry,
                    isFavorite = isFavorite,
                    expanded = menuExpanded,
                    onDismiss = { menuExpanded = false },
                    actions = actions,
                )
            }
        },
    )
}

@Composable
private fun FileGridTile(
    entry: FileEntry,
    isSelected: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    actions: EntryActions,
) {
    val palette = AetherTheme.palette
    val select = onLongClick
    var menuExpanded by remember { mutableStateOf(false) }
    Surface(
        shape = AetherShapes.small,
        color = if (isSelected) palette.accentSubtle else palette.surfacePrimary,
        border = BorderStroke(1.dp, if (isSelected) palette.accent else palette.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clip(AetherShapes.small)
            .clickable(onClick = onClick)
            .semantics { onLongClick(label = "Select") { select(); true } },
    ) {
        Column(
            modifier = Modifier.padding(AetherSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(AetherSpacing.xxs),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AetherFileThumbnail(entry, entry.localFilePath)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isFavorite) {
                        Icon(
                            imageVector = Icons.Outlined.Star,
                            contentDescription = "Favorite",
                            tint = palette.warmAccent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Outlined.CheckCircle,
                            contentDescription = "Selected",
                            tint = palette.accent,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Box {
                            AetherIconButton(
                                icon = Icons.Outlined.MoreVert,
                                contentDescription = "Actions for ${entry.name}",
                                onClick = { menuExpanded = true },
                                tint = palette.inkSecondary,
                            )
                            EntryOverflowMenu(
                                entry = entry,
                                isFavorite = isFavorite,
                                expanded = menuExpanded,
                                onDismiss = { menuExpanded = false },
                                actions = actions,
                            )
                        }
                    }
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
                    entry.childCount?.let { FileFormatters.count(it, "item") } ?: "Folder"
                } else {
                    FileFormatters.formatBytes(entry.sizeBytes)
                },
                style = MaterialTheme.typography.labelSmall,
                color = palette.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
