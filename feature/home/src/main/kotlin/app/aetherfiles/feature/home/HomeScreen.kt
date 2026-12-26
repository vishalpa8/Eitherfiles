package app.aetherfiles.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.SdStorage
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBanner
import app.aetherfiles.core.designsystem.components.AetherBrandMark
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherPill
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherStorageMeter
import app.aetherfiles.core.designsystem.components.AetherTabPage
import app.aetherfiles.core.designsystem.components.AetherUpdateCard
import app.aetherfiles.core.designsystem.components.rememberUpdateInstaller
import app.aetherfiles.core.designsystem.theme.AetherShapes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.AppUpdateState
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.MediaCategoryRoot
import app.aetherfiles.core.model.StorageLocation
import app.aetherfiles.core.model.StorageProviderType
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.nearby.note
import app.aetherfiles.core.storage.localFilePath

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
    val triggerInstall = rememberUpdateInstaller(viewModel::canRequestPackageInstalls, viewModel::installUpdate)

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    AetherTabPage(
        title = "Aether Files",
        subtitle = "Files, handled with precision.",
        onOpenMenu = onOpenDrawer,
        titleIcon = { AetherBrandMark(size = 28.dp) },
        modifier = modifier,
    ) {
        // Optional app update banner (shown only when a newer release exists or is installing)
        val uState = state.updateState
        val showUpdate = when (uState) {
            is AppUpdateState.Available -> !state.updateDismissed
            is AppUpdateState.Downloading, is AppUpdateState.Installing -> true
            is AppUpdateState.Error -> uState.retryInfo != null && !state.updateDismissed
            else -> false
        }
        if (showUpdate) {
            item(key = "app_update") {
                AetherUpdateCard(state = uState, onInstall = triggerInstall, onLater = viewModel::dismissUpdateOffer)
            }
        }

        // Optional status toast card
        if (state.statusBanner != null) {
            item(key = "banner") {
                AetherBanner(message = state.statusBanner.orEmpty(), onDismiss = viewModel::dismissBanner)
            }
        }

        // Active Nearby transfer summary when open
        if (state.nearbyState.phase.isOpen) {
            item(key = "active_nearby") {
                val note = state.nearbyState.note()
                AetherCard(elevated = true, onClick = onOpenTransfers) {
                    Text(
                        text = note.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = note.text,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    note.percent?.let { pct ->
                        Spacer(modifier = Modifier.height(AetherSpacing.xs))
                        AetherProgressBar(fraction = if (pct < 0) null else pct / 100f)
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
                    AetherProgressBar(fraction = top.fraction)
                    Spacer(modifier = Modifier.height(AetherSpacing.xxs))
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
                AetherCard(elevated = true, onClick = { onOpenLocation(primary.rootReference) }) {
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
                                .clip(AetherShapes.small)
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
                        AetherPill(icon, label, onClick = { onOpenLocation(viewModel.mediaRootReference(root)) })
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
                        AetherPill(
                            icon = Icons.Outlined.Star,
                            label = fav.label,
                            onClick = { onOpenLocation(fav.reference) },
                            iconTint = palette.warmAccent,
                        )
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
                AetherListRow(
                    title = entry.name,
                    subtitle = "${FileFormatters.formatBytes(entry.sizeBytes)} · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}",
                    onClick = { onOpenFile(entry) },
                    leading = { AetherFileThumbnail(entry, entry.localFilePath) },
                )
            }
        }
    }
}

@Composable
private fun StorageLocationPill(
    location: StorageLocation,
    onClick: () -> Unit,
) {
    val avail = location.availableBytes
    AetherPill(
        icon = if (location.providerType == StorageProviderType.REMOVABLE) Icons.Outlined.SdStorage else Icons.Outlined.PhoneAndroid,
        label = location.label,
        detail = if (avail != null) "${FileFormatters.formatBytes(avail)} free" else location.subtitle,
        onClick = onClick,
    )
}

