package app.aetherfiles.feature.applock

import android.content.Context
import androidx.core.content.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

data class AppLockState(
    val selected: Set<String> = emptySet(),
    val usage: Map<String, AppUsage> = emptyMap(),
) {
    fun usageOf(packageName: String): AppUsage = usage[packageName] ?: AppUsage()
}

/** The chosen apps and their allowances. Use is counted every half second, so it's saved in batches. */
@Singleton
class AppLockStore @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppLockState> = _state.asStateFlow()
    private var lastSavedMs = 0L

    fun setSelected(packageName: String, selected: Boolean) {
        _state.update { s ->
            if (selected) {
                s.copy(selected = s.selected + packageName)
            } else {
                // A running lock can't be switched off by removing the app; that is the point of it.
                if (AppLockPolicy.isLocked(s.usageOf(packageName), System.currentTimeMillis())) return
                s.copy(selected = s.selected - packageName, usage = s.usage - packageName)
            }
        }
        save()
    }

    fun usage(packageName: String, nowMs: Long): AppUsage {
        val stored = _state.value.usageOf(packageName)
        val current = AppLockPolicy.current(stored, nowMs)
        // A lock cut short after the clock was turned back is kept that way; otherwise its end would
        // keep sliding along with the clock and the lock would never finish.
        if (current.lockedUntilMs < stored.lockedUntilMs && nowMs < current.lockedUntilMs) {
            _state.update { it.copy(usage = it.usage + (packageName to current)) }
            save()
        }
        return current
    }

    fun recordUse(packageName: String, deltaMs: Long, nowMs: Long): AppUsage {
        val before = _state.value.usageOf(packageName)
        val after = AppLockPolicy.use(before, deltaMs, nowMs)
        _state.update { it.copy(usage = it.usage + (packageName to after)) }
        val lockChanged = after.lockedUntilMs != before.lockedUntilMs
        if (lockChanged || nowMs - lastSavedMs >= SAVE_EVERY_MS) save()
        return after
    }

    fun flush() = save()

    private fun save() {
        val s = _state.value
        prefs.edit {
            clear()
            putStringSet(KEY_SELECTED, s.selected)
            s.usage.forEach { (pkg, u) ->
                if (pkg in s.selected) putString(KEY_USAGE + pkg, "${u.usedMs},${u.lockedUntilMs},${u.lastUsedMs}")
            }
        }
        lastSavedMs = System.currentTimeMillis()
    }

    private fun load(): AppLockState {
        val selected = prefs.getStringSet(KEY_SELECTED, emptySet()).orEmpty().toSet()
        val usage = selected.mapNotNull { pkg ->
            val parts = prefs.getString(KEY_USAGE + pkg, null)?.split(',')?.mapNotNull(String::toLongOrNull)
            if (parts?.size == 3) pkg to AppUsage(parts[0], parts[1], parts[2]) else null
        }.toMap()
        return AppLockState(selected, usage)
    }

    private companion object {
        const val PREFS = "app_lock"
        const val KEY_SELECTED = "selected"
        const val KEY_USAGE = "usage_"
        const val SAVE_EVERY_MS = 15_000L
    }
}
