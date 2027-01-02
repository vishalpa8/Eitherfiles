package app.aetherfiles.feature.applock

import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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
    private var essential = emptySet<String>()
    private var lastHomeLaunchMs = 0L
    private val lastExpandMs = HashMap<String, Long>()
    private val labels = HashMap<String, String>()
    private val screenChanged = Channel<Unit>(Channel.CONFLATED)
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            screenChanged.trySend(Unit)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        detector = ForegroundAppDetector(this)
        overlay = LockOverlay(this)
        homePackage = packageManager
            .resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        essential = essentialPackages(this)
        val screenEvents = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(this, screenReceiver, screenEvents, ContextCompat.RECEIVER_NOT_EXPORTED)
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
            // Restarted by Android, or after the phone restarted, with an access gone in the meantime.
            if (started) warnIfAccessLost()
            AppLockWatchdog.cancel(this)
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java)?.cancel(ALERT_ID)
        AppLockWatchdog.schedule(this, AppLockWatchdog.AWAKE_MS)
        if (loop?.isActive != true) loop = scope.launch { watch() }
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        runCatching { unregisterReceiver(screenReceiver) }
        store.flush()
        overlay.hide()
        scope.cancel()
        super.onDestroy()
    }

    private suspend fun watch() {
        val power = getSystemService(PowerManager::class.java)
        val keyguard = getSystemService(KeyguardManager::class.java)
        val saved = store.countedUntil()
        detector.resumeFrom(saved.wallMs, System.currentTimeMillis())
        // Time since counting stopped is counted from the log, but never more than really passed. After a
        // restart of the phone that can't be told from the time since boot, so the log alone decides.
        lastReadElapsed = saved.elapsedMs.takeIf { saved.boot >= 0 && saved.boot == store.now().boot && it <= SystemClock.elapsedRealtime() }
        var wasInUse = true
        var lastApp: String? = null
        var lastBeatMs = 0L
        while (scope.isActive) {
            if (!shouldRun(this, store)) {
                warnIfAccessLost()
                AppLockWatchdog.cancel(this)
                stopSelf()
                return
            }
            store.applyDue()
            val inUse = power?.isInteractive != false && keyguard?.isKeyguardLocked != true
            if (!inUse) {
                // What was used up to now is counted before the phone goes to sleep.
                if (wasInUse) {
                    count(System.currentTimeMillis())
                    // Asleep there is less to protect and waking the phone every minute would cost battery.
                    AppLockWatchdog.schedule(this, AppLockWatchdog.ASLEEP_MS)
                }
                wasInUse = false
                lastBeatMs = 0L
                overlay.hide()
                store.flush()
                lastApp = null
                // Nothing to watch until the phone is unlocked again. The screen broadcasts are only a fast
                // path: some phones hold them back from background apps for minutes. The short recheck costs
                // nothing while the screen is off, since the timer doesn't run while the phone sleeps.
                withTimeoutOrNull(NOT_IN_USE_RECHECK_MS) { screenChanged.receive() }
                continue
            }
            // Before Android 9 the log doesn't say when the screen was off, so that time isn't counted.
            if (!wasInUse && Build.VERSION.SDK_INT < Build.VERSION_CODES.P) detector.skipTo(System.currentTimeMillis())
            wasInUse = true
            val now = System.currentTimeMillis()
            // While the screen is on, keeps pushing the alarm back; if this service is killed it stops moving and fires.
            val beat = SystemClock.elapsedRealtime()
            if (beat - lastBeatMs >= AppLockWatchdog.BEAT_MS) {
                AppLockWatchdog.schedule(this, AppLockWatchdog.AWAKE_MS)
                lastBeatMs = beat
            }
            val screen = count(now)
            val app = screen.foreground
            if (app != lastApp) store.flush()
            val selected = store.state.value.selected - essential

            // Chosen apps on screen, in front or in a picture-in-picture window; time counts in both.
            val watched = screen.visible.filterTo(HashSet()) { it in selected }
            for (pkg in watched) {
                val usage = store.usage(pkg, now)
                if (now >= usage.lockedUntilMs) continue
                if (pkg == app) block(pkg, usage, now) else expandFromSmallWindow(pkg, usage, now)
            }

            if (app != null && app != homePackage && app != overlay.blockedPackage) overlay.hide()
            overlay.tick(now)
            lastApp = app
            delay(
                when {
                    // Counting time, or showing the countdown.
                    watched.isNotEmpty() || overlay.blockedPackage != null -> ACTIVE_POLL_MS
                    // A locked app could be opened any moment; catch it before much of it shows.
                    selected.any { now < store.usage(it, now).lockedUntilMs } -> LOCKED_POLL_MS
                    // Only waiting for a chosen app to open; the log keeps the time until the next read.
                    else -> IDLE_POLL_MS
                },
            )
        }
    }

    private var lastReadElapsed: Long? = null

    /** Reads the activity log up to [nowMs] and adds the time each chosen app was on screen. */
    private suspend fun count(nowMs: Long): ScreenApps {
        val elapsed = SystemClock.elapsedRealtime()
        // A clock moved forward would otherwise count as use; the time since boot can't be moved.
        val maxCredit = lastReadElapsed?.let { elapsed - it + CREDIT_SLACK_MS } ?: Long.MAX_VALUE
        val reading = withContext(Dispatchers.Default) { detector.read(nowMs, maxCredit) }
        lastReadElapsed = elapsed
        val selected = store.state.value.selected - essential
        for ((pkg, ms) in reading.credit) {
            if (pkg in selected) store.recordUse(pkg, ms, nowMs)
        }
        store.setCountedUntil(detector.countedUntilMs, elapsed)
        return reading.apps
    }

    private fun reason(packageName: String, usage: AppUsage): String {
        val rule = store.state.value.ruleOf(packageName)
        return if (usage.dailyLock) {
            getString(R.string.app_lock_reason_daily, AppLockPolicy.describe(rule.dailyLimitMs))
        } else {
            getString(R.string.app_lock_reason_session, AppLockPolicy.describe(rule.useLimitMs))
        }
    }

    private fun block(packageName: String, usage: AppUsage, nowMs: Long) {
        // The window goes up first: Android lets an app with a visible overlay start the home screen.
        overlay.show(packageName, labelOf(packageName), reason(packageName, usage), usage.lockedUntilMs, nowMs)
        if (nowMs - lastHomeLaunchMs < HOME_RELAUNCH_MS) return
        lastHomeLaunchMs = nowMs
        runCatching {
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    // Not the user leaving: apps such as YouTube only shrink into a picture-in-picture
                    // window (and keep playing there) when the user leaves them.
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION),
            )
        }
        scope.launch {
            delay(CLOSE_AFTER_HOME_MS)
            // Ends what is left of it in the background; Android refuses while it still shows a window.
            if (packageName != homePackage && packageName != this@AppLockService.packageName) {
                runCatching { getSystemService(ActivityManager::class.java)?.killBackgroundProcesses(packageName) }
            }
        }
    }

    /**
     * A locked app still in a picture-in-picture window (it was shrunk there before the lock began) is
     * opened full screen behind the lock notice, so the next check sends it home and the window closes.
     */
    private fun expandFromSmallWindow(packageName: String, usage: AppUsage, nowMs: Long) {
        if (nowMs - (lastExpandMs[packageName] ?: 0L) < EXPAND_RETRY_MS) return
        lastExpandMs[packageName] = nowMs
        if (!overlay.show(packageName, labelOf(packageName), reason(packageName, usage), usage.lockedUntilMs, nowMs)) return
        packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            runCatching { startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }

    private fun labelOf(packageName: String): String = labels.getOrPut(packageName) {
        runCatching {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        }.getOrDefault(packageName)
    }

    private fun watching(count: Int): String = resources.getQuantityString(R.plurals.app_lock_watching, count, count)

    /** Says so when App Lock stops because an access it needs was turned off, instead of stopping quietly. */
    private fun warnIfAccessLost() {
        if (store.state.value.selected.isEmpty() || AppLockPermissions.hasAll(this)) return
        val alert = NotificationCompat.Builder(this, ensureAlertChannel(this))
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle(getString(R.string.app_lock_off_title))
            .setContentText(getString(R.string.app_lock_off_text))
            .setStyle(NotificationCompat.BigTextStyle().bigText(getString(R.string.app_lock_off_text)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(launchIntent())
            .build()
        runCatching { getSystemService(NotificationManager::class.java)?.notify(ALERT_ID, alert) }
    }

    private fun launchIntent(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)?.let {
        PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun notification(text: String) = NotificationCompat.Builder(this, ensureChannel(this))
        .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
        .setContentTitle(getString(R.string.app_lock_title))
        .setContentText(text)
        // Posted once and never again, so swiping it away keeps it away; the service keeps watching without it
        // (Android 14 and later let it be dismissed, earlier versions keep it until the service stops).
        .setOngoing(false)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_MIN)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(launchIntent())
        .build()

    companion object {
        private const val NOTIFICATION_ID = 7301
        private const val ALERT_ID = 7302
        private const val CHANNEL = "app_lock"
        private const val ALERT_CHANNEL = "app_lock_alerts"
        private const val CREDIT_SLACK_MS = 2_000L
        private const val ACTIVE_POLL_MS = 1_000L
        private const val LOCKED_POLL_MS = 600L
        private const val IDLE_POLL_MS = 1_500L
        private const val NOT_IN_USE_RECHECK_MS = 2_000L
        private const val HOME_RELAUNCH_MS = 1_500L
        private const val CLOSE_AFTER_HOME_MS = 1_500L
        private const val EXPAND_RETRY_MS = 3_000L

        @Volatile
        private var running = false

        private fun shouldRun(context: Context, store: AppLockStore): Boolean =
            store.state.value.selected.isNotEmpty() && AppLockPermissions.hasAll(context)

        /** Starts or stops the service to match the chosen apps and granted accesses. */
        fun sync(context: Context, store: AppLockStore) {
            if (shouldRun(context, store)) {
                // Already watching: starting it again would put back a notification that was swiped away.
                if (running) return
                // Refused when the app isn't allowed to start it from the background; it starts on next open.
                runCatching { ContextCompat.startForegroundService(context, Intent(context, AppLockService::class.java)) }
            } else if (running) {
                AppLockWatchdog.cancel(context)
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

        private fun ensureAlertChannel(context: Context): String {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager?.getNotificationChannel(ALERT_CHANNEL) == null) {
                manager?.createNotificationChannel(
                    NotificationChannel(ALERT_CHANNEL, context.getString(R.string.app_lock_alerts), NotificationManager.IMPORTANCE_HIGH),
                )
            }
            return ALERT_CHANNEL
        }
    }
}
