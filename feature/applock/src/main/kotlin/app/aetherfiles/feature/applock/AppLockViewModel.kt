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
    val rule: AppRule = AppRule(),
    val todayMs: Long = 0L,
    /** In the middle of a round: its limits and its switch stay as they are until the round ends. */
    val roundRunning: Boolean = false,
    /** Used today against a daily limit, which can only be lowered until midnight. */
    val dailyRunning: Boolean = false,
)

/** A strict-mode change still waiting, with what it does and when. */
data class WaitingRow(val change: PendingChange, val title: String, val detail: String)

data class AppLockUiState(
    val loading: Boolean = true,
    val hasUsageAccess: Boolean = true,
    val canDrawOverlays: Boolean = true,
    val query: String = "",
    val chosen: List<AppLockRow> = emptyList(),
    val others: List<AppLockRow> = emptyList(),
    val todayMs: Long = 0L,
    val strict: Boolean = false,
    val strictOffIn: String? = null,
    val waiting: List<WaitingRow> = emptyList(),
    val editing: AppLockRow? = null,
    val message: String? = null,
)

@HiltViewModel
class AppLockViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: AppLockStore,
) : ViewModel() {
    private data class Local(val query: String = "", val editing: String? = null, val message: String? = null)

    private val apps = MutableStateFlow<List<InstalledApp>?>(null)
    private val access = MutableStateFlow(true to true)
    private val local = MutableStateFlow(Local())
    private val clock = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(CLOCK_MS)
        }
    }

    val state: StateFlow<AppLockUiState> = combine(apps, store.state, access, local, clock) { apps, lock, access, local, now ->
        val ready = access.first && access.second
        val rows = apps.orEmpty().map { app -> AppLockRows.row(app, lock, now, ready, store.days) }
        val (chosen, others) = rows.partition { it.selected }
        val labels = rows.associate { it.app.packageName to it.app.label }
        val moment = store.now()
        AppLockUiState(
            loading = apps == null,
            hasUsageAccess = access.first,
            canDrawOverlays = access.second,
            query = local.query,
            chosen = chosen,
            others = others.filter { local.query.isBlank() || it.app.label.contains(local.query.trim(), ignoreCase = true) },
            todayMs = chosen.sumOf { it.todayMs },
            strict = lock.strict,
            strictOffIn = lock.strictOffPending?.let { AppLockPolicy.describe(it.remainingMs(moment)) },
            waiting = lock.pending.map { AppLockRows.describe(it, labels, moment) },
            editing = chosen.firstOrNull { it.app.packageName == local.editing },
            message = local.message,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppLockUiState())

    private val icons = HashMap<String, ImageBitmap?>()
    private var loadJob: Job? = null

    /** Called whenever the tab comes back into view, e.g. after granting an access in Settings. */
    fun refresh() {
        access.value = AppLockPermissions.hasUsageAccess(context) to AppLockPermissions.canDrawOverlays(context)
        store.applyDue()
        AppLockService.sync(context, store)
        // Apps installed or removed in the meantime.
        if (loadJob?.isActive != true) loadJob = viewModelScope.launch { apps.value = withContext(Dispatchers.IO) { loadApps() } }
    }

    fun setQuery(value: String) = local.update { it.copy(query = value) }

    fun toggle(packageName: String, selected: Boolean) {
        val result = store.setSelected(packageName, selected)
        say(
            when (result) {
                ChangeResult.WAITING -> "Strict mode: ${labelOf(packageName)} stays limited for 1 more hour, unless you cancel"
                ChangeResult.QUEUED -> null
                ChangeResult.REFUSED -> AppLockRows.removalBlocked(labelOf(packageName), packageName, store.state.value, System.currentTimeMillis(), store.days)
                    ?: "${labelOf(packageName)} can't stop being limited right now"
                ChangeResult.APPLIED -> null
            },
        )
        AppLockService.sync(context, store)
    }

    fun edit(packageName: String?) = local.update { it.copy(editing = packageName) }

    /** Opens an app's limits; changes made in the middle of a round wait for it to end. */
    fun openLimits(packageName: String) = edit(packageName)

    fun saveRule(packageName: String, rule: AppRule) {
        val result = store.setRule(packageName, rule)
        local.update { it.copy(editing = null) }
        say(
            when (result) {
                ChangeResult.WAITING -> "Strict mode: the looser limits for ${labelOf(packageName)} start in 1 hour"
                ChangeResult.QUEUED -> AppLockRows.limitsStart(labelOf(packageName), packageName, store.state.value, System.currentTimeMillis(), store.days)
                ChangeResult.REFUSED -> "Those limits can't be used"
                ChangeResult.APPLIED -> null
            },
        )
    }

    fun setStrict(strict: Boolean) {
        if (store.setStrict(strict) == ChangeResult.WAITING) say("Strict mode turns off in 1 hour, unless you cancel")
    }

    fun cancel(change: PendingChange) = store.cancel(change)

    fun messageShown() = local.update { it.copy(message = null) }

    private fun say(message: String?) {
        if (message != null) local.update { it.copy(message = message) }
    }

    private fun labelOf(packageName: String): String =
        apps.value?.firstOrNull { it.packageName == packageName }?.label ?: packageName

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

/** What each row and waiting change says; plain functions of the state, so they can be tested. */
internal object AppLockRows {
    fun row(app: InstalledApp, lock: AppLockState, now: Long, ready: Boolean, days: Days): AppLockRow {
        val selected = app.packageName in lock.selected
        val rule = lock.ruleOf(app.packageName)
        val usage = AppLockPolicy.current(lock.usageOf(app.packageName), now, rule, days)
        val locked = selected && now < usage.lockedUntilMs
        val today = AppLockPolicy.todayMs(usage, now, days)
        val status = when {
            !selected -> null
            locked && usage.dailyLock -> "Today's limit reached · opens in ${AppLockPolicy.describe(usage.lockedUntilMs - now)}"
            locked -> "Locked · opens in ${AppLockPolicy.describe(usage.lockedUntilMs - now)}"
            !ready -> "Not active yet: finish the setup above"
            else -> "${AppLockPolicy.describe(AppLockPolicy.remainingUseMs(usage, now, rule, days))} of use left · " +
                "${AppLockPolicy.describe(today)} today"
        }
        return AppLockRow(
            app = app,
            selected = selected,
            locked = locked,
            status = status?.let { "$it\n${summary(rule)}" },
            rule = rule,
            todayMs = if (selected) today else 0L,
            roundRunning = selected && AppLockPolicy.roundRunning(usage, now, rule, days),
            dailyRunning = selected && AppLockPolicy.dailyRunning(usage, now, rule, days),
        )
    }

    /** Says when limits saved in the middle of a round start, e.g. "New limits for Instagram start when the round ends: ...". */
    fun limitsStart(label: String, packageName: String, lock: AppLockState, now: Long, days: Days): String {
        val end = roundBlock(label, packageName, lock, now, days)?.second ?: "after midnight"
        return "Saved. The new limits for $label start $end"
    }

    /** Why an app's limits can't change yet, or null when they can. */
    fun limitsBlocked(label: String, packageName: String, lock: AppLockState, now: Long, days: Days): String? =
        roundBlock(label, packageName, lock, now, days)?.let { (why, end) -> "$why. Its limits can change $end" }

    /** Why an app can't be taken off the list yet, or null when it can. */
    fun removalBlocked(label: String, packageName: String, lock: AppLockState, now: Long, days: Days): String? {
        roundBlock(label, packageName, lock, now, days)?.let { (why, end) -> return "$why. It can be removed $end" }
        if (packageName !in lock.selected || !AppLockPolicy.dailyRunning(lock.usageOf(packageName), now, lock.ruleOf(packageName), days)) return null
        return "$label was used today against its daily limit, so it stays limited until midnight"
    }

    /** What holds the round in place and when it ends, e.g. "Instagram is locked" to "when it opens in 1 h". */
    private fun roundBlock(label: String, packageName: String, lock: AppLockState, now: Long, days: Days): Pair<String, String>? {
        if (packageName !in lock.selected) return null
        val rule = lock.ruleOf(packageName)
        val usage = AppLockPolicy.current(lock.usageOf(packageName), now, rule, days)
        val opensIn = "when it opens in ${AppLockPolicy.describe(usage.lockedUntilMs - now)}"
        return when {
            now < usage.lockedUntilMs && usage.dailyLock -> "$label reached today's limit" to opensIn
            now < usage.lockedUntilMs -> "$label is locked" to opensIn
            usage.usedMs > 0L -> {
                val left = AppLockPolicy.describe(AppLockPolicy.remainingUseMs(usage, now, rule, days))
                val pause = AppLockPolicy.describe((rule.lockMs - (now - usage.lastUsedMs)).coerceAtLeast(0L))
                "$label is in the middle of a round" to "when the round ends: after $left more use and the lock, or after $pause without using it"
            }
            else -> null
        }
    }

    /** "20 min, then locked 2 h · 1 h a day". */
    fun summary(rule: AppRule): String {
        val session = "${AppLockPolicy.describe(rule.useLimitMs)}, then locked ${AppLockPolicy.describe(rule.lockMs)}"
        return if (rule.dailyLimitMs > 0L) "$session · ${AppLockPolicy.describe(rule.dailyLimitMs)} a day" else session
    }

    fun describe(change: PendingChange, labels: Map<String, String>, now: Moment): WaitingRow {
        val label = labels[change.packageName] ?: change.packageName
        val action = when (change.kind) {
            PendingChange.Kind.REMOVE_APP -> "Stop limiting $label"
            PendingChange.Kind.LOOSEN_RULE, PendingChange.Kind.AFTER_ROUND -> "New limits for $label"
            PendingChange.Kind.STRICT_OFF -> "Turn off strict mode"
        }
        val left = change.remainingMs(now)
        val whenText = when {
            left > 0L -> "In ${AppLockPolicy.describe(left)}"
            change.kind == PendingChange.Kind.AFTER_ROUND -> "When this round ends"
            change.kind != PendingChange.Kind.STRICT_OFF -> "When its lock ends"
            else -> "Now"
        }
        val detail = change.rule?.takeIf { change.kind != PendingChange.Kind.REMOVE_APP && change.kind != PendingChange.Kind.STRICT_OFF }?.let { " · ${summary(it)}" }.orEmpty()
        return WaitingRow(change, action, whenText + detail)
    }
}
