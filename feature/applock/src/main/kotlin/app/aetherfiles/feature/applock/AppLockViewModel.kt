package app.aetherfiles.feature.applock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

data class InstalledApp(val packageName: String, val label: String, val icon: ImageBitmap?)

data class AppLockRow(
    val app: InstalledApp,
    val selected: Boolean,
    val locked: Boolean,
    val status: String?,
)

data class AppLockUiState(
    val loading: Boolean = true,
    val hasUsageAccess: Boolean = true,
    val canDrawOverlays: Boolean = true,
    val query: String = "",
    val chosen: List<AppLockRow> = emptyList(),
    val others: List<AppLockRow> = emptyList(),
)

@HiltViewModel
class AppLockViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AppLockStore,
) : ViewModel() {
    private val apps = MutableStateFlow<List<InstalledApp>?>(null)
    private val access = MutableStateFlow(true to true)
    private val query = MutableStateFlow("")
    private val clock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(CLOCK_MS)
        }
    }

    val state: StateFlow<AppLockUiState> = combine(apps, store.state, access, query, clock) { apps, lock, access, query, now ->
        val ready = access.first && access.second
        val rows = apps.orEmpty().map { app -> row(app, lock, now, ready) }
        val (chosen, others) = rows.partition { it.selected }
        AppLockUiState(
            loading = apps == null,
            hasUsageAccess = access.first,
            canDrawOverlays = access.second,
            query = query,
            chosen = chosen,
            others = others.filter { query.isBlank() || it.app.label.contains(query.trim(), ignoreCase = true) },
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppLockUiState())

    private val icons = HashMap<String, ImageBitmap?>()
    private var loadJob: Job? = null

    /** Called whenever the tab comes back into view, e.g. after granting an access in Settings. */
    fun refresh() {
        access.value = AppLockPermissions.hasUsageAccess(context) to AppLockPermissions.canDrawOverlays(context)
        AppLockService.sync(context, store)
        // Apps installed or removed in the meantime.
        if (loadJob?.isActive != true) loadJob = viewModelScope.launch { apps.value = withContext(Dispatchers.IO) { loadApps() } }
    }

    fun setQuery(value: String) = query.update { value }

    fun toggle(packageName: String, selected: Boolean) {
        store.setSelected(packageName, selected)
        AppLockService.sync(context, store)
    }

    private fun row(app: InstalledApp, lock: AppLockState, now: Long, ready: Boolean): AppLockRow {
        val selected = app.packageName in lock.selected
        val usage = AppLockPolicy.current(lock.usageOf(app.packageName), now)
        val locked = selected && now < usage.lockedUntilMs
        val status = when {
            !selected -> null
            locked -> "Locked · opens in ${AppLockPolicy.describe(usage.lockedUntilMs - now)}"
            !ready -> "Not active yet: finish the setup above"
            else -> "${AppLockPolicy.describe(AppLockPolicy.remainingUseMs(usage, now))} of use left"
        }
        return AppLockRow(app, selected, locked, status)
    }

    private fun loadApps(): List<InstalledApp> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val iconPx = (ICON_DP * context.resources.displayMetrics.density).toInt()
        val essential = essentialPackages(context)
        return pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .asSequence()
            .map { it.activityInfo.applicationInfo }
            .filter { it.packageName !in essential }
            .distinctBy { it.packageName }
            .map { info ->
                val icon = synchronized(icons) { icons[info.packageName] }
                    ?: runCatching { pm.getApplicationIcon(info).toBitmap(iconPx, iconPx).asImageBitmap() }.getOrNull()
                        .also { synchronized(icons) { icons[info.packageName] = it } }
                InstalledApp(packageName = info.packageName, label = pm.getApplicationLabel(info).toString(), icon = icon)
            }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
            .toList()
    }

    private companion object {
        const val CLOCK_MS = 20_000L
        const val ICON_DP = 40
    }
}
