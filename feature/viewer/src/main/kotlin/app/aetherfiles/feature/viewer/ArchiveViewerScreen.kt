package app.aetherfiles.feature.viewer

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Lock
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCancelButton
import app.aetherfiles.core.designsystem.components.AetherDialog
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherFileIconBadge
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherOutlinedButton
import app.aetherfiles.core.designsystem.components.AetherPasswordField
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.components.centeredContentWidth
import app.aetherfiles.core.designsystem.theme.AetherSizes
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
    var pendingExtractSubfolder by remember { mutableStateOf<Boolean?>(null) }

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

    val subtitle = buildString {
        state.format?.let { append(it.label) }
        val lowerBound = if (state.isTruncated) "+" else ""
        if (state.entries.isNotEmpty()) {
            if (isNotEmpty()) append(" · ")
            append(FileFormatters.count(state.entries.size, "item")).append(lowerBound)
        }
        if (state.totalUncompressedBytes > 0L) {
            if (isNotEmpty()) append(" · ")
            append(FileFormatters.formatBytes(state.totalUncompressedBytes)).append(lowerBound)
        }
        if (state.isEncrypted) append(" · Locked")
    }.ifBlank { null }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = palette.canvas,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AetherTopBar(
                title = state.fileName.ifBlank { entry.name },
                subtitle = subtitle,
                onBack = onBack,
                actions = {
                    state.extractedDestination?.let { dest ->
                        AetherTextButton(onClick = { onOpenExtractedFolder(dest) }) {
                            Text("Open folder", color = palette.accent)
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (!state.isLoading && state.error == null) {
                Surface(color = palette.surfacePrimary) {
                    Column(modifier = Modifier.centeredContentWidth().padding(AetherSpacing.md)) {
                        if (state.isExtracting) {
                            Text(
                                text = state.extractProgressText ?: "Extracting…",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(modifier = Modifier.height(AetherSpacing.xs))
                            AetherProgressBar(fraction = null)
                        } else {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                            ) {
                                AetherOutlinedButton(
                                    onClick = {
                                        pendingExtractSubfolder = false
                                        viewModel.extract(toSubfolder = false)
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("Extract here", color = palette.inkPrimary)
                                }
                                AetherButton(
                                    onClick = {
                                        pendingExtractSubfolder = true
                                        viewModel.extract(toSubfolder = true)
                                    },
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text("To new folder")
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
            if (state.isListing && state.error == null && !state.needsPassword) {
                ArchiveListingProgress(bytesRead = state.listingBytesRead, totalBytes = state.listingTotalBytes)
            } else if (state.isLoading) {
                AetherProgressBar(fraction = null)
            }
            when {
                state.isLoading -> Unit
                state.error != null -> AetherErrorState(title = "Couldn't read archive", message = state.error.orEmpty())
                state.isEncrypted && state.entries.isEmpty() -> AetherEmptyState(
                    title = "Archive is locked",
                    subtitle = "Enter the password to view or extract its contents.",
                    icon = Icons.Outlined.Lock,
                    actionLabel = "Unlock",
                    onActionClick = {
                        pendingExtractSubfolder = null
                        viewModel.requestPasswordPrompt()
                    },
                )
                state.entries.isEmpty() -> AetherEmptyState(
                    title = "Archive is empty",
                    subtitle = "No files were found inside this archive.",
                    icon = Icons.Outlined.FolderZip,
                )
                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(AetherSizes.ListGap),
                    ) {
                        // No keys: archives may list the same path more than once (tar -r, duplicate ZIP names).
                        items(state.entries) { item ->
                            AetherListRow(
                                modifier = Modifier.centeredContentWidth(),
                                title = item.path.ifBlank { item.name },
                                subtitle = FileFormatters.formatBytes(item.uncompressedBytes)
                                    .takeIf { !item.isDirectory && item.uncompressedBytes >= 0L },
                                leading = {
                                    AetherFileIconBadge(
                                        category = FileFormatters.classifyCategory(
                                            item.isDirectory,
                                            FileFormatters.extractExtension(item.name, item.isDirectory),
                                            null,
                                        ),
                                        isDirectory = item.isDirectory,
                                        size = AetherSizes.Thumbnail,
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    if (state.needsPassword) {
        var password by remember { mutableStateOf("") }
        val dismissPassword = {
            pendingExtractSubfolder = null
            viewModel.dismissPasswordPrompt()
        }
        AetherDialog(
            onDismissRequest = dismissPassword,
            title = { Text("Archive password", color = palette.inkPrimary) },
            text = {
                AetherPasswordField(
                    value = password,
                    onValueChange = { password = it },
                    label = "Password",
                    isError = state.passwordError != null,
                    supportingText = state.passwordError,
                )
            },
            confirmButton = {
                AetherButton(
                    enabled = password.isNotEmpty(),
                    onClick = {
                        // Kept until the dialog is dismissed or a new extract is chosen: after a wrong
                        // password the dialog comes back, and the retry must extract, not just reopen.
                        val sub = pendingExtractSubfolder
                        if (sub != null) {
                            viewModel.extract(toSubfolder = sub, passwordOverride = password)
                        } else {
                            viewModel.submitPassword(password)
                        }
                    },
                ) {
                    Text(if (pendingExtractSubfolder != null) "Extract" else "Open")
                }
            },
            dismissButton = { AetherCancelButton(onClick = dismissPassword) },
        )
    }
}

@Composable
private fun ArchiveListingProgress(bytesRead: Long, totalBytes: Long) {
    val palette = AetherTheme.palette
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.sm)) {
        Text(
            text = if (totalBytes > 0L) {
                "Reading archive… ${FileFormatters.formatBytes(bytesRead)} of ${FileFormatters.formatBytes(totalBytes)}"
            } else {
                "Reading archive…"
            },
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.xs))
        AetherProgressBar(fraction = if (totalBytes > 0L && bytesRead > 0L) bytesRead.toFloat() / totalBytes else null)
    }
}
