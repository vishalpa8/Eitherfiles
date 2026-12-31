package app.aetherfiles.feature.viewer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.RotateRight
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherPasswordField
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherSystemBarsHidden
import app.aetherfiles.core.designsystem.components.AetherTextField
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.theme.AetherLayout
import app.aetherfiles.core.designsystem.theme.AetherShapes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import java.io.File
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val ZOOM_SETTLE_MS = 250L
private const val PREFETCH_PAGES = 2
private val MAX_PAGE_WIDTH_LANDSCAPE = 640.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PdfViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PdfViewerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    var showMenu by remember { mutableStateOf(false) }
    var showLockDialog by remember { mutableStateOf(false) }
    var showSplitDialog by remember { mutableStateOf(false) }
    var showReorderDialog by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var renderZoom by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(zoom) {
        delay(ZOOM_SETTLE_MS)
        renderZoom = ceil(zoom * 2f) / 2f
    }

    LaunchedEffect(entry.reference.id) {
        viewModel.load(File(entry.reference.id))
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        try {
            snackbarHostState.showSnackbar(msg)
        } finally {
            viewModel.dismissMessage()
        }
    }

    val currentPage by remember {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, state.pageCount.coerceAtLeast(1)) }
    }

    val showingPages = !state.isLoading && !state.needsPassword && state.error == null && state.pageCount > 0
    var chromeVisible by rememberSaveable { mutableStateOf(true) }
    val anyPopupOpen = showMenu || showLockDialog || showSplitDialog || showReorderDialog
    LaunchedEffect(chromeVisible, showingPages, anyPopupOpen) {
        if (chromeVisible && showingPages && !anyPopupOpen) {
            delay(CHROME_AUTO_HIDE_MS)
            chromeVisible = false
        }
    }
    AetherSystemBarsHidden(hidden = !(chromeVisible && showingPages))

    val density = LocalDensity.current
    var barContentHeightPx by remember { mutableIntStateOf(0) }
    val statusBarTop = WindowInsets.statusBarsIgnoringVisibility.getTop(density)
    val contentTop = with(density) { (barContentHeightPx + statusBarTop).toDp() }

    Box(modifier = modifier.fillMaxSize().background(palette.canvas)) {
        Column(modifier = Modifier.fillMaxSize().padding(top = if (showingPages) 0.dp else contentTop)) {
            if (!showingPages) {
                if (state.isBusy || state.isLoading) AetherProgressBar(fraction = null, height = 3.dp)
            }
            when {
                state.isLoading -> Unit
                state.needsPassword -> {
                    PdfPasswordPromptCard(
                        error = state.passwordError,
                        onSubmit = viewModel::submitPassword,
                    )
                }
                state.error != null -> {
                    AetherErrorState(
                        title = "Couldn't open PDF",
                        message = state.error.orEmpty(),
                    )
                }
                state.pageCount <= 0 -> {
                    AetherEmptyState(
                        title = "No pages",
                        subtitle = "This PDF document contains no readable pages.",
                    )
                }
                else -> {
                    val containerSize = LocalWindowInfo.current.containerSize
                    val viewportWidthPx = (containerSize.width - with(density) { 24.dp.roundToPx() }).coerceAtLeast(320)
                    // Pages scroll vertically, centred and no wider than a readable page, so in
                    // landscape a page sits in the middle instead of stretching edge to edge.
                    val maxPageWidth = if (containerSize.width > containerSize.height) MAX_PAGE_WIDTH_LANDSCAPE else AetherLayout.MaxContentWidth
                    val widthPx = minOf(viewportWidthPx, with(density) { maxPageWidth.roundToPx() })
                    val pageWidth = with(density) { widthPx.toDp() }
                    LaunchedEffect(widthPx) {
                        zoom = 1f
                        panX = 0f
                    }
                    LaunchedEffect(listState, state.renderVersion, widthPx) {
                        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index }
                            .filterNotNull()
                            .distinctUntilChanged()
                            .collect { last ->
                                viewModel.prefetch(last + 1..minOf(last + PREFETCH_PAGES, state.pageCount - 1), widthPx)
                            }
                    }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTapGestures(onTap = { chromeVisible = !chromeVisible })
                            }
                            .pointerInput(widthPx, viewportWidthPx) {
                                detectTransformGestures { centroid, pan, zoomChange, _ ->
                                    val nextZoom = (zoom * zoomChange).coerceIn(1f, 3f)
                                    val applied = nextZoom / zoom
                                    zoom = nextZoom
                                    // Pages above the fingers grow too; scrolling by that growth keeps
                                    // the spot being pinched under the fingers.
                                    val firstTop = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.offset ?: 0
                                    if (applied != 1f) listState.dispatchRawDelta((centroid.y - firstTop) * (applied - 1f))
                                    // Pan only as far as the zoomed page overflows the screen.
                                    val maxPanX = ((widthPx * nextZoom - viewportWidthPx) / 2f).coerceAtLeast(0f)
                                    panX = if (maxPanX > 0f) (panX + pan.x).coerceIn(-maxPanX, maxPanX) else 0f
                                }
                            },
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = contentTop + 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.pageCount, key = { idx -> "${state.renderVersion}_$idx" }) { index ->
                            PdfPageItem(
                                index = index,
                                renderVersion = state.renderVersion,
                                widthPx = widthPx,
                                pageWidth = pageWidth,
                                zoom = zoom,
                                panX = panX,
                                renderZoom = renderZoom,
                                cached = viewModel::cachedPage,
                                render = viewModel::renderPage,
                            )
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible || !showingPages,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            Column(
                modifier = Modifier
                    .background(palette.surfacePrimary)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                PdfTopBar(
                    state = state,
                    entry = entry,
                    currentPage = currentPage,
                    showMenu = showMenu,
                    onShowMenu = { showMenu = it },
                    onBack = onBack,
                    onLock = { showLockDialog = true },
                    onSplit = { showSplitDialog = true },
                    onRotate = { viewModel.rotateAll(90) },
                    onReorder = { showReorderDialog = true },
                    modifier = Modifier.onSizeChanged { barContentHeightPx = it.height },
                )
                if (showingPages && state.isBusy) AetherProgressBar(fraction = null, height = 3.dp)
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing),
        )
    }

    if (showLockDialog) {
        PdfLockUnlockDialog(
            isLocked = state.isEncrypted,
            fileName = entry.name,
            onDismiss = { showLockDialog = false },
            onConfirm = { password, inPlace ->
                showLockDialog = false
                if (state.isEncrypted) viewModel.unlock(password, inPlace)
                else viewModel.lock(password, inPlace)
            },
        )
    }

    if (showSplitDialog) {
        PageSpecDialog(
            title = "Extract pages",
            hint = "Example: 1-3, 5 (total ${state.pageCount} pages)",
            actionLabel = "Save PDF",
            onDismiss = { showSplitDialog = false },
            onConfirm = { spec ->
                showSplitDialog = false
                viewModel.split(spec)
            },
        )
    }

    if (showReorderDialog) {
        PageSpecDialog(
            title = "Reorder pages",
            hint = "Enter new order, e.g. ${state.pageCount}-1 or 2, 1, 3",
            actionLabel = "Apply",
            onDismiss = { showReorderDialog = false },
            onConfirm = { spec ->
                showReorderDialog = false
                viewModel.reorder(spec)
            },
        )
    }
}

