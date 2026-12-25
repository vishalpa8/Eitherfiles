package app.aetherfiles.feature.browser

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.abs

/**
 * Long-press an item, then keep the finger down and slide across others to select them all.
 * Dragging near the top or bottom edge scrolls the list. Events are observed on the Initial pass
 * so that, once a long press starts a selection, the item's own click and the list scroll are suppressed.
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
            maxSpeedPx = with(density) { 20.dp.toPx() },
        )
    }
    SideEffect {
        state.keyAt = keyAt
        state.onStart = onStart
        state.onExtend = onExtend
    }
    val currentScrollBy by rememberUpdatedState(scrollBy)

    LaunchedEffect(state, state.autoScrollSpeed) {
        val speed = state.autoScrollSpeed
        if (speed == 0f) return@LaunchedEffect
        while (isActive) {
            currentScrollBy(speed)
            state.lastPointer?.let { pointer -> state.keyAt(pointer)?.let(state.onExtend) }
            delay(16)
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
    private val maxSpeedPx: Float,
) {
    var keyAt: (Offset) -> String? = { null }
    var onStart: (String) -> Unit = {}
    var onExtend: (String) -> Unit = {}
    var autoScrollSpeed by mutableFloatStateOf(0f)
        private set
    var lastPointer: Offset? = null
        private set

    suspend fun PointerInputScope.handleGestures() {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val slop = viewConfiguration.touchSlop
            val endedEarly = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id }
                    if (change == null || !change.pressed) break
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
                    autoScrollSpeed = when {
                        y < edgePx -> -maxSpeedPx * ((edgePx - y) / edgePx).coerceIn(0f, 1f)
                        y > height - edgePx -> maxSpeedPx * ((y - (height - edgePx)) / edgePx).coerceIn(0f, 1f)
                        else -> 0f
                    }
                }
            } finally {
                autoScrollSpeed = 0f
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
    val y = position.y.toInt() + info.viewportStartOffset
    return info.visibleItemsInfo
        .filter { y >= it.offset.y && y < it.offset.y + it.size.height }
        .minByOrNull { abs(it.offset.x + it.size.width / 2f - position.x) }
        ?.key as? String
}
