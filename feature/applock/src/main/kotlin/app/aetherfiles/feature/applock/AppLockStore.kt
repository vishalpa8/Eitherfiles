package app.aetherfiles.feature.applock

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Where counting stopped, on both clocks, so a restarted service goes on from there. */
data class CountedUntil(val wallMs: Long, val elapsedMs: Long, val boot: Int)

/** The chosen apps, their rules and allowances. Use is counted every second, so it's saved in batches. */
@Singleton
class AppLockStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppLockState> = _state.asStateFlow()
    val days = Days()
    private var lastSavedMs = 0L
    private var countedUntil = loadCountedUntil()

    fun now(): Moment = Moment(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount())

    fun setSelected(packageName: String, selected: Boolean): ChangeResult = change { AppLockChanges.select(it, packageName, selected, now(), days) }

    fun setRule(packageName: String, rule: AppRule): ChangeResult = change { AppLockChanges.setRule(it, packageName, rule, now(), days) }

    fun setStrict(strict: Boolean): ChangeResult = change { AppLockChanges.setStrict(it, strict, now()) }

    fun cancel(change: PendingChange) {
        change { AppLockChanges.cancel(it, change) to ChangeResult.APPLIED }
    }

    /** Applies waiting strict-mode changes whose time has come. */
    fun applyDue() {
        val before = _state.value
        if (before.pending.isEmpty()) return
        val after = AppLockChanges.applyDue(before, now(), days)
        if (after != before && _state.compareAndSet(before, after)) save()
    }

    private inline fun change(block: (AppLockState) -> Pair<AppLockState, ChangeResult>): ChangeResult {
        while (true) {
            val before = _state.value
            val (after, result) = block(before)
            if (after == before) return result
            if (_state.compareAndSet(before, after)) {
                save()
                return result
            }
        }
    }

    fun usage(packageName: String, nowMs: Long): AppUsage {
        val s = _state.value
        val stored = s.usageOf(packageName)
        val current = AppLockPolicy.current(stored, nowMs, s.ruleOf(packageName), days)
        // A lock cut short after the clock was turned back, or begun because the daily limit was lowered,
        // is kept that way; otherwise its end would keep sliding along with the clock.
        if (current.lockedUntilMs != stored.lockedUntilMs && nowMs < current.lockedUntilMs) {
            update(packageName, current)
            save()
        }
        return current
    }

    fun recordUse(packageName: String, creditMs: Long, nowMs: Long): AppUsage {
        val s = _state.value
        val before = s.usageOf(packageName)
        val after = AppLockPolicy.use(before, creditMs, nowMs, s.ruleOf(packageName), days)
        update(packageName, after)
        val lockChanged = after.lockedUntilMs != before.lockedUntilMs
        if (lockChanged || nowMs - lastSavedMs >= SAVE_EVERY_MS) save()
        return after
    }

    private fun update(packageName: String, usage: AppUsage) {
        while (true) {
            val before = _state.value
            if (packageName !in before.selected) return
            if (_state.compareAndSet(before, before.copy(usage = before.usage + (packageName to usage)))) return
        }
    }

    fun countedUntil(): CountedUntil = countedUntil

    fun setCountedUntil(wallMs: Long, elapsedMs: Long) {
        countedUntil = CountedUntil(wallMs, elapsedMs, bootCount())
    }

    fun flush() = save()

    @Synchronized
    private fun save() {
        val s = _state.value
        val counted = countedUntil
        prefs.edit {
            clear()
            putStringSet(KEY_SELECTED, s.selected)
            s.selected.forEach { pkg ->
                s.usage[pkg]?.let { putString(KEY_USAGE + pkg, AppLockCodec.encodeUsage(it)) }
                s.rules[pkg]?.let { putString(KEY_RULE + pkg, AppLockCodec.encodeRule(it)) }
            }
            putBoolean(KEY_STRICT, s.strict)
            if (s.pending.isNotEmpty()) putString(KEY_PENDING, AppLockCodec.encodePending(s.pending))
            putLong(KEY_COUNTED_WALL, counted.wallMs)
            putLong(KEY_COUNTED_ELAPSED, counted.elapsedMs)
            putInt(KEY_COUNTED_BOOT, counted.boot)
        }
        lastSavedMs = System.currentTimeMillis()
    }

    private fun load(): AppLockState {
        val selected = prefs.getStringSet(KEY_SELECTED, emptySet()).orEmpty().toSet()
        val usage = selected.mapNotNull { pkg -> AppLockCodec.decodeUsage(prefs.getString(KEY_USAGE + pkg, null))?.let { pkg to it } }.toMap()
        val rules = selected.mapNotNull { pkg -> AppLockCodec.decodeRule(prefs.getString(KEY_RULE + pkg, null))?.let { pkg to it } }.toMap()
        val pending = AppLockCodec.decodePending(prefs.getString(KEY_PENDING, null))
            .filter { it.kind == PendingChange.Kind.STRICT_OFF || it.packageName in selected }
        return AppLockState(selected, usage, rules, prefs.getBoolean(KEY_STRICT, false), pending)
    }

    private fun loadCountedUntil() = CountedUntil(
        prefs.getLong(KEY_COUNTED_WALL, 0L),
        prefs.getLong(KEY_COUNTED_ELAPSED, 0L),
        prefs.getInt(KEY_COUNTED_BOOT, -1),
    )

    private fun bootCount(): Int = runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)

    private companion object {
        const val PREFS = "app_lock"
        const val KEY_SELECTED = "selected"
        const val KEY_USAGE = "usage_"
        const val KEY_RULE = "rule_"
        const val KEY_STRICT = "strict"
        const val KEY_PENDING = "pending"
        const val KEY_COUNTED_WALL = "counted_until"
        const val KEY_COUNTED_ELAPSED = "counted_elapsed"
        const val KEY_COUNTED_BOOT = "counted_boot"
        const val SAVE_EVERY_MS = 15_000L
    }
}