@Composable
private fun PdfTopBar(
    state: PdfViewerUiState,
    entry: FileEntry,
    currentPage: Int,
    showMenu: Boolean,
    onShowMenu: (Boolean) -> Unit,
    onBack: () -> Unit,
    onLock: () -> Unit,
    onSplit: () -> Unit,
    onRotate: () -> Unit,
    onReorder: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    AetherTopBar(
        modifier = modifier,
        title = state.fileName.ifBlank { entry.name },
        subtitle = if (state.pageCount > 0) "Page $currentPage of ${state.pageCount}" else null,
        onBack = onBack,
        actions = {
            if (!state.isLoading && state.error == null && !state.needsPassword) {
                AetherIconButton(
                    if (state.isEncrypted) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                    if (state.isEncrypted) "Unlock PDF" else "Lock PDF",
                    onLock,
                )
                Box {
                    AetherIconButton(Icons.Outlined.MoreVert, "More PDF actions", { onShowMenu(true) })
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { onShowMenu(false) },
                        containerColor = palette.surfaceElevated,
                    ) {
                        DropdownMenuItem(
                            text = { Text("Extract pages") },
                            leadingIcon = { Icon(Icons.Outlined.ContentCut, null) },
                            onClick = {
                                onShowMenu(false)
                                onSplit()
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Rotate 90°") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Outlined.RotateRight, null) },
                            onClick = {
                                onShowMenu(false)
                                onRotate()
                            },
                        )
                        if (state.pageCount > 1) {
                            DropdownMenuItem(
                                text = { Text("Reorder pages") },
                                leadingIcon = { Icon(Icons.Outlined.SwapVert, null) },
                                onClick = {
                                    onShowMenu(false)
                                    onReorder()
                                },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
private fun PdfPageItem(
    index: Int,
    renderVersion: Int,
    widthPx: Int,
    pageWidth: Dp,
    zoom: Float,
    panX: Float,
    renderZoom: Float,
    cached: (Int, Int) -> Bitmap?,
    render: suspend (Int, Int) -> Bitmap?,
) {
    val palette = AetherTheme.palette
    val targetWidth = (widthPx * renderZoom).roundToInt()
    val bitmap by produceState(
        initialValue = cached(index, targetWidth) ?: cached(index, widthPx),
        index,
        renderVersion,
        targetWidth,
    ) {
        cached(index, targetWidth)?.let {
            value = it
            return@produceState
        }
        if (value == null && targetWidth != widthPx) value = render(index, widthPx)
        value = render(index, targetWidth) ?: value
    }

    Surface(
        shape = AetherShapes.small,
        color = palette.surfaceElevated,
        shadowElevation = 1.dp,
        // Zoom changes the page's real size, not just how it's drawn: a page scaled only on screen keeps
        // its old height in the list and spills over the pages next to it.
        modifier = Modifier
            .fillMaxWidth()
            .wrapContentWidth(Alignment.CenterHorizontally, unbounded = true)
            .requiredWidth(pageWidth * zoom)
            .graphicsLayer { translationX = panX },
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Page ${index + 1}",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AetherShapes.small),
            )
        } else {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.707f),
                contentAlignment = Alignment.Center,
            ) {
                Text("Page ${index + 1}", style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
            }
        }
    }
}

@Composable
private fun PdfPasswordPromptCard(
    error: String?,
    onSubmit: (String) -> Unit,
) {
    val palette = AetherTheme.palette
    var password by remember { mutableStateOf("") }
    Box(
        modifier = Modifier.fillMaxSize().padding(AetherSpacing.lg),
        contentAlignment = Alignment.Center,
    ) {
        AetherCard(elevated = true) {
            Text("Password required", style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
            Spacer(modifier = Modifier.height(AetherSpacing.xxs))
            Text("Enter the password to view this PDF.", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            AetherPasswordField(
                value = password,
                onValueChange = { password = it },
                label = "Password",
                isError = error != null,
                supportingText = error,
            )
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            AetherButton(
                enabled = password.isNotEmpty(),
                onClick = { onSubmit(password) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Open")
            }
        }
    }
}

/**
 * Clean Lock / Unlock dialog offering the exact choice:
 * - Unlock: "Unlock this file" vs "Save unlocked copy"
 * - Lock:   "Lock this file"   vs "Save locked copy"
 */
@Composable
fun PdfLockUnlockDialog(
    isLocked: Boolean,
    fileName: String,
    onDismiss: () -> Unit,
    onConfirm: (password: String, inPlace: Boolean) -> Unit,
) {
    val palette = AetherTheme.palette
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var inPlace by remember { mutableStateOf(true) }

    val mismatch = !isLocked && confirmPassword.isNotEmpty() && password != confirmPassword
    val canSubmit = password.isNotEmpty() && (isLocked || password == confirmPassword)

    AetherDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isLocked) "Unlock PDF" else "Lock PDF", color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AetherPasswordField(value = password, onValueChange = { password = it }, label = "Password")
                if (!isLocked) {
                    AetherPasswordField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        label = "Confirm password",
                        isError = mismatch,
                        supportingText = if (mismatch) "Passwords don't match" else null,
                    )
                }
                Column(modifier = Modifier.selectableGroup()) {
                    RadioRow(if (isLocked) "Unlock this file" else "Lock this file", selected = inPlace) { inPlace = true }
                    RadioRow(if (isLocked) "Save unlocked copy" else "Save locked copy", selected = !inPlace) { inPlace = false }
                }
            }
        },
        confirmButton = {
            AetherButton(enabled = canSubmit, onClick = { onConfirm(password, inPlace) }) {
                Text(if (isLocked) "Unlock" else "Lock")
            }
        },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
    )
}

@Composable
private fun RadioRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(AetherShapes.extraSmall)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(AetherSpacing.xs))
        Text(label, style = MaterialTheme.typography.bodyMedium, color = AetherTheme.palette.inkPrimary)
    }
}

@Composable
private fun PageSpecDialog(
    title: String,
    hint: String,
    actionLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    val palette = AetherTheme.palette
    var spec by remember { mutableStateOf("") }
    AetherDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                AetherTextField(value = spec, onValueChange = { spec = it }, label = "Pages")
            }
        },
        confirmButton = {
            AetherButton(enabled = spec.isNotBlank(), onClick = { onConfirm(spec.trim()) }) {
                Text(actionLabel)
            }
        },
        dismissButton = { AetherCancelButton(onClick = onDismiss) },
    )
}
