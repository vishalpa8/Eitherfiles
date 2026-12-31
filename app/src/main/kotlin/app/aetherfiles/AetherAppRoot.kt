package app.aetherfiles

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteDefaults
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import app.aetherfiles.core.designsystem.components.AetherBrandMark
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherConflictResolutionDialog
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherSystemBarsHidden
import app.aetherfiles.core.designsystem.theme.AetherLayout
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.feature.browser.BrowserScreen
import app.aetherfiles.feature.applock.AppLockScreen
import app.aetherfiles.feature.home.HomeScreen
import app.aetherfiles.feature.search.SearchScreen
import app.aetherfiles.feature.settings.ToolsAndSettingsScreen
import app.aetherfiles.feature.storage.DuplicatesScreen
import app.aetherfiles.feature.storage.StorageAnalyzerScreen
import app.aetherfiles.feature.transfers.RecycleBinScreen
import app.aetherfiles.feature.transfers.RecycleProgressOverlay
import app.aetherfiles.feature.transfers.TransfersScreen
import app.aetherfiles.feature.transfers.nearby.NearbyEntry
import app.aetherfiles.feature.viewer.ApkViewerScreen
import app.aetherfiles.feature.viewer.ArchiveViewerScreen
import app.aetherfiles.feature.viewer.ImageViewerScreen
import app.aetherfiles.feature.viewer.MediaViewerScreen
import app.aetherfiles.feature.viewer.PdfViewerScreen
import app.aetherfiles.feature.viewer.TextViewerScreen
import app.aetherfiles.feature.viewer.ViewerKind
import app.aetherfiles.feature.viewer.ViewerRouter
import app.aetherfiles.share.IncomingShareDialog
import app.aetherfiles.share.IncomingShareEvent
import app.aetherfiles.share.IncomingShareViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class AppRoute {
    HOME,
    BROWSE,
    TRANSFERS,
    APP_LOCK,
    TOOLS,
    SEARCH,
    RECYCLE_BIN,
    STORAGE_ANALYZER,
    DUPLICATES,
    VIEWER,
}

private val BackStackSaver = listSaver<SnapshotStateList<AppRoute>, String>(
    save = { stack -> stack.map { it.name } },
    restore = { names ->
        mutableStateListOf<AppRoute>().apply {
            names.mapNotNullTo(this) { name -> AppRoute.entries.firstOrNull { it.name == name } }
            if (isEmpty()) add(AppRoute.HOME)
        }
    },
)

private val StorageReferenceSaver = Saver<StorageReference?, ArrayList<String?>>(
    save = { ref -> ref?.let { arrayListOf(it.providerId, it.id, it.displayPath) } },
    restore = { v ->
        runCatching {
            StorageReference(
                providerId = v[0] ?: return@runCatching null,
                id = v[1] ?: return@runCatching null,
                displayPath = v[2].orEmpty(),
            )
        }.getOrNull()
    },
)

/** Restored entries are read-only: their rights are re-read from storage, never trusted from saved state. */
private val ViewedEntrySaver = Saver<FileEntry?, ArrayList<Any?>>(
    save = { entry ->
        entry?.let {
            arrayListOf(
                it.reference.providerId, it.reference.id, it.reference.displayPath, it.name, it.isDirectory,
                it.sizeBytes, it.lastModifiedEpochMs, it.mimeType, it.extension, it.category.name, it.isHidden,
            )
        }
    },
    restore = { v ->
        runCatching {
            FileEntry(
                reference = StorageReference(v[0] as String, v[1] as String, v[2] as String),
                name = v[3] as String,
                parentReference = null,
                isDirectory = v[4] as Boolean,
                sizeBytes = v[5] as Long,
                lastModifiedEpochMs = v[6] as Long,
                mimeType = v[7] as String?,
                extension = v[8] as String,
                category = FileCategory.valueOf(v[9] as String),
                isHidden = v[10] as Boolean,
            )
        }.getOrNull()
    },
)

private val fullScreenRoutes = setOf(
    AppRoute.SEARCH,
    AppRoute.RECYCLE_BIN,
    AppRoute.STORAGE_ANALYZER,
    AppRoute.DUPLICATES,
    AppRoute.VIEWER,
)

/**
 * Provides a dedicated [ViewModelStore] for each full-screen route (viewers, search, analyzer,
 * duplicates, recycle bin) and clears it on exit so ViewModel.onCleared() fires immediately,
 * releasing native PDF renderers, page caches, and background scans.
 */
