package app.aetherfiles.feature.transfers

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aetherfiles.core.designsystem.components.AetherOperationProgressCard
import app.aetherfiles.core.model.FileFormatters
import app.aetherfiles.core.operations.RecycleBinManager
import app.aetherfiles.core.operations.RecycleProgress
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class RecycleProgressViewModel @Inject constructor(
    recycleBinManager: RecycleBinManager,
) : ViewModel() {
    val progress: StateFlow<Map<String, RecycleProgress>> = recycleBinManager.progress
}

/**
 * Bottom progress card for Recycle Bin work that takes noticeable time (large folders moving in,
 * restores, permanent deletes). Quick jobs finish before it appears.
 */
@Composable
fun RecycleProgressOverlay(
    modifier: Modifier = Modifier,
    viewModel: RecycleProgressViewModel = hiltViewModel(),
) {
    val jobs by viewModel.progress.collectAsStateWithLifecycle()
    val active = jobs.isNotEmpty()
    var shown by remember { mutableStateOf(false) }
    // Plain holder so the card keeps its last content while it slides out.
    val lastJobs = remember { arrayOf<List<RecycleProgress>>(emptyList()) }
    if (active) lastJobs[0] = jobs.values.toList()

    LaunchedEffect(active) {
        if (active) {
            delay(SHOW_AFTER_MS)
            shown = true
        } else {
            shown = false
        }
    }

    AnimatedVisibility(
        visible = shown && active,
        modifier = modifier,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
    ) {
        val summary = summarize(lastJobs[0])
        AetherOperationProgressCard(
            title = summary.title,
            detail = summary.detail,
            fraction = summary.fraction,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private data class ProgressSummary(val title: String, val detail: String, val fraction: Float?)

private fun summarize(jobs: List<RecycleProgress>): ProgressSummary {
    if (jobs.isEmpty()) return ProgressSummary("", "", null)
    val title = if (jobs.size == 1) jobs.first().title else "${jobs.size} Recycle Bin tasks running"
    val determinateJobs = jobs.filter { it.fraction != null }
    if (determinateJobs.isEmpty()) return ProgressSummary(title, "Preparing…", null)
    val totalBytes = determinateJobs.sumOf { it.totalBytes }
    val doneBytes = determinateJobs.sumOf { it.completedBytes.coerceAtMost(it.totalBytes) }
    val totalItems = determinateJobs.sumOf { it.totalItems }
    val doneItems = determinateJobs.sumOf { it.completedItems.coerceAtMost(it.totalItems) }
    return when {
        totalBytes > 0L -> {
            val fraction = (doneBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f)
            ProgressSummary(
                title = title,
                detail = "${FileFormatters.formatBytes(doneBytes)} of ${FileFormatters.formatBytes(totalBytes)} · ${(fraction * 100).toInt()}%",
                fraction = fraction,
            )
        }
        totalItems > 0 -> {
            val fraction = (doneItems.toFloat() / totalItems).coerceIn(0f, 1f)
            ProgressSummary(title, "$doneItems of $totalItems files · ${(fraction * 100).toInt()}%", fraction)
        }
        else -> ProgressSummary(title, "Working…", null)
    }
}

private const val SHOW_AFTER_MS = 300L
