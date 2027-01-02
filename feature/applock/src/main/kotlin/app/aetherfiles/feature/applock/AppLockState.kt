package app.aetherfiles.feature.applock

/** A moment on both clocks: the wall clock can be changed by the user, the time since boot can't. */
data class Moment(val wallMs: Long, val elapsedMs: Long, val boot: Int)

/** A loosening asked for in strict mode; it takes effect once [AppLockChanges.STRICT_DELAY_MS] have passed. */
data class PendingChange(
    val kind: Kind,
    val packageName: String = "",
    val rule: AppRule? = null,
    val requestedAtMs: Long,
    val requestedElapsedMs: Long,
    val boot: Int,
) {
    /** [AFTER_ROUND] is new limits asked for during a round: no delay of their own, they start once the round is over. */
    enum class Kind { REMOVE_APP, LOOSEN_RULE, AFTER_ROUND, STRICT_OFF }

    /** Time left before it takes effect, measured on the clock that can't be changed whenever possible. */
    fun remainingMs(now: Moment): Long {
        if (kind == Kind.AFTER_ROUND) return 0L
        val left = if (boot >= 0 && boot == now.boot) {
            requestedElapsedMs + AppLockChanges.STRICT_DELAY_MS - now.elapsedMs
        } else {
            // The phone restarted, so the time since boot started over; only the wall clock is left.
            requestedAtMs + AppLockChanges.STRICT_DELAY_MS - now.wallMs
        }
        return left.coerceIn(0L, AppLockChanges.STRICT_DELAY_MS)
    }

    fun isDue(now: Moment): Boolean = remainingMs(now) == 0L
}

data class AppLockState(
    val selected: Set<String> = emptySet(),
    val usage: Map<String, AppUsage> = emptyMap(),
    val rules: Map<String, AppRule> = emptyMap(),
    val strict: Boolean = false,
    val pending: List<PendingChange> = emptyList(),
) {
    fun usageOf(packageName: String): AppUsage = usage[packageName] ?: AppUsage()
    fun ruleOf(packageName: String): AppRule = rules[packageName] ?: AppRule()
    fun pendingFor(packageName: String): PendingChange? = pending.firstOrNull { it.packageName == packageName }
    val strictOffPending: PendingChange? get() = pending.firstOrNull { it.kind == PendingChange.Kind.STRICT_OFF }
}

enum class ChangeResult {
    APPLIED,

    /** Strict mode is on: it takes effect after the delay, unless cancelled. */
    WAITING,

    /** The limits were asked for in the middle of a round or for a daily limit in use: they are kept and start once it ends. */
    QUEUED,

    /** Removing an app in the middle of a round or a daily limit in use, or limits that aren't among those offered. */
    REFUSED,
}

/** Every change to the chosen apps, as plain functions of the state so each rule can be tested alone. */
object AppLockChanges {
    const val STRICT_DELAY_MS = 60 * 60_000L
    private val RULE_KINDS = setOf(PendingChange.Kind.LOOSEN_RULE, PendingChange.Kind.AFTER_ROUND)

    fun select(s: AppLockState, packageName: String, selected: Boolean, now: Moment, days: Days): Pair<AppLockState, ChangeResult> {
        if (selected) {
            val cleared = s.pending.filterNot { it.kind == PendingChange.Kind.REMOVE_APP && it.packageName == packageName }
            return s.copy(selected = s.selected + packageName, pending = cleared) to ChangeResult.APPLIED
        }
        if (packageName !in s.selected) return s to ChangeResult.APPLIED
        // Removing and adding the app again would start its count over, so it stays until the round and the day's count end.
        if (removalBlocked(s, packageName, now, days)) return s to ChangeResult.REFUSED
        if (s.strict) {
            val change = PendingChange(PendingChange.Kind.REMOVE_APP, packageName, null, now.wallMs, now.elapsedMs, now.boot)
            return s.copy(pending = s.pending.filterNot { it.packageName == packageName } + change) to ChangeResult.WAITING
        }
        return removed(s, packageName) to ChangeResult.APPLIED
    }

    fun setRule(s: AppLockState, packageName: String, rule: AppRule, now: Moment, days: Days): Pair<AppLockState, ChangeResult> {
        if (!rule.isValid() || packageName !in s.selected) return s to ChangeResult.REFUSED
        val before = s.ruleOf(packageName)
        val others = s.pending.filterNot { it.kind in RULE_KINDS && it.packageName == packageName }
        // Asking for what it already has takes back a change that was waiting.
        if (rule == before) return s.copy(pending = others) to ChangeResult.APPLIED
        if (ruleBlocked(s, packageName, rule, now, days)) {
            // A looser rule in strict mode also waits its hour; otherwise the new limits just wait for the round to end.
            val looser = s.strict && rule.isLooserThan(before)
            val kind = if (looser) PendingChange.Kind.LOOSEN_RULE else PendingChange.Kind.AFTER_ROUND
            val change = PendingChange(kind, packageName, rule, now.wallMs, now.elapsedMs, now.boot)
            return s.copy(pending = others + change) to (if (looser) ChangeResult.WAITING else ChangeResult.QUEUED)
        }
        if (s.strict && rule.isLooserThan(s.ruleOf(packageName))) {
            val change = PendingChange(PendingChange.Kind.LOOSEN_RULE, packageName, rule, now.wallMs, now.elapsedMs, now.boot)
            return s.copy(pending = others + change) to ChangeResult.WAITING
        }
        return s.copy(rules = s.rules + (packageName to rule), pending = others) to ChangeResult.APPLIED
    }