@Composable
private fun ScopedRouteHost(
    routeKey: Any,
    content: @Composable () -> Unit,
) {
    val parent = LocalViewModelStoreOwner.current
    val owner = remember(routeKey, parent) {
        val store = ViewModelStore()
        val factoryParent = parent as? HasDefaultViewModelProviderFactory
        object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
            override val viewModelStore: ViewModelStore = store
            override val defaultViewModelProviderFactory: ViewModelProvider.Factory
                get() = factoryParent?.defaultViewModelProviderFactory
                    ?: ViewModelProvider.NewInstanceFactory()
            override val defaultViewModelCreationExtras: CreationExtras
                get() = factoryParent?.defaultViewModelCreationExtras ?: CreationExtras.Empty
        }
    }
    DisposableEffect(owner) {
        onDispose { owner.viewModelStore.clear() }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
}

/** A page inside the safe area, centred and no wider than [AetherLayout.MaxContentWidth] unless [fullWidth]. */
@Composable
private fun PageFrame(fullWidth: Boolean, edgeToEdge: Boolean = false, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AetherTheme.palette.canvas)
            .then(if (edgeToEdge) Modifier else Modifier.safeDrawingPadding()),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(modifier = if (fullWidth) Modifier.fillMaxSize() else Modifier.widthIn(max = AetherLayout.MaxContentWidth).fillMaxSize()) {
            content()
        }
    }
}

/** A viewer that keeps its toolbar but still takes the whole screen, like the image and PDF viewers. */
@Composable
private fun FullScreenPanel(content: @Composable () -> Unit) {
    AetherSystemBarsHidden()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AetherTheme.palette.surfacePrimary)
            .safeDrawingPadding(),
    ) { content() }
}

private enum class TopBarTab(
    val route: AppRoute,
    val label: String,
    val icon: ImageVector,
) {
    HOME(AppRoute.HOME, "Home", Icons.Outlined.Home),
    BROWSE(AppRoute.BROWSE, "Browse", Icons.Outlined.Folder),
    TRANSFERS(AppRoute.TRANSFERS, "Transfers", Icons.Outlined.SwapHoriz),
    APP_LOCK(AppRoute.APP_LOCK, "App Lock", Icons.Outlined.Lock),
    TOOLS(AppRoute.TOOLS, "Tools", Icons.Outlined.Build),
}

