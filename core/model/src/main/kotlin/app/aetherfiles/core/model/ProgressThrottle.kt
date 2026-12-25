package app.aetherfiles.core.model

/**
 * Rate-limits progress callbacks: the first call always passes, later calls pass at most once per
 * [intervalMs] unless forced. Not thread-safe; use one instance per producer.
 */
class ProgressThrottle(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var lastEmitMs = 0L
    private var emitted = false

    fun shouldEmit(force: Boolean = false): Boolean {
        val now = clockMs()
        if (!force && emitted && now - lastEmitMs < intervalMs) return false
        lastEmitMs = now
        emitted = true
        return true
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 150L
    }
}
