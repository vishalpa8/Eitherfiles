package app.aetherfiles.feature.browser

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.isActive
import kotlin.math.abs

/**
 * Long-press an item, then keep the finger down and slide across others to select (or deselect) them.
 * Dragging near the top or bottom edge scrolls the list smoothly at frame rate.
 */
@Composable
internal fun rememberDragToSelect(
    keyAt: (Offset) -> String?,
    onStart: (String) -> Unit,
    onExtend: (String) -> Unit,
    scrollBy: suspend (Float) -> Unit,
): DragToSelectState {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val state = remember(haptics, density) {
        DragToSelectState(
            haptics = haptics,
            edgePx = with(density) { 64.dp.toPx() },
            maxSpeedPxPerSec = with(density) { 960.dp.toPx() },
        )
    }
    SideEffect {
        state.keyAt = keyAt
        state.onStart = onStart
        state.onExtend = onExtend
    }
    val currentScrollBy by rememberUpdatedState(scrollBy)
    val isScrolling by remember(state) { derivedStateOf { state.autoScrollSpeedPerSec != 0f } }

    // Keyed on a boolean (not the continuous float speed) so tiny finger jitters never restart the loop.
    LaunchedEffect(state, isScrolling) {
        if (!isScrolling) return@LaunchedEffect
        var lastFrameNanos = withFrameNanos { it }
        while (isActive && state.autoScrollSpeedPerSec != 0f) {
            val nowNanos = withFrameNanos { it }
            val dtSec = ((nowNanos - lastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
            lastFrameNanos = nowNanos
            val delta = state.autoScrollSpeedPerSec * dtSec
            if (delta != 0f) {
                currentScrollBy(delta)
                state.lastPointer?.let { pointer -> state.keyAt(pointer)?.let(state.onExtend) }
            }
        }
    }
    return state
}

internal fun Modifier.dragToSelect(state: DragToSelectState): Modifier =
    pointerInput(state) { with(state) { handleGestures() } }

@Stable
internal class DragToSelectState(
    private val haptics: HapticFeedback,
    private val edgePx: Float,
    private val maxSpeedPxPerSec: Float,
) {
    var keyAt: (Offset) -> String? = { null }
    var onStart: (String) -> Unit = {}
    var onExtend: (String) -> Unit = {}
    var autoScrollSpeedPerSec by mutableFloatStateOf(0f)
        private set
    var lastPointer: Offset? = null
        private set

    suspend fun PointerInputScope.handleGestures() {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.isConsumed) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed || change.isConsumed) break
                    if ((change.position - down.position).getDistance() > slop) break
                }
                true
            }
            if (endedEarly != null) return@awaitEachGesture

            val startKey = keyAt(down.position) ?: return@awaitEachGesture
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            onStart(startKey)
            lastPointer = down.position
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                    val y = change.position.y
                    lastPointer = change.position
                    keyAt(change.position)?.let(onExtend)
                    val height = size.height.toFloat()
                    autoScrollSpeedPerSec = when {
                        y < edgePx -> -maxSpeedPxPerSec * ((edgePx - y) / edgePx).coerceIn(0f, 1f)
                        y > height - edgePx -> maxSpeedPxPerSec * ((y - (height - edgePx)) / edgePx).coerceIn(0f, 1f)
                        else -> 0f
                    }
                }
            } finally {
                autoScrollSpeedPerSec = 0f
                lastPointer = null
            }
        }
    }
}

internal fun LazyListState.keyAt(position: Offset): String? {
    val info = layoutInfo
    val y = position.y.toInt() + info.viewportStartOffset
    return info.visibleItemsInfo.firstOrNull { y >= it.offset && y < it.offset + it.size }?.key as? String
}

internal fun LazyGridState.keyAt(position: Offset): String? {
    val info = layoutInfo
    val x = position.x.toInt()
    val y = position.y.toInt() + info.viewportStartOffset
    val inRow = info.visibleItemsInfo.filter { y >= it.offset.y && y < it.offset.y + it.size.height }
    return inRow.firstOrNull { x >= it.offset.x && x < it.offset.x + it.size.width }?.key as? String
        ?: inRow.minByOrNull { abs(it.offset.x + it.size.width / 2f - position.x) }?.key as? String
}
