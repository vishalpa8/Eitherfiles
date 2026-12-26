package app.aetherfiles.feature.search

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherBar
import app.aetherfiles.core.designsystem.components.AetherChip
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherIconButton
import app.aetherfiles.core.designsystem.components.AetherListRow
import app.aetherfiles.core.designsystem.components.AetherProgressBar
import app.aetherfiles.core.designsystem.components.AetherRecentSearchRow
import app.aetherfiles.core.designsystem.components.AetherTextButton
import app.aetherfiles.core.designsystem.theme.AetherSizes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.localFilePath

@Composable
fun SearchScreen(
    onBack: () -> Unit,
    onOpenDirectory: (StorageReference) -> Unit,
    onOpenFile: (FileEntry) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val palette = AetherTheme.palette
    val isIdle = state.query.isBlank() && state.selectedCategory == null

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        AetherBar {
            AetherIconButton(Icons.AutoMirrored.Outlined.ArrowBack, "Back", onBack)
            AetherCompactSearchField(
                value = state.query,
                onValueChange = viewModel::updateQuery,
                placeholder = "Search files and folders",
                onSearch = viewModel::runSearchNow,
                modifier = Modifier.weight(1f).padding(end = AetherSpacing.xs),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.xxs),
            horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
        ) {
            AetherChip("All", selected = state.selectedCategory == null, onClick = { viewModel.selectCategory(null) })
            FileCategory.entries.forEach { category ->
                AetherChip(
                    label = category.label,
                    selected = state.selectedCategory == category,
                    onClick = { viewModel.selectCategory(category) },
                )
            }
        }
        if (state.query.isEmpty()) {
            AetherRecentSearchRow(
                searches = state.recentSearches,
                onSelect = viewModel::applyRecentSearch,
                onClear = viewModel::clearRecentSearches,
            )
        }

        if (state.isSearching) AetherProgressBar(fraction = null, height = 2.dp)

        if (isIdle) {
            AetherEmptyState(
                title = "Search across your storage",
                subtitle = "Type a file or folder name, or pick a type.",
                icon = Icons.Outlined.Search,
            )
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(AetherSizes.ListGap),
        ) {
            item(key = "status") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val statusText = buildString {
                        append(FileFormatters.count(state.results.size, "match"))
                        if (state.isTruncated) append(" (showing first ${state.results.size})")
                        if (state.scannedCount > 0) append(" · ${state.scannedCount} scanned")
                        if (state.errorMessage != null) append(" · ${state.errorMessage}")
                    }
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (state.errorMessage != null) palette.destructive else palette.inkSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    if (state.isSearching) {
                        AetherTextButton(onClick = viewModel::cancelSearch) {
                            Text("Stop", color = palette.destructive)
                        }
                    }
                }
            }

            if (!state.isSearching && state.results.isEmpty()) {
                item(key = "no_matches") {
                    AetherEmptyState(
                        title = "No matching files",
                        subtitle = "Try a shorter name or another type.",
                        icon = Icons.Outlined.Search,
                    )
                }
            } else {
                items(state.results, key = { it.reference.stableKey }) { entry ->
                    SearchResultRow(
                        entry = entry,
                        onClick = {
                            viewModel.recordCurrentQuery()
                            if (entry.isDirectory) onOpenDirectory(entry.reference) else onOpenFile(entry)
                        },
                        onOpenParent = entry.parentReference?.let { parent ->
                            {
                                viewModel.recordCurrentQuery()
                                onOpenDirectory(parent)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    entry: FileEntry,
    onClick: () -> Unit,
    onOpenParent: (() -> Unit)?,
) {
    AetherListRow(
        title = entry.name,
        subtitle = if (entry.isDirectory) {
            null
        } else {
            "${FileFormatters.formatBytes(entry.sizeBytes)} · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}"
        },
        onClick = onClick,
        leading = { AetherFileThumbnail(entry, entry.localFilePath) },
        trailing = onOpenParent?.let { open ->
            {
                AetherIconButton(
                    Icons.Outlined.FolderOpen,
                    "Open containing folder",
                    open,
                    tint = AetherTheme.palette.accent,
                )
            }
        },
    )
}
