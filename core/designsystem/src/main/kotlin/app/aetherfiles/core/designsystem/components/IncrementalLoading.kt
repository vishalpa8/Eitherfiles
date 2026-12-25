package app.aetherfiles.core.designsystem.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow

/**
 * Returns how many of [total] items to render, growing by [pageSize] as the user scrolls near the end.
 * Resets to the first page whenever [resetKey] changes (new folder, new query, ...).
 */
@Composable
fun rememberLoadOnScrollCount(
    total: Int,
    resetKey: Any?,
    lastVisibleIndex: () -> Int,
    pageSize: Int = 60,
): Int {
    var limit by remember(resetKey) { mutableIntStateOf(pageSize) }
    LaunchedEffect(resetKey, total) {
        snapshotFlow { lastVisibleIndex() }.collect { last ->
            if (last >= limit - pageSize / 3 && limit < total) limit += pageSize
        }
    }
    return minOf(limit, total)
}
