package app.aetherfiles.feature.search

import app.aetherfiles.core.designsystem.components.AetherTextButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherCompactSearchField
import app.aetherfiles.core.designsystem.components.AetherEmptyState
import app.aetherfiles.core.designsystem.components.AetherFileThumbnail
import app.aetherfiles.core.designsystem.components.AetherRecentSearchRow
import app.aetherfiles.core.designsystem.components.firstPage
import app.aetherfiles.core.designsystem.components.rememberLoadOnScrollCount
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileCategory
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.model.StorageReference
import app.aetherfiles.core.storage.local.LocalStorageProvider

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
    val listState = rememberLazyListState()
    val isIdle = state.query.isBlank() && state.selectedCategory == null

    BackHandler { onBack() }

    val shownCount = rememberLoadOnScrollCount(
        total = state.results.size,
        resetKey = state.query to state.selectedCategory,
        lastVisibleIndex = { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 },
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(palette.canvas),
    ) {
        Surface(color = palette.surfacePrimary) {
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = AetherSpacing.xs, end = AetherSpacing.md, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Back",
                            tint = palette.inkPrimary,
                        )
                    }
                    AetherCompactSearchField(
                        value = state.query,
                        onValueChange = viewModel::updateQuery,
                        placeholder = "Search files and folders",
                        onSearch = viewModel::runSearchNow,
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = AetherSpacing.md),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    FilterChip(
                        selected = state.selectedCategory == null,
                        onClick = { viewModel.selectCategory(null) },
                        label = { Text("All") },
                    )
                    FileCategory.entries.forEach { category ->
                        FilterChip(
                            selected = state.selectedCategory == category,
                            onClick = { viewModel.selectCategory(category) },
                            label = { Text(category.label) },
                        )
                    }
                }
                if (state.query.isEmpty()) {
                    AetherRecentSearchRow(searches = state.recentSearches, onSelect = viewModel::applyRecentSearch)
                }
                HorizontalDivider(color = palette.border)
            }
        }

        if (state.isSearching) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = palette.accent,
                trackColor = palette.surfaceSecondary,
            )
        }

        if (isIdle) {
            AetherEmptyState(
                title = "Search across your storage",
                subtitle = "Type a file or folder name, or pick a type.",
                icon = Icons.Outlined.Search,
            )
            return@Column
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
        ) {
            item(key = "status") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${state.results.size} match(es)",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.inkSecondary,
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
                items(state.results.firstPage(shownCount), key = { it.reference.stableKey }) { entry ->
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
    val palette = AetherTheme.palette
    Surface(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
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
                filePath = entry.reference.id.takeIf { entry.reference.providerId == LocalStorageProvider.PROVIDER_ID },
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
                if (!entry.isDirectory) {
                    Text(
                        text = "${FileFormatters.formatBytes(entry.sizeBytes)} · ${FileFormatters.formatTimestamp(entry.lastModifiedEpochMs)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                    )
                }
            }
            if (onOpenParent != null) {
                IconButton(onClick = onOpenParent) {
                    Icon(
                        imageVector = Icons.Outlined.FolderOpen,
                        contentDescription = "Open containing folder",
                        tint = palette.accent,
                    )
                }
            }
        }
    }
}
