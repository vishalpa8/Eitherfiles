package app.aetherfiles.feature.applock

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * A dead man's switch. While App Lock has apps to watch an exact alarm is always set, and the running service keeps
 * pushing it back, so it only ever fires when the service was killed; then it starts the service again. Exact, because
 * that is what lets Android start the service from the background. A force-stop cancels it, as it does everything
 * else: nothing can wake the app after that until it is opened.
 */
internal object AppLockWatchdog {
    const val ACTION = "app.aetherfiles.feature.applock.WATCHDOG"

    /** While the screen is on: how soon after the service dies it comes back. The service pushes the alarm back every [BEAT_MS]. */
    const val AWAKE_MS = 60_000L
    const val BEAT_MS = 20_000L

    /** While the screen is off. */
    const val ASLEEP_MS = 15 * 60_000L

    fun schedule(context: Context, delayMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val at = nowMs + delayMs
        val pending = pending(context)
        runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }
        }.onFailure { runCatching { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending) } }
    }

    fun cancel(context: Context) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(pending(context)) }
    }

    private fun pending(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, AppLockRestartReceiver::class.java).setAction(ACTION),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
