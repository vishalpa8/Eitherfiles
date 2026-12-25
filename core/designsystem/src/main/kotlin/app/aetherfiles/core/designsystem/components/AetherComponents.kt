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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.BreadcrumbSegment
import app.aetherfiles.core.model.FileCategory

@Composable
fun AetherCard(
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    shape: Shape = RoundedCornerShape(18.dp),
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(AetherSpacing.md),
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
            TextButton(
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

@Composable
fun AetherBreadcrumbBar(
    segments: List<BreadcrumbSegment>,
    onSegmentClick: (BreadcrumbSegment) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = AetherTheme.palette
    val scrollState = rememberScrollState()
    LaunchedEffect(segments.size) {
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
    message: String = "Loading...",
    modifier: Modifier = Modifier,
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
            .padding(AetherSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surfaceSecondary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = palette.inkSecondary,
                modifier = Modifier.size(28.dp),
            )
        }
        Spacer(modifier = Modifier.height(AetherSpacing.md))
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
            Spacer(modifier = Modifier.height(AetherSpacing.md))
            Button(
                onClick = onActionClick,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.accentOn,
                ),
            ) {
                Text(text = actionLabel)
            }
        }
    }
}

@Composable
fun AetherErrorState(
    title: String,
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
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
            Button(
                onClick = onPrimaryAction,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = palette.accent,
                    contentColor = palette.accentOn,
                ),
            ) {
                Text(text = primaryActionLabel)
            }
            if (secondaryActionLabel != null && onSecondaryAction != null) {
                TextButton(onClick = onSecondaryAction) {
                    Text(text = secondaryActionLabel, color = palette.accent)
                }
            }
        }
    }
}
