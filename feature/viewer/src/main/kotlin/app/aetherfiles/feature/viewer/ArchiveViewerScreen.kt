package app.aetherfiles.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherFileIconBadge
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.rememberLoadOnScrollCount
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import java.io.File

@Composable
fun ArchiveViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    onOpenExtractedFolder: (StorageReference) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArchiveViewerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var pendingExtractSubfolder by remember { mutableStateOf<Boolean?>(null) }

    BackHandler { onBack() }

    LaunchedEffect(entry.reference.id) {
        viewModel.load(File(entry.reference.id))
    }

    LaunchedEffect(state.message) {
        val msg = state.message ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissMessage()
    }

    val subtitle = buildString {
        state.format?.let { append(it.label) }
        if (state.entries.isNotEmpty()) {
            if (isNotEmpty()) append(" · ")
            append("${state.entries.size} item(s)")
        }
        if (state.totalUncompressedBytes > 0L) {
            if (isNotEmpty()) append(" · ")
            append(FileFormatters.formatBytes(state.totalUncompressedBytes))
        }
        if (state.isEncrypted) append(" · Locked")
    }.ifBlank { null }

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
                        if (subtitle != null) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    state.extractedDestination?.let { dest ->
                        TextButton(onClick = { onOpenExtractedFolder(dest) }) {
                            Text("Open folder", color = palette.accent)
                        }
                    }
                }
            }
        },
        bottomBar = {
            if (!state.isLoading && state.error == null) {
                Surface(color = palette.surfacePrimary) {
                    Column(modifier = Modifier.fillMaxWidth().padding(AetherSpacing.md)) {
                        if (state.isExtracting) {
                            Text(
                                text = state.extractProgressText ?: "Extracting…",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = palette.accent,
                                trackColor = palette.surfaceSecondary,
                            )
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        pendingExtractSubfolder = false
                                        viewModel.extract(toSubfolder = false)
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Extract here", color = palette.inkPrimary)
                                }
                                Button(
                                    onClick = {
                                        pendingExtractSubfolder = true
                                        viewModel.extract(toSubfolder = true)
                                    },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = palette.accent,
                                        contentColor = palette.accentOn,
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Extract to folder")
                                }
                            }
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
            when {
                state.isLoading -> AetherLoadingState("Reading archive…")
                state.error != null -> AetherErrorState(title = "Couldn't read archive", message = state.error.orEmpty())
                state.entries.isEmpty() -> AetherEmptyState(
                    title = "Archive is empty",
                    subtitle = "No files were found inside this archive.",
                    icon = Icons.Outlined.FolderZip,
                )
                else -> {
                    val shown = rememberLoadOnScrollCount(
                        total = state.entries.size,
                        resetKey = state.fileName,
                        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
                    )
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(state.entries.subList(0, shown), key = { it.path + "_" + it.isDirectory }) { item ->
                            val ext = FileFormatters.extractExtension(item.name, item.isDirectory)
                            val cat = FileFormatters.classifyCategory(item.isDirectory, ext, null)
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = palette.surfacePrimary,
                                border = BorderStroke(1.dp, palette.borderSubtle),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = AetherSpacing.sm, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    AetherFileIconBadge(category = cat, isDirectory = item.isDirectory, size = 36.dp)
                                    Spacer(modifier = Modifier.width(AetherSpacing.sm))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = item.path.ifBlank { item.name },
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = palette.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (!item.isDirectory && item.uncompressedBytes >= 0L) {
                                            Text(
                                                text = FileFormatters.formatBytes(item.uncompressedBytes),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = palette.inkSecondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (state.needsPassword) {
        var password by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = viewModel::dismissPasswordPrompt,
            containerColor = palette.surfaceElevated,
            title = { Text("Archive password", color = palette.inkPrimary) },
            text = {
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    label = { Text("Password") },
                    isError = state.passwordError != null,
                    supportingText = state.passwordError?.let { msg -> { Text(msg) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                Button(
                    enabled = password.isNotEmpty(),
                    colors = ButtonDefaults.buttonColors(containerColor = palette.accent, contentColor = palette.accentOn),
                    onClick = {
                        val sub = pendingExtractSubfolder
                        if (sub != null) {
                            viewModel.extract(toSubfolder = sub, passwordOverride = password)
                        } else {
                            viewModel.submitPassword(password)
                        }
                    },
                ) {
                    Text("Unlock")
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPasswordPrompt) {
                    Text("Cancel", color = palette.inkSecondary)
                }
            },
        )
    }
}
