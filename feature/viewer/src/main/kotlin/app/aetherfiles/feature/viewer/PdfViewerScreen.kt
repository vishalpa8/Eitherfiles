package app.aetherfiles.feature.viewer

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.RotateRight
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import java.io.File

@Composable
fun PdfViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    onOpenExternal: () -> Unit,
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

    BackHandler { onBack() }

    LaunchedEffect(entry.reference.id) {
        viewModel.load(File(entry.reference.id))
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissMessage()
    }

    val currentPage by remember {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, state.pageCount.coerceAtLeast(1)) }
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
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back", tint = palette.inkPrimary)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.fileName.ifBlank { entry.name },
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (state.pageCount > 0) {
                            Text(
                                text = "Page $currentPage of ${state.pageCount}",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                    }
                    if (!state.isLoading && state.error == null && !state.needsPassword) {
                        IconButton(onClick = { showLockDialog = true }) {
                            Icon(
                                imageVector = if (state.isEncrypted) Icons.Outlined.LockOpen else Icons.Outlined.Lock,
                                contentDescription = if (state.isEncrypted) "Unlock PDF" else "Lock PDF",
                                tint = palette.inkPrimary,
                            )
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Outlined.MoreVert, "More", tint = palette.inkPrimary)
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false },
                                containerColor = palette.surfaceElevated,
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Extract pages") },
                                    leadingIcon = { Icon(Icons.Outlined.ContentCut, null) },
                                    onClick = {
                                        showMenu = false
                                        showSplitDialog = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("Rotate 90°") },
                                    leadingIcon = { Icon(Icons.Outlined.RotateRight, null) },
                                    onClick = {
                                        showMenu = false
                                        viewModel.rotateAll(90)
                                    },
                                )
                                if (state.pageCount > 1) {
                                    DropdownMenuItem(
                                        text = { Text("Reorder pages") },
                                        leadingIcon = { Icon(Icons.Outlined.SwapVert, null) },
                                        onClick = {
                                            showMenu = false
                                            showReorderDialog = true
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Open with…") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.OpenInNew, null) },
                                    onClick = {
                                        showMenu = false
                                        onOpenExternal()
                                    },
                                )
                            }
                        }
                    } else {
                        IconButton(onClick = onOpenExternal) {
                            Icon(Icons.AutoMirrored.Outlined.OpenInNew, "Open with…", tint = palette.inkPrimary)
                        }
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
            if (state.isBusy) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                    color = palette.accent,
                    trackColor = palette.surfaceSecondary,
                )
            }
            when {
                state.isLoading -> AetherLoadingState("Opening PDF…")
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
                else -> {
                    val density = LocalDensity.current
                    val widthPx = with(density) { (LocalConfiguration.current.screenWidthDp.dp - 24.dp).roundToPx() }
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                detectTransformGestures { _, _, zoomChange, _ ->
                                    if (zoomChange != 1f) {
                                        zoom = (zoom * zoomChange).coerceIn(1f, 3f)
                                    }
                                }
                            },
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(state.pageCount, key = { idx -> "${state.renderVersion}_$idx" }) { index ->
                            PdfPageItem(
                                index = index,
                                renderVersion = state.renderVersion,
                                widthPx = widthPx,
                                zoom = zoom,
                                render = viewModel::renderPage,
                            )
                        }
                    }
                }
            }
        }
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
private fun PdfPageItem(
    index: Int,
    renderVersion: Int,
    widthPx: Int,
    zoom: Float,
    render: suspend (Int, Int) -> Bitmap?,
) {
    val palette = AetherTheme.palette
    val bitmap by produceState<Bitmap?>(initialValue = null, index, renderVersion, widthPx) {
        value = render(index, widthPx)
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = palette.surfaceElevated,
        shadowElevation = 1.dp,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = zoom
                scaleY = zoom
            },
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Page ${index + 1}",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp)),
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
            Spacer(modifier = Modifier.height(4.dp))
            Text("Enter the password to view this PDF.", style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                label = { Text("Password") },
                isError = error != null,
                supportingText = error?.let { msg -> { Text(msg) } },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            Button(
                enabled = password.isNotEmpty(),
                onClick = { onSubmit(password) },
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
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

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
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
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Password") },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!isLocked) {
                    OutlinedTextField(
                        value = confirmPassword,
                        onValueChange = { confirmPassword = it },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        label = { Text("Confirm password") },
                        isError = mismatch,
                        supportingText = if (mismatch) ({ Text("Passwords don't match") }) else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = inPlace, onClick = { inPlace = true })
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isLocked) "Unlock this file" else "Lock this file",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkPrimary,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    RadioButton(selected = !inPlace, onClick = { inPlace = false })
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isLocked) "Save unlocked copy" else "Save locked copy",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkPrimary,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSubmit,
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(password, inPlace) },
            ) {
                Text(if (isLocked) "Unlock" else "Lock")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.inkSecondary)
            }
        },
    )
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
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceElevated,
        title = { Text(title, color = palette.inkPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                Text(hint, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                OutlinedTextField(
                    value = spec,
                    onValueChange = { spec = it },
                    singleLine = true,
                    label = { Text("Pages") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = spec.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                onClick = { onConfirm(spec.trim()) },
            ) {
                Text(actionLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.inkSecondary)
            }
        },
    )
}
