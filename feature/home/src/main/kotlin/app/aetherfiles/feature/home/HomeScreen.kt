package app.aetherfiles.feature.home

import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherTextButton
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBrandMark
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherStorageMeter
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.AppUpdateState
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.MediaCategoryRoot
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider

@Composable
fun HomeScreen(
    onOpenDrawer: () -> Unit,
    onOpenLocation: (StorageReference) -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenFile: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val context = LocalContext.current

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        if (viewModel.canRequestPackageInstalls()) {
            viewModel.installUpdate()
        }
    }

    val triggerInstall: () -> Unit = {
        if (viewModel.canRequestPackageInstalls()) {
            viewModel.installUpdate()
        } else {
            unknownSourcesLauncher.launch(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null)),
            )
        }
    }

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
        contentPadding = PaddingValues(
            start = AetherSpacing.md,
            end = AetherSpacing.md,
            top = AetherSpacing.md,
            bottom = AetherSpacing.xl,
        ),
        verticalArrangement = Arrangement.spacedBy(AetherSpacing.md),
    ) {
        // 1. Header with left hamburger button for sidebar navigation
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onOpenDrawer) {
                    Icon(
                        imageVector = Icons.Outlined.Menu,
                        contentDescription = "Open navigation menu",
                        tint = palette.inkPrimary,
                    )
                }
                Spacer(modifier = Modifier.width(4.dp))
                AetherBrandMark(size = 34.dp)
                Spacer(modifier = Modifier.width(AetherSpacing.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Aether Files",
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = "Files, handled with precision.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        }

        // Optional app update banner (shown only when a newer release exists or is installing)
        val uState = state.updateState
        val showUpdate = when (uState) {
            is AppUpdateState.Available -> !state.updateDismissed
            is AppUpdateState.Downloading, is AppUpdateState.Installing -> true
            is AppUpdateState.Error -> uState.retryInfo != null
            else -> false
        }
        if (showUpdate) {
            item(key = "app_update") {
                HomeUpdateBanner(
                    state = uState,
                    onInstall = triggerInstall,
                    onLater = viewModel::dismissUpdateOffer,
                )
            }
        }

        // Optional status toast card
        if (state.statusBanner != null) {
            item(key = "banner") {
                AetherCard(elevated = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = state.statusBanner.orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.inkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        AetherTextButton(onClick = viewModel::dismissBanner) {
                            Text("Dismiss", color = palette.accent)
                        }
                    }
                }
            }
        }

        // 3. Active transfers summary when running
        if (state.activeOperations.isNotEmpty()) {
            item(key = "active_transfers") {
                val top = state.activeOperations.first()
                AetherCard(elevated = true, onClick = onOpenTransfers) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = top.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.width(AetherSpacing.xs))
                        Text(
                            text = "${(top.fraction * 100).toInt()}%",
                            style = MaterialTheme.typography.labelLarge,
                            color = palette.accent,
                        )
                    }
                    Spacer(modifier = Modifier.height(AetherSpacing.xs))
                    LinearProgressIndicator(
                        progress = { top.fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(4.dp)),
                        color = palette.accent,
                        trackColor = palette.surfaceSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = buildString {
                            append(top.currentItemName ?: "Working...")
                            if (state.activeOperations.size > 1) {
                                append("  ·  +${state.activeOperations.size - 1} active")
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // 4. Present Storage Overview (Internal Storage + any currently mounted external drives)
        val primary = state.primaryStorage
        if (primary != null) {
            item(key = "storage_overview") {
                AetherCard(
                    elevated = true,
                    shape = RoundedCornerShape(20.dp),
                    onClick = { onOpenLocation(primary.rootReference) },
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = primary.label,
                                style = MaterialTheme.typography.titleLarge,
                                color = palette.inkPrimary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            val used = primary.usedBytes
                            val total = primary.totalBytes
                            val avail = primary.availableBytes
                            Text(
                                text = if (used != null && total != null && avail != null) {
                                    "${FileFormatters.formatBytes(used)} used of ${FileFormatters.formatBytes(total)} · ${FileFormatters.formatBytes(avail)} free"
                                } else {
                                    primary.subtitle
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(palette.accentSubtle),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PhoneAndroid,
                                contentDescription = null,
                                tint = palette.accent,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (primary.totalBytes != null) {
                        Spacer(modifier = Modifier.height(AetherSpacing.sm))
                        AetherStorageMeter(fraction = primary.usedFraction)
                    }
                }
            }
        }

        val externalDrives = state.storageLocations.filter { !it.isPrimary }
        if (externalDrives.isNotEmpty()) {
            item(key = "external_drives") {
                Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    AetherSectionHeader(title = "Connected Drives")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                    ) {
                        externalDrives.forEach { loc ->
                            StorageLocationPill(
                                location = loc,
                                onClick = { onOpenLocation(loc.rootReference) },
                            )
                        }
                    }
                }
            }
        }

        // 6. File Categories
        item(key = "categories") {
            Column(verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                AetherSectionHeader(title = "Categories")
                val categories = listOf(
                    Triple(MediaCategoryRoot.IMAGES, Icons.Outlined.Image, "Images"),
                    Triple(MediaCategoryRoot.VIDEOS, Icons.Outlined.VideoFile, "Videos"),
                    Triple(MediaCategoryRoot.AUDIO, Icons.Outlined.AudioFile, "Audio"),
                    Triple(MediaCategoryRoot.DOCUMENTS, Icons.Outlined.Description, "Documents"),
                    Triple(MediaCategoryRoot.DOWNLOADS, Icons.Outlined.Download, "Downloads"),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                ) {
                    categories.forEach { (root, icon, label) ->
                        Surface(
                            onClick = { onOpenLocation(viewModel.mediaRootReference(root)) },
                            shape = RoundedCornerShape(14.dp),
                            color = palette.surfacePrimary,
                            border = BorderStroke(1.dp, palette.border),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = palette.accent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.inkPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 7. Favorite folders
        if (state.favorites.isNotEmpty()) {
            item(key = "favorites_header") {
                AetherSectionHeader(title = "Favorites")
            }
            item(key = "favorites_row") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                ) {
                    state.favorites.forEach { fav ->
                        Surface(
                            onClick = { onOpenLocation(fav.reference) },
                            shape = RoundedCornerShape(14.dp),
                            color = palette.surfaceElevated,
                            border = BorderStroke(1.dp, palette.border),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.StarOutline,
                                    contentDescription = null,
                                    tint = palette.warmAccent,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = fav.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = palette.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 8. Recent files
        item(key = "recent_header") {
            AetherSectionHeader(
                title = "Recent Files",
                actionLabel = "Browse All",
                onActionClick = { primary?.let { onOpenLocation(it.rootReference) } },
            )
        }

        if (state.recentFiles.isEmpty()) {
            item(key = "recent_empty") {
                AetherCard {
                    Text(
                        text = "No recent files found.",
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.inkPrimary,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Recent documents, photos, and downloads will appear here automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
        } else {
            items(state.recentFiles, key = { it.reference.stableKey }) { entry ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onOpenFile(entry) },
                    shape = RoundedCornerShape(14.dp),
                    color = palette.surfacePrimary,
                    border = BorderStroke(1.dp, palette.borderSubtle),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = AetherSpacing.sm, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AetherFileThumbnail(
                            filePath = entry.reference.id.takeIf {
                                entry.reference.providerId == LocalStorageProvider.PROVIDER_ID
                            },
                            category = entry.category,
                            isDirectory = entry.isDirectory,
                            isPdf = entry.extension.equals("pdf", ignoreCase = true),
                            size = 40.dp,
                        )
                        Spacer(modifier = Modifier.width(AetherSpacing.sm))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = entry.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = palette.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${FileFormatters.formatBytes(entry.sizeBytes)} · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }

}

@Composable
private fun HomeUpdateBanner(
    state: AppUpdateState,
    onInstall: () -> Unit,
    onLater: () -> Unit,
) {
    val palette = AetherTheme.palette
    AetherCard(elevated = true) {
        when (state) {
            is AppUpdateState.Available -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Update available · v${state.info.version}",
                            style = MaterialTheme.typography.titleMedium,
                            color = palette.inkPrimary,
                        )
                        if (state.info.notes.isNotBlank()) {
                            Text(
                                text = state.info.notes.lineSequence().firstOrNull().orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    AetherTextButton(onClick = onLater) {
                        Text("Later", color = palette.inkSecondary)
                    }
                    AetherButton(
                        onClick = onInstall,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.accentOn,
                        ),
                    ) {
                        Text("Update")
                    }
                }
            }
            is AppUpdateState.Downloading -> {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Downloading v${state.info.version}…",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.inkPrimary,
                    )
                    Text(
                        text = "${(state.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = palette.accent,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = palette.accent,
                    trackColor = palette.surfaceSecondary,
                )
            }
            is AppUpdateState.Installing -> {
                Text(
                    text = "Installing v${state.info.version}…",
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.inkPrimary,
                )
                Spacer(modifier = Modifier.height(8.dp))
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = palette.accent,
                    trackColor = palette.surfaceSecondary,
                )
            }
            is AppUpdateState.Error -> {
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.destructive,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AetherButton(
                        onClick = onInstall,
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = palette.accent,
                            contentColor = palette.accentOn,
                        ),
                    ) {
                        Text("Try again")
                    }
                    AetherTextButton(onClick = onLater) {
                        Text("Later", color = palette.inkSecondary)
                    }
                }
            }
            else -> Unit
        }
    }
}

@Composable
private fun StorageLocationPill(
    location: StorageLocation,
    onClick: () -> Unit,
) {
    val palette = AetherTheme.palette
    val icon = when (location.providerType) {
        StorageProviderType.REMOVABLE -> Icons.Outlined.SdStorage
        else -> Icons.Outlined.PhoneAndroid
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = palette.surfacePrimary,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.accent,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column {
                Text(
                    text = location.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.inkPrimary,
                    maxLines = 1,
                )
                val avail = location.availableBytes
                Text(
                    text = if (avail != null) "${FileFormatters.formatBytes(avail)} free" else location.subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = palette.inkSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

