package app.aetherfiles.core.designsystem.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VideoFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherShapes
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.FileCategory

@Composable
fun AetherCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    shape: Shape = AetherShapes.medium,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(AetherSpacing.sm),
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = AetherTheme.palette
    val containerColor = if (elevated) palette.surfaceElevated else palette.surfacePrimary
    val border = BorderStroke(1.dp, palette.border)

    if (onClick != null) {
        Surface(
            modifier = modifier,
            onClick = onClick,
            shape = shape,
            color = containerColor,
            border = border,
            shadowElevation = if (elevated) 1.dp else 0.dp,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = border,
            shadowElevation = if (elevated) 1.dp else 0.dp,
        ) {
            Column(modifier = Modifier.padding(contentPadding), content = content)
        }
    }
}

@Composable
fun AetherSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    val palette = AetherTheme.palette
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = palette.inkSecondary,
        )
        if (actionLabel != null && onActionClick != null) {
            AetherTextButton(
                onClick = onActionClick,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    text = actionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.accent,
                )
            }
        }
    }
}

@Composable
fun AetherSearchTriggerBar(
    placeholder: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    Surface(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = palette.surfaceElevated,
        border = BorderStroke(1.dp, palette.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(40.dp)
                .padding(horizontal = AetherSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = null,
                tint = palette.inkMuted,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(AetherSpacing.sm))
            Text(
                text = placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun AetherStorageMeter(
    fraction: Float,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
) {
    val palette = AetherTheme.palette
    val indicatorColor = when {
        fraction >= 0.90f -> palette.destructive
        fraction >= 0.78f -> palette.warmAccent
        else -> palette.accent
    }
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(6.dp)),
        color = indicatorColor,
        trackColor = palette.surfaceSecondary,
    )
}

/** A small rounded label for an item's state, such as Paused or Failed. */
@Composable
fun AetherStatusChip(label: String, tint: Color, container: Color, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(8.dp), color = container, modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/** A message at the top of a page that stays until it's dismissed, such as "2 transfers were paused". */
@Composable
fun AetherBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    dismissLabel: String = "Dismiss",
) {
    val palette = AetherTheme.palette
    AetherCard(elevated = true, modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                if (title != null) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = palette.inkPrimary)
                }
                Text(
                    text = message,
                    style = if (title != null) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    color = if (title != null) palette.inkSecondary else palette.inkPrimary,
                )
            }
            AetherTextButton(onClick = onDismiss) { Text(dismissLabel, color = palette.accent) }
        }
    }
}

/** A tappable shortcut with an icon and a label, such as a category or a favourite folder. */
@Composable
fun AetherPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
    iconTint: Color = AetherTheme.palette.accent,
) {
    val palette = AetherTheme.palette
    Surface(
        onClick = onClick,
        shape = AetherShapes.small,
        color = palette.surfacePrimary,
        border = BorderStroke(1.dp, palette.border),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = AetherSpacing.sm, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(AetherSpacing.xs))
            Column {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = palette.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail != null) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/** A compact filter chip; every chip group in the app uses this so they look and space alike. */
@Composable
fun AetherChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val palette = AetherTheme.palette
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FilterChip(
            selected = selected,
            onClick = onClick,
            label = { Text(label, maxLines = 1) },
            modifier = modifier,
            shape = AetherButtonDefaults.Shape,
            colors = FilterChipDefaults.filterChipColors(
                containerColor = palette.surfacePrimary,
                labelColor = palette.inkSecondary,
                selectedContainerColor = palette.accentSubtle,
                selectedLabelColor = palette.accent,
            ),
            border = FilterChipDefaults.filterChipBorder(
                enabled = true,
                selected = selected,
                borderColor = palette.borderSubtle,
                selectedBorderColor = palette.accent,
            ),
        )
    }
}

/**
 * One row of a file-style list: a leading picture, the name and a detail line, then trailing actions.
 * [onLongClick] is offered to accessibility services; lists add the long-press gesture themselves.
 */
