package app.aetherfiles

import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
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
import app.aetherfiles.core.designsystem.theme.AetherLayout
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SwapHoriz
import app.aetherfiles.core.designsystem.components.AetherDialog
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBrandMark
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.feature.browser.BrowserScreen
import app.aetherfiles.feature.home.HomeScreen
import app.aetherfiles.feature.search.SearchScreen
import app.aetherfiles.feature.settings.ToolsAndSettingsScreen
import app.aetherfiles.feature.storage.DuplicatesScreen
import app.aetherfiles.feature.storage.StorageAnalyzerScreen
import app.aetherfiles.feature.transfers.RecycleBinScreen
import app.aetherfiles.feature.transfers.RecycleProgressOverlay
import app.aetherfiles.feature.transfers.TransfersScreen
import app.aetherfiles.feature.transfers.nearby.NearbyEntry
import app.aetherfiles.feature.viewer.ArchiveViewerScreen
import app.aetherfiles.feature.viewer.ImageViewerScreen
import app.aetherfiles.feature.viewer.PdfViewerScreen
import app.aetherfiles.feature.viewer.TextViewerScreen
import app.aetherfiles.feature.viewer.ViewerKind
import app.aetherfiles.feature.viewer.ViewerRouter
import kotlinx.coroutines.launch

private enum class AppRoute {
    HOME,
    BROWSE,
    TRANSFERS,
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

/** A page inside the safe area, centred and no wider than [AetherLayout.MaxContentWidth] unless [fullWidth]. */
@Composable
private fun PageFrame(fullWidth: Boolean, content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(AetherTheme.palette.canvas)
            .safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(modifier = if (fullWidth) Modifier.fillMaxSize() else Modifier.widthIn(max = AetherLayout.MaxContentWidth).fillMaxSize()) {
            content()
        }
    }
}

private enum class TopBarTab(
    val route: AppRoute,
    val label: String,
    val icon: ImageVector,
) {
    HOME(AppRoute.HOME, "Home", Icons.Outlined.Home),
    BROWSE(AppRoute.BROWSE, "Browse", Icons.Outlined.Folder),
    TRANSFERS(AppRoute.TRANSFERS, "Transfers", Icons.Outlined.SwapHoriz),
    TOOLS(AppRoute.TOOLS, "Tools", Icons.Outlined.Build),
}

@Composable
fun AetherAppRoot(
    isWideScreen: Boolean,
    appVersionName: String,
    onOpenFileExternal: (FileEntry) -> Unit,
    navViewModel: AppNavigationViewModel = hiltViewModel(),
) {
    val palette = AetherTheme.palette
    val drawerUiState by navViewModel.drawerState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    // Saved so the app comes back where the user was after Android kills it in the background.
    val backStack = rememberSaveable(saver = BackStackSaver) { mutableStateListOf(AppRoute.HOME) }
    val currentRoute = backStack.lastOrNull() ?: AppRoute.HOME
    var pendingBrowseTarget by remember { mutableStateOf<StorageReference?>(null) }
    var browseRequestId by remember { mutableIntStateOf(0) }
    var viewedEntry by rememberSaveable(stateSaver = ViewedEntrySaver) { mutableStateOf<FileEntry?>(null) }
    if (currentRoute == AppRoute.VIEWER && viewedEntry == null) {
        SideEffect { backStack.remove(AppRoute.VIEWER) }
    }
    var nearbyEntry by remember { mutableStateOf(NearbyEntry.VIEW) }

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
        if (backStack.size > 1) {
            backStack.removeAt(backStack.lastIndex)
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

    val openFile: (FileEntry) -> Unit = { entry ->
        if (ViewerRouter.classify(entry) != ViewerKind.EXTERNAL) {
            navViewModel.recordRecentOpen(entry)
            viewedEntry = entry
            navigateTo(AppRoute.VIEWER)
        } else {
            onOpenFileExternal(entry)
        }
    }

    LifecycleResumeEffect(Unit) {
        navViewModel.refreshLocations()
        onPauseOrDispose { }
    }

    val showAccessPrompt by navViewModel.showFirstRunAccessPrompt.collectAsStateWithLifecycle()
    val allFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { navViewModel.onAccessResult() }
    val mediaPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { navViewModel.onAccessResult() }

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
                            allFilesLauncher.launch(intent)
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
                currentRoute in fullScreenRoutes -> PageFrame(fullWidth = currentRoute == AppRoute.VIEWER) {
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
                            when {
                                entry == null -> navigateBack()
                                else -> when (ViewerRouter.classify(entry)) {
                                    ViewerKind.PDF -> PdfViewerScreen(entry = entry, onBack = ::navigateBack)
                                    ViewerKind.ARCHIVE -> ArchiveViewerScreen(
                                        entry = entry,
                                        onBack = ::navigateBack,
                                        onOpenExtractedFolder = navigateToLocation,
                                    )
                                    ViewerKind.TEXT -> TextViewerScreen(entry = entry, onBack = ::navigateBack)
                                    ViewerKind.IMAGE -> ImageViewerScreen(entry = entry, onBack = ::navigateBack)
                                    ViewerKind.EXTERNAL -> {
                                        onOpenFileExternal(entry)
                                        navigateBack()
                                    }
                                }
                            }
                        }
                        else -> Unit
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
                                        if (tab == TopBarTab.BROWSE) {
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
                                        navViewModel.sendNearby(entries)
                                        nearbyEntry = NearbyEntry.SEND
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
    }
}