@Composable
fun AetherAppRoot(
    isWideScreen: Boolean,
    appVersionName: String,
    onOpenFileExternal: (FileEntry) -> Unit,
    onCloseApp: () -> Unit,
    navViewModel: AppNavigationViewModel = hiltViewModel(),
    incomingViewModel: IncomingShareViewModel = hiltViewModel(),
) {
    val palette = AetherTheme.palette
    val context = LocalContext.current
    val drawerUiState by navViewModel.drawerState.collectAsStateWithLifecycle()
    val pendingConflict by navViewModel.pendingConflict.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Saved so the app comes back where the user was after Android kills it in the background.
    val backStack = rememberSaveable(saver = BackStackSaver) { mutableStateListOf(AppRoute.HOME) }
    val currentRoute = backStack.lastOrNull() ?: AppRoute.HOME
    var pendingBrowseTarget by rememberSaveable(stateSaver = StorageReferenceSaver) { mutableStateOf<StorageReference?>(null) }
    var browseRequestId by rememberSaveable { mutableIntStateOf(0) }
    var viewedEntry by rememberSaveable(stateSaver = ViewedEntrySaver) { mutableStateOf<FileEntry?>(null) }
    var nearbyEntry by remember { mutableStateOf(NearbyEntry.VIEW) }
    var notificationPrompted by rememberSaveable { mutableStateOf(false) }
    // Set while the viewer shows a file another app asked us to open; Back then returns to that app.
    var closeOnViewerExit by rememberSaveable { mutableStateOf(false) }
    val incomingState by incomingViewModel.state.collectAsStateWithLifecycle()

    fun navigateTo(route: AppRoute) {
        if (backStack.lastOrNull() == route) return
        if (route == AppRoute.HOME) {
            backStack.clear()
            backStack.add(AppRoute.HOME)
        } else {
            backStack.remove(route)
            backStack.add(route)
        }
    }

    fun navigateBack() {
        if (closeOnViewerExit && backStack.lastOrNull() == AppRoute.VIEWER) {
            closeOnViewerExit = false
            onCloseApp()
            return
        }
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
        }
    }

    // Handle missing or externally-routed viewer entries in an effect rather than during composition.
    LaunchedEffect(currentRoute, viewedEntry) {
        if (currentRoute != AppRoute.VIEWER) return@LaunchedEffect
        val entry = viewedEntry
        if (entry == null) {
            backStack.remove(AppRoute.VIEWER)
        } else if (ViewerRouter.classify(entry) == ViewerKind.EXTERNAL) {
            onOpenFileExternal(entry)
            backStack.remove(AppRoute.VIEWER)
        }
    }

    val openDrawer: () -> Unit = {
        navViewModel.refreshLocations()
        scope.launch { drawerState.open() }
    }

    val closeDrawerAndRun: (() -> Unit) -> Unit = { action ->
        scope.launch {
            drawerState.close()
            action()
        }
    }

    val navigateToLocation: (StorageReference) -> Unit = { reference ->
        pendingBrowseTarget = reference
        browseRequestId++
        navigateTo(AppRoute.BROWSE)
    }

    val openFile: (FileEntry) -> Unit = { picked ->
        scope.launch {
            val entry = navViewModel.resolveForViewer(picked)
            if (ViewerRouter.classify(entry) != ViewerKind.EXTERNAL) {
                navViewModel.recordRecentOpen(entry)
                viewedEntry = entry
                navigateTo(AppRoute.VIEWER)
            } else {
                onOpenFileExternal(picked)
            }
        }
    }

    LaunchedEffect(currentRoute) {
        if (currentRoute != AppRoute.VIEWER) closeOnViewerExit = false
    }

    LaunchedEffect(incomingViewModel) {
        incomingViewModel.events.collect { event ->
            when (event) {
                is IncomingShareEvent.OpenViewer -> {
                    if (event.closeAppOnExit) {
                        backStack.clear()
                        backStack.add(AppRoute.HOME)
                    }
                    viewedEntry = event.entry
                    navigateTo(AppRoute.VIEWER)
                    closeOnViewerExit = event.closeAppOnExit
                }
                is IncomingShareEvent.Message -> Toast.makeText(context, event.text, Toast.LENGTH_LONG).show()
                is IncomingShareEvent.ShowFolder -> navigateToLocation(event.reference)
            }
        }
    }

    if (incomingState.items.isNotEmpty()) {
        IncomingShareDialog(
            state = incomingState,
            onSave = incomingViewModel::saveToDownloads,
            onOpen = incomingViewModel::openShared,
            onDismiss = incomingViewModel::dismiss,
        )
    }

    LifecycleResumeEffect(Unit) {
        navViewModel.refreshLocations()
        onPauseOrDispose { }
    }

    val firstRunAccessPrompt by navViewModel.showFirstRunAccessPrompt.collectAsStateWithLifecycle()
    // A file opened from another app is shown without first-run prompts; they wait until the app itself is used.
    val viewingOnly = currentRoute == AppRoute.VIEWER
    val showAccessPrompt = firstRunAccessPrompt && !viewingOnly
    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { navViewModel.onAccessResult() }
    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        navViewModel.onAccessResult()
        navViewModel.mediaPermissionsIfAllFilesDeclined()?.let(mediaPermLauncher::launch)
    }
    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { navViewModel.onAccessResult() }

    // Defer POST_NOTIFICATIONS until the first-run storage access prompt isn't showing so dialogs don't stack.
    LaunchedEffect(firstRunAccessPrompt, viewingOnly, notificationPrompted) {
        if (!firstRunAccessPrompt && !viewingOnly && !notificationPrompted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // A file opened from another app reaches the viewer a moment after the first frame; that restarts this.
            delay(1_500)
            notificationPrompted = true
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    if (showAccessPrompt) {
        AetherDialog(
            onDismissRequest = navViewModel::markAccessPrompted,
            icon = { Icon(Icons.Outlined.FolderOpen, contentDescription = null, tint = palette.accent) },
            title = { Text("Allow access to your files", color = palette.inkPrimary) },
            text = {
                Text(
                    text = "Aether Files needs All Files Access to browse, copy and organise everything on your " +
                        "storage. You'll only be asked once — you can change this later in Tools & Settings.",
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherButton(
                    onClick = {
                        navViewModel.markAccessPrompted()
                        val intent = navViewModel.buildAllFilesIntent()
                        if (intent != null) {
                            runCatching { allFilesLauncher.launch(intent) }
                        } else {
                            mediaPermLauncher.launch(navViewModel.runtimeMediaPermissions())
                        }
                    },
                ) { Text("Allow access") }
            },
            dismissButton = { AetherCancelButton(onClick = navViewModel::markAccessPrompted, label = "Not now") },
        )
    }

    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            navViewModel.refreshLocations()
        }
    }

    // Android Back button: close sidebar if open, otherwise pop cleanly to the previous screen
    BackHandler(enabled = drawerState.isOpen) {
        scope.launch { drawerState.close() }
    }
    BackHandler(enabled = !drawerState.isOpen && backStack.size > 1) {
        navigateBack()
    }
    var showExitPrompt by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = !drawerState.isOpen && backStack.size <= 1) {
        showExitPrompt = true
    }
    if (showExitPrompt) {
        AetherDialog(
            onDismissRequest = { showExitPrompt = false },
            title = { Text("Exit Aether Files?", color = palette.inkPrimary) },
            text = {
                Text(
                    text = if (drawerUiState.activeTransferCount > 0) {
                        "Transfers in progress keep running in the background."
                    } else {
                        "You can come back any time from your home screen."
                    },
                    color = palette.inkSecondary,
                )
            },
            confirmButton = {
                AetherButton(
                    onClick = {
                        showExitPrompt = false
                        onCloseApp()
                    },
                ) { Text("Exit") }
            },
            dismissButton = { AetherCancelButton(onClick = { showExitPrompt = false }) },
        )
    }

    val drawerItemColors = NavigationDrawerItemDefaults.colors(
        selectedIconColor = palette.accent,
        selectedTextColor = palette.accent,
        selectedContainerColor = palette.accentSubtle,
        unselectedIconColor = palette.inkSecondary,
        unselectedTextColor = palette.inkPrimary,
    )

    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
            drawerState = drawerState,
            gesturesEnabled = currentRoute !in fullScreenRoutes,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = palette.surfacePrimary,
                    drawerContentColor = palette.inkPrimary,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp, vertical = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AetherBrandMark(size = 36.dp)
                            Spacer(modifier = Modifier.width(AetherSpacing.sm))
                            Column {
                                Text(
                                    text = "Aether Files",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = palette.inkPrimary,
                                )
                                Text(
                                    text = "v$appVersionName",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.inkSecondary,
                                )
                            }
                        }

                        HorizontalDivider(
                            color = palette.borderSubtle,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )

                        NavigationDrawerItem(
                            label = { Text("Home") },
                            selected = currentRoute == AppRoute.HOME,
                            onClick = { closeDrawerAndRun { navigateTo(AppRoute.HOME) } },
                            icon = { Icon(Icons.Outlined.Home, contentDescription = null) },
                            colors = drawerItemColors,
                        )
                        NavigationDrawerItem(
                            label = { Text("Global Search") },
                            selected = currentRoute == AppRoute.SEARCH,
                            onClick = { closeDrawerAndRun { navigateTo(AppRoute.SEARCH) } },
                            icon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                            colors = drawerItemColors,
                        )
                        NavigationDrawerItem(
                            label = { Text("Recycle Bin") },
                            badge = if (drawerUiState.trashCount > 0) {
                                { Text("${drawerUiState.trashCount}", color = palette.accent) }
                            } else null,
                            selected = currentRoute == AppRoute.RECYCLE_BIN,
                            onClick = { closeDrawerAndRun { navigateTo(AppRoute.RECYCLE_BIN) } },
                            icon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                            colors = drawerItemColors,
                        )
                        NavigationDrawerItem(
                            label = { Text("Transfers") },
                            badge = if (drawerUiState.activeTransferCount > 0) {
                                { Text("${drawerUiState.activeTransferCount}", color = palette.accent) }
                            } else null,
                            selected = currentRoute == AppRoute.TRANSFERS,
                            onClick = { closeDrawerAndRun { navigateTo(AppRoute.TRANSFERS) } },
                            icon = { Icon(Icons.Outlined.SwapHoriz, contentDescription = null) },
                            colors = drawerItemColors,
                        )
                        NavigationDrawerItem(
                            label = { Text("App Lock") },
                            selected = currentRoute == AppRoute.APP_LOCK,
                            onClick = { closeDrawerAndRun { navigateTo(AppRoute.APP_LOCK) } },
                            icon = { Icon(Icons.Outlined.Lock, contentDescription = null) },
                            colors = drawerItemColors,
                        )
                        NavigationDrawerItem(
                            label = { Text("Tools & Settings") },
                            selected = currentRoute == AppRoute.TOOLS,
                            onClick = { closeDrawerAndRun { navigateTo(AppRoute.TOOLS) } },
                            icon = { Icon(Icons.Outlined.Build, contentDescription = null) },
                            colors = drawerItemColors,
                        )

                        if (drawerUiState.storageLocations.isNotEmpty()) {
                            HorizontalDivider(
                                color = palette.borderSubtle,
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                            Text(
                                text = "STORAGE LOCATIONS",
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.inkMuted,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                            )
                            drawerUiState.storageLocations.forEach { loc ->
                                val icon = when (loc.providerType) {
                                    StorageProviderType.REMOVABLE -> Icons.Outlined.SdStorage
                                    else -> Icons.Outlined.PhoneAndroid
                                }
                                NavigationDrawerItem(
                                    label = {
                                        Column {
                                            Text(loc.label)
                                            val free = loc.availableBytes?.let { "${FileFormatters.formatBytes(it)} free" }
                                                ?: loc.subtitle
                                            Text(
                                                text = free,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = palette.inkSecondary,
                                            )
                                        }
                                    },
                                    selected = currentRoute == AppRoute.BROWSE &&
                                        pendingBrowseTarget == loc.rootReference,
                                    onClick = {
                                        closeDrawerAndRun { navigateToLocation(loc.rootReference) }
                                    },
                                    icon = { Icon(icon, contentDescription = null) },
                                    colors = drawerItemColors,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            },
        ) {
            when {
                currentRoute in fullScreenRoutes -> PageFrame(
                    fullWidth = currentRoute == AppRoute.VIEWER,
                    edgeToEdge = currentRoute == AppRoute.VIEWER,
                ) {
                    val routeKey = if (currentRoute == AppRoute.VIEWER) {
                        currentRoute to viewedEntry?.reference?.stableKey
                    } else {
                        currentRoute
                    }
                    ScopedRouteHost(routeKey = routeKey) {
                        when (currentRoute) {
                            AppRoute.SEARCH -> SearchScreen(
                                onBack = ::navigateBack,
                                onOpenDirectory = navigateToLocation,
                                onOpenFile = openFile,
                            )
                            AppRoute.RECYCLE_BIN -> RecycleBinScreen(onBack = ::navigateBack)
                            AppRoute.STORAGE_ANALYZER -> StorageAnalyzerScreen(
                                onBack = ::navigateBack,
                                onOpenFile = openFile,
                            )
                            AppRoute.DUPLICATES -> DuplicatesScreen(
                                onBack = ::navigateBack,
                                onOpenFile = openFile,
                            )
                            AppRoute.VIEWER -> {
                                val entry = viewedEntry
                                if (entry != null) {
                                    when (ViewerRouter.classify(entry)) {
                                        ViewerKind.PDF -> PdfViewerScreen(entry = entry, onBack = ::navigateBack)
                                        ViewerKind.ARCHIVE -> FullScreenPanel {
                                            ArchiveViewerScreen(
                                                entry = entry,
                                                onBack = ::navigateBack,
                                                onOpenExtractedFolder = { folder ->
                                                    backStack.remove(AppRoute.VIEWER)
                                                    navigateToLocation(folder)
                                                },
                                            )
                                        }
                                        ViewerKind.TEXT -> FullScreenPanel {
                                            TextViewerScreen(entry = entry, onBack = ::navigateBack)
                                        }
                                        ViewerKind.IMAGE -> ImageViewerScreen(entry = entry, onBack = ::navigateBack)
                                        ViewerKind.MEDIA -> MediaViewerScreen(
                                            entry = entry,
                                            onBack = ::navigateBack,
                                            onOpenExternal = { onOpenFileExternal(it) },
                                        )
                                        ViewerKind.APK -> FullScreenPanel {
                                            ApkViewerScreen(entry = entry, onBack = ::navigateBack)
                                        }
                                        ViewerKind.EXTERNAL -> Unit
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                else -> {
                    val navItemColors = NavigationSuiteDefaults.itemColors(
                        navigationBarItemColors = NavigationBarItemDefaults.colors(
                            selectedIconColor = palette.accent,
                            selectedTextColor = palette.accent,
                            indicatorColor = palette.accentSubtle,
                            unselectedIconColor = palette.inkSecondary,
                            unselectedTextColor = palette.inkSecondary,
                        ),
                        navigationRailItemColors = NavigationRailItemDefaults.colors(
                            selectedIconColor = palette.accent,
                            selectedTextColor = palette.accent,
                            indicatorColor = palette.accentSubtle,
                            unselectedIconColor = palette.inkSecondary,
                            unselectedTextColor = palette.inkSecondary,
                        ),
                        navigationDrawerItemColors = drawerItemColors,
                    )

                    NavigationSuiteScaffold(
                        containerColor = palette.canvas,
                        contentColor = palette.inkPrimary,
                        navigationSuiteColors = NavigationSuiteDefaults.colors(
                            navigationBarContainerColor = palette.surfacePrimary,
                            navigationBarContentColor = palette.inkPrimary,
                            navigationRailContainerColor = palette.surfacePrimary,
                            navigationRailContentColor = palette.inkPrimary,
                            navigationDrawerContainerColor = palette.surfacePrimary,
                            navigationDrawerContentColor = palette.inkPrimary,
                        ),
                        navigationSuiteItems = {
                            TopBarTab.entries.forEach { tab ->
                                item(
                                    selected = currentRoute == tab.route,
                                    onClick = {
                                        // Only reset Browse to root when re-tapping the already active Browse tab.
                                        if (tab == TopBarTab.BROWSE && currentRoute == AppRoute.BROWSE) {
                                            pendingBrowseTarget = null
                                            browseRequestId++
                                        }
                                        navigateTo(tab.route)
                                    },
                                    icon = { Icon(tab.icon, contentDescription = tab.label) },
                                    label = { Text(tab.label) },
                                    colors = navItemColors,
                                )
                            }
                        },
                    ) {
                        PageFrame(fullWidth = currentRoute == AppRoute.BROWSE && isWideScreen) {
                            when (currentRoute) {
                                AppRoute.HOME -> HomeScreen(
                                    onOpenDrawer = openDrawer,
                                    onOpenLocation = navigateToLocation,
                                    onOpenTransfers = { navigateTo(AppRoute.TRANSFERS) },
                                    onOpenFile = openFile,
                                )
                                AppRoute.BROWSE -> BrowserScreen(
                                    isWideScreen = isWideScreen,
                                    isDrawerOpen = drawerState.isOpen,
                                    initialLocation = pendingBrowseTarget,
                                    browseRequestId = browseRequestId,
                                    onOpenDrawer = openDrawer,
                                    onOpenTransfers = { navigateTo(AppRoute.TRANSFERS) },
                                    onOpenFileExternal = openFile,
                                    onSend = { entries ->
                                        val hasLocal = navViewModel.sendNearby(entries)
                                        if (hasLocal) nearbyEntry = NearbyEntry.SEND
                                        navigateTo(AppRoute.TRANSFERS)
                                    },
                                )
                                AppRoute.TRANSFERS -> TransfersScreen(
                                    nearbyEntry = nearbyEntry,
                                    onNearbyEntryHandled = { nearbyEntry = NearbyEntry.VIEW },
                                    onOpenDrawer = openDrawer,
                                    onPickFiles = { navigateTo(AppRoute.BROWSE) },
                                    onOpenFolder = navigateToLocation,
                                )
                                AppRoute.APP_LOCK -> AppLockScreen(onOpenDrawer = openDrawer)
                                AppRoute.TOOLS -> ToolsAndSettingsScreen(
                                    appVersionName = appVersionName,
                                    onOpenDrawer = openDrawer,
                                    onOpenSearch = { navigateTo(AppRoute.SEARCH) },
                                    onOpenRecycleBin = { navigateTo(AppRoute.RECYCLE_BIN) },
                                    onOpenAnalyzer = { navigateTo(AppRoute.STORAGE_ANALYZER) },
                                    onOpenDuplicates = { navigateTo(AppRoute.DUPLICATES) },
                                    onOpenLocation = navigateToLocation,
                                )
                                else -> Unit
                            }
                        }
                    }
                }
            }
        }

        RecycleProgressOverlay(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(
                    start = AetherSpacing.md,
                    end = AetherSpacing.md,
                    bottom = if (currentRoute in fullScreenRoutes || isWideScreen) AetherSpacing.md else 88.dp,
                )
                .widthIn(max = AetherLayout.MaxCardWidth),
        )

        // Global transfer conflict prompt so navigating away from Browse can never deadlock Copy/Move.
        pendingConflict?.let { prompt ->
            AetherConflictResolutionDialog(
                prompt = prompt,
                onResolve = navViewModel::resolveConflict,
            )
        }
    }
}