@Composable
fun AetherListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    leading: (@Composable () -> Unit)? = null,
    titleBadge: (@Composable () -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    subtitleMaxLines: Int = 1,
) {
    val palette = AetherTheme.palette
    val select = onLongClick
    Surface(
        shape = AetherShapes.small,
        color = if (selected) palette.accentSubtle else palette.surfacePrimary,
        border = BorderStroke(1.dp, if (selected) palette.accent else palette.borderSubtle),
        modifier = modifier
            .fillMaxWidth()
            .clip(AetherShapes.small)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .then(
                if (select != null) {
                    Modifier.semantics { onLongClick(label = "Select") { select(); true } }
                } else {
                    Modifier
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = AetherSpacing.sm, end = if (trailing != null) AetherSpacing.xxs else AetherSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (leading != null) {
                leading()
                Spacer(modifier = Modifier.width(AetherSpacing.sm))
            }
            Column(modifier = Modifier.weight(1f).padding(vertical = AetherSpacing.xs)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    titleBadge?.invoke()
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.inkSecondary,
                        maxLines = subtitleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing?.invoke(this)
        }
    }
}

/** The app's progress bar; a null [fraction] runs indeterminate while the total is still unknown. */
@Composable
fun AetherProgressBar(
    fraction: Float?,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
) {
    val palette = AetherTheme.palette
    val shaped = modifier
        .fillMaxWidth()
        .height(height)
        .clip(RoundedCornerShape(height / 2))
    if (fraction == null) {
        LinearProgressIndicator(modifier = shaped, color = palette.accent, trackColor = palette.surfaceSecondary)
    } else {
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = shaped,
            color = palette.accent,
            trackColor = palette.surfaceSecondary,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

@Composable
fun AetherBreadcrumbBar(
    segments: List<BreadcrumbSegment>,
    onSegmentClick: (BreadcrumbSegment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    val scrollState = rememberScrollState()
    LaunchedEffect(segments) {
        scrollState.animateScrollTo(scrollState.maxValue)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .padding(horizontal = AetherSpacing.md, vertical = AetherSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        segments.forEachIndexed { index, segment ->
            val isLast = index == segments.lastIndex
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isLast) palette.surfaceElevated else Color.Transparent,
                border = if (isLast) BorderStroke(1.dp, palette.borderSubtle) else null,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = !isLast) { onSegmentClick(segment) },
            ) {
                Text(
                    text = segment.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isLast) palette.inkPrimary else palette.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
            if (!isLast) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = palette.inkMuted,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun AetherFileIconBadge(
    category: FileCategory,
    isDirectory: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 42.dp,
) {
    val palette = AetherTheme.palette
    val (icon, tint, container) = when {
        isDirectory || category == FileCategory.FOLDERS -> Triple(
            Icons.Outlined.Folder,
            palette.accent,
            palette.accentSubtle,
        )
        category == FileCategory.IMAGES -> Triple(
            Icons.Outlined.Image,
            palette.accentPressed,
            palette.surfaceSecondary,
        )
        category == FileCategory.VIDEOS -> Triple(
            Icons.Outlined.VideoFile,
            palette.warmAccent,
            palette.warmSubtle,
        )
        category == FileCategory.AUDIO -> Triple(
            Icons.Outlined.AudioFile,
            palette.accent,
            palette.surfaceSecondary,
        )
        category == FileCategory.DOCUMENTS -> Triple(
            Icons.Outlined.Description,
            palette.inkPrimary,
            palette.surfaceSecondary,
        )
        category == FileCategory.ARCHIVES -> Triple(
            Icons.Outlined.FolderZip,
            palette.warmAccent,
            palette.warmSubtle,
        )
        category == FileCategory.APKS -> Triple(
            Icons.Outlined.Android,
            palette.accent,
            palette.accentSubtle,
        )
        else -> Triple(
            Icons.AutoMirrored.Outlined.InsertDriveFile,
            palette.inkSecondary,
            palette.surfaceSecondary,
        )
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(12.dp))
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(size * 0.54f),
        )
    }
}

@Composable
fun AetherLoadingState(
    modifier: Modifier = Modifier,
    message: String = "Loading...",
) {
    val palette = AetherTheme.palette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(AetherSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator(
            color = palette.accent,
            strokeWidth = 2.5.dp,
            modifier = Modifier.size(28.dp),
        )
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkSecondary,
        )
    }
}

@Composable
fun AetherEmptyState(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = Icons.Outlined.FolderOpen,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
) {
    val palette = AetherTheme.palette
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(AetherSpacing.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(AetherShapes.small)
                .background(palette.surfaceSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.inkSecondary,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = palette.inkPrimary,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(AetherSpacing.xxs))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkSecondary,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onActionClick != null) {
            Spacer(modifier = Modifier.height(AetherSpacing.sm))
            AetherButton(onClick = onActionClick) { Text(text = actionLabel) }
        }
    }
}

@Composable
fun AetherErrorState(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    AetherEmptyState(
        title = title,
        subtitle = message,
        modifier = modifier,
        icon = Icons.Outlined.ErrorOutline,
        actionLabel = if (onRetry != null) "Retry" else null,
        onActionClick = onRetry,
    )
}

@Composable
fun AetherPermissionCard(
    title: String,
    description: String,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val palette = AetherTheme.palette
    AetherCard(modifier = modifier.fillMaxWidth(), elevated = true) {
        Row(verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.warmSubtle),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.LockOpen,
                    contentDescription = null,
                    tint = palette.warmAccent,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(modifier = Modifier.width(AetherSpacing.sm))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkSecondary,
                )
            }
        }
        Spacer(modifier = Modifier.height(AetherSpacing.sm))
        Row(
            horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AetherButton(onClick = onPrimaryAction) { Text(text = primaryActionLabel) }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                AetherTextButton(onClick = onSecondaryAction) {
                    Text(text = secondaryActionLabel, color = palette.accent)
                }
            }
        }
    }
}