    fun setStrict(s: AppLockState, strict: Boolean, now: Moment): Pair<AppLockState, ChangeResult> {
        val others = s.pending.filterNot { it.kind == PendingChange.Kind.STRICT_OFF }
        return when {
            strict -> s.copy(strict = true, pending = others) to ChangeResult.APPLIED
            !s.strict -> s to ChangeResult.APPLIED
            else -> {
                val change = PendingChange(PendingChange.Kind.STRICT_OFF, "", null, now.wallMs, now.elapsedMs, now.boot)
                s.copy(pending = others + change) to ChangeResult.WAITING
            }
        }
    }

    fun cancel(s: AppLockState, change: PendingChange): AppLockState = s.copy(pending = s.pending - change)

    /** Applies every waiting change whose time has come; changes to an app in the middle of a round wait for it to end. */
    fun applyDue(s: AppLockState, now: Moment, days: Days): AppLockState {
        if (s.pending.none { it.isDue(now) }) return s
        var next = s
        for (change in s.pending) {
            if (!change.isDue(now)) continue
            next = when (change.kind) {
                PendingChange.Kind.REMOVE_APP -> {
                    val pkg = change.packageName
                    if (removalBlocked(next, pkg, now, days)) continue
                    removed(next, pkg)
                }
                PendingChange.Kind.LOOSEN_RULE -> {
                    val pkg = change.packageName
                    val rule = change.rule
                    if (pkg in next.selected && rule != null && ruleBlocked(next, pkg, rule, now, days)) continue
                    val withRule = if (rule != null && change.packageName in next.selected) next.rules + (change.packageName to rule) else next.rules
                    next.copy(rules = withRule, pending = next.pending - change)
                }
                PendingChange.Kind.AFTER_ROUND -> {
                    val pkg = change.packageName
                    val rule = change.rule
                    if (pkg in next.selected && rule != null && ruleBlocked(next, pkg, rule, now, days)) continue
                    val withRule = if (rule != null && pkg in next.selected) next.rules + (pkg to rule) else next.rules
                    next.copy(rules = withRule, pending = next.pending - change)
                }
                PendingChange.Kind.STRICT_OFF -> next.copy(strict = false, pending = next.pending - change)
            }
        }
        return next
    }

    private fun removalBlocked(s: AppLockState, packageName: String, now: Moment, days: Days): Boolean {
        val usage = s.usageOf(packageName)
        val rule = s.ruleOf(packageName)
        return AppLockPolicy.roundRunning(usage, now.wallMs, rule, days) || AppLockPolicy.dailyRunning(usage, now.wallMs, rule, days)
    }

    /** Limits can't change in the middle of a round, and a daily limit already being used can't go up; a change then waits. */
    private fun ruleBlocked(s: AppLockState, packageName: String, rule: AppRule, now: Moment, days: Days): Boolean {
        val usage = s.usageOf(packageName)
        val before = s.ruleOf(packageName)
        return AppLockPolicy.roundRunning(usage, now.wallMs, before, days) ||
            (AppLockPolicy.dailyRunning(usage, now.wallMs, before, days) && rule.raisesDailyLimit(before))
    }

    private fun removed(s: AppLockState, packageName: String) = s.copy(
        selected = s.selected - packageName,
        usage = s.usage - packageName,
        rules = s.rules - packageName,
        pending = s.pending.filterNot { it.packageName == packageName },
    )
}

/** The saved form of the state; every field is a plain number list, and older shorter forms still load. */
internal object AppLockCodec {
    fun encodeUsage(u: AppUsage): String =
        "${u.usedMs},${u.lockedUntilMs},${u.lastUsedMs},${u.todayMs},${u.day},${if (u.dailyLock) 1 else 0}"

    fun decodeUsage(text: String?): AppUsage? {
        val parts = text?.split(',')?.map { it.toLongOrNull() ?: return null } ?: return null
        return when (parts.size) {
            3 -> AppUsage(parts[0], parts[1], parts[2])
            6 -> AppUsage(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5] == 1L)
            else -> null
        }
    }

    fun encodeRule(r: AppRule): String = "${r.useLimitMs},${r.lockMs},${r.dailyLimitMs}"

    fun decodeRule(text: String?): AppRule? {
        val parts = text?.split(',')?.map { it.toLongOrNull() ?: return null } ?: return null
        if (parts.size != 3) return null
        return AppRule(parts[0], parts[1], parts[2]).takeIf { it.isValid() }
    }

    fun encodePending(changes: List<PendingChange>): String = changes.joinToString("\n") { c ->
        val rule = c.rule?.let(::encodeRule)?.replace(',', ';').orEmpty()
        listOf(c.kind.name, c.packageName, rule, c.requestedAtMs, c.requestedElapsedMs, c.boot).joinToString("|")
    }

    fun decodePending(text: String?): List<PendingChange> = text.orEmpty().lineSequence().mapNotNull { line ->
        val parts = line.split('|')
        if (parts.size != 6) return@mapNotNull null
        val kind = PendingChange.Kind.entries.firstOrNull { it.name == parts[0] } ?: return@mapNotNull null
        val rule = parts[2].takeIf { it.isNotEmpty() }?.let { decodeRule(it.replace(';', ',')) ?: return@mapNotNull null }
        if ((kind == PendingChange.Kind.LOOSEN_RULE || kind == PendingChange.Kind.AFTER_ROUND) && rule == null) return@mapNotNull null
        if (kind != PendingChange.Kind.STRICT_OFF && parts[1].isEmpty()) return@mapNotNull null
        PendingChange(
            kind = kind,
            packageName = parts[1],
            rule = rule,
            requestedAtMs = parts[3].toLongOrNull() ?: return@mapNotNull null,
            requestedElapsedMs = parts[4].toLongOrNull() ?: return@mapNotNull null,
            boot = parts[5].toIntOrNull() ?: return@mapNotNull null,
        )
    }.toList()
}
