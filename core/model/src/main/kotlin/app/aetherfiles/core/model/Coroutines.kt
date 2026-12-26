package app.aetherfiles.core.model

import kotlinx.coroutines.CancellationException

/**
 * Runs [block] like [runCatching], except [CancellationException] is always rethrown so structured
 * coroutine cancellation is never swallowed into `Result.failure`.
 */
inline fun <T> runSuspendCatching(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }
