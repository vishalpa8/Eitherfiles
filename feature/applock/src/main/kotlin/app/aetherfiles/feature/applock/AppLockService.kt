package app.aetherfiles.feature.applock

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Watches which app is on screen while the phone is in use, counts time in the chosen apps, and
 * sends a locked app back to the home screen behind [LockOverlay]. Runs only while at least one app
 * is chosen and both accesses are granted.
 */
@AndroidEntryPoint
class AppLockService : Service() {
    @Inject
    lateinit var store: AppLockStore

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loop: Job? = null
    private lateinit var detector: ForegroundAppDetector
    private lateinit var overlay: LockOverlay
    private var homePackage: String? = null
    private var lastHomeLaunchMs = 0L
    private var notificationText: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        detector = ForegroundAppDetector(this)
        overlay = LockOverlay(this)
        homePackage = packageManager
            .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every start must be followed by startForeground, even one that is about to stop.
        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(watching(store.state.value.selected.size)),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
            )
        }.isSuccess
        running = started
        if (!started || !shouldRun(this, store)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (loop?.isActive != true) loop = scope.launch { watch() }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        store.flush()
        overlay.hide()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun watch() {
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        var lastTick = SystemClock.elapsedRealtime()
        var lastApp: String? = null
        while (scope.isActive) {
            val tick = SystemClock.elapsedRealtime()
            val delta = tick - lastTick
            lastTick = tick
            if (!shouldRun(this, store)) {
                stopSelf()
                return
            }
            val inUse = power?.isInteractive != false && keyguard?.isKeyguardLocked != true
            val now = System.currentTimeMillis()
            val app = if (inUse) withContext(Dispatchers.Default) { detector.foreground(now) } else null
            if (app != lastApp) store.flush()
            val selected = store.state.value.selected

            if (app != null && app in selected) {
                // Time counts from the second check in the app on, so a quick glance isn't rounded up.
                val usage = if (app == lastApp) store.recordUse(app, delta, now) else store.usage(app, now)
                if (AppLockPolicy.isLocked(usage, now)) block(app, usage.lockedUntilMs, now)
                showStatus(getString(R.string.app_lock_left, labelOf(app), AppLockPolicy.describe(AppLockPolicy.remainingUseMs(usage, now))))
            } else {
                if (!inUse || (app != null && app != homePackage && app != overlay.blockedPackage)) overlay.hide()
                showStatus(watching(selected.size))
            }
            overlay.tick(now)
            lastApp = app
            delay(if (inUse) POLL_MS else IDLE_POLL_MS)
        }
    }

    private fun block(packageName: String, lockedUntilMs: Long, nowMs: Long) {
        // The window goes up first: Android lets an app with a visible overlay start the home screen.
        overlay.show(packageName, labelOf(packageName), lockedUntilMs, nowMs)
        if (nowMs - lastHomeLaunchMs < HOME_RELAUNCH_MS) return
        lastHomeLaunchMs = nowMs
        runCatching {
            startActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun labelOf(packageName: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    private fun watching(count: Int): String = resources.getQuantityString(R.plurals.app_lock_watching, count, count)

    private fun showStatus(text: String) {
        if (text == notificationText) return
        notificationText = text
        getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, notification(text))
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, ensureChannel(this))
        .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
        .setContentTitle(getString(R.string.app_lock_title))
        .setContentText(text)
        .setOngoing(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            packageManager.getLaunchIntentForPackage(packageName)?.let {
                PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            },
        )
        .build()

    companion object {
        private const val NOTIFICATION_ID = 7301
        private const val CHANNEL = "app_lock"
        private const val POLL_MS = 500L
        private const val IDLE_POLL_MS = 2_000L
        private const val HOME_RELAUNCH_MS = 1_500L

        @Volatile
        private var running = false

        private fun shouldRun(context: Context, store: AppLockStore): Boolean =
            store.state.value.selected.isNotEmpty() && AppLockPermissions.hasAll(context)

        /** Starts or stops the service to match the chosen apps and granted accesses. */
        fun sync(context: Context, store: AppLockStore) {
            if (shouldRun(context, store)) {
                // Refused when the app isn't allowed to start it from the background; it starts on next open.
                runCatching { ContextCompat.startForegroundService(context, Intent(context, AppLockService::class.java)) }
            } else if (running) {
                // Stopping one that hasn't reached startForeground yet would crash; it stops itself instead.
                context.stopService(Intent(context, AppLockService::class.java))
            }
        }

        private fun ensureChannel(context: Context): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager?.getNotificationChannel(CHANNEL) == null) {
                manager?.createNotificationChannel(
                    NotificationChannel(CHANNEL, context.getString(R.string.app_lock_title), NotificationManager.IMPORTANCE_MIN),
                )
            }
            return CHANNEL
        }
    }
}
