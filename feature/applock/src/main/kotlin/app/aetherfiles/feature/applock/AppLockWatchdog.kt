package app.aetherfiles.feature.applock

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * A quiet alarm, every [INTERVAL_MS] while App Lock has apps to watch, that starts the service again if the phone
 * killed it. It is an exact alarm because that is what lets Android start the service from the background; it
 * fires a few times an hour and does nothing when the service is already running. A force-stop cancels it, as it
 * does everything else: nothing can wake the app after that until it is opened.
 */
internal object AppLockWatchdog {
    const val ACTION = "app.aetherfiles.feature.applock.WATCHDOG"
    const val INTERVAL_MS = 15 * 60_000L

    fun schedule(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val at = nowMs + INTERVAL_MS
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
