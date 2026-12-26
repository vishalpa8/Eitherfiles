package app.aetherfiles.core.operations

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** What is running in the background right now, as one line for the transfer service's notification. */
data class BackgroundWorkSummary(val count: Int, val headline: String?) {
    val isBusy: Boolean get() = count > 0
}

@Singleton
class BackgroundWorkMonitor @Inject constructor(
    private val engine: FileOperationEngine,
    private val recycleBin: RecycleBinManager,
    private val toolJobs: ToolJobRunner,
) {
    val summary: Flow<BackgroundWorkSummary> = combine(
        engine.activeOperations,
        recycleBin.progress,
        toolJobs.running,
    ) { transfers, binJobs, tools ->
        val titles = transfers.map { it.title } + binJobs.values.map { it.title } + tools.map { it.title }
        BackgroundWorkSummary(count = titles.size, headline = titles.firstOrNull())
    }

    val isBusy: Boolean
        get() = engine.activeOperations.value.isNotEmpty() ||
            recycleBin.progress.value.isNotEmpty() ||
            toolJobs.running.value.isNotEmpty()

    fun currentSummary(): BackgroundWorkSummary {
        val titles = engine.activeOperations.value.map { it.title } +
            recycleBin.progress.value.values.map { it.title } +
            toolJobs.running.value.map { it.title }
        return BackgroundWorkSummary(count = titles.size, headline = titles.firstOrNull())
    }

    fun pauseTransfers() = engine.pauseAllTransfers()

    fun cancelTools() = toolJobs.cancelAll()
}

/**
 * Starts [TransferForegroundService] whenever work begins. Work only starts from a user action, so
 * the app is in the foreground and Android allows the start; the service then keeps the process
 * alive until the work ends, even if the user leaves the app.
 */
@Singleton
class BackgroundWorkKeeper @Inject constructor(
    @ApplicationContext private val context: Context,
    private val monitor: BackgroundWorkMonitor,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun start() {
        scope.launch {
            monitor.summary.map { it.isBusy }.distinctUntilChanged().collect { busy ->
                if (busy) TransferForegroundService.start(context)
            }
        }
    }
}

@AndroidEntryPoint
class TransferForegroundService : Service() {

    @Inject
    lateinit var monitor: BackgroundWorkMonitor

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observing = false
    private var lastStartId: Int = -1
    private var idleStopJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        idleStopJob?.cancel()
        idleStopJob = null
        // Must be called promptly after startForegroundService, even if the work already ended.
        val initialSummary = monitor.currentSummary().let {
            if (it.isBusy) it else BackgroundWorkSummary(1, null)
        }
        val started = runCatching {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(initialSummary),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
            )
        }
        if (started.isFailure) {
            Log.w(TAG, "Couldn't keep background work in the foreground", started.exceptionOrNull())
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (!observing) {
            observing = true
            observeWork()
        }
        return START_NOT_STICKY
    }

    @OptIn(FlowPreview::class)
    private fun observeWork() {
        scope.launch {
            monitor.summary.sample(UPDATE_INTERVAL_MS).collect { summary ->
                if (summary.isBusy) {
                    idleStopJob?.cancel()
                    idleStopJob = null
                    notifySafely(buildNotification(summary))
                } else if (idleStopJob?.isActive != true) {
                    // A queued job usually starts right after the last one ends.
                    idleStopJob = scope.launch {
                        delay(IDLE_GRACE_MS)
                        if (!monitor.isBusy) stopNow(force = false)
                    }
                }
            }
        }
    }

    /**
     * Android 15+ allows data-sync services about 6 hours a day in the background. Pausing keeps
     * every transfer resumable from where it stopped instead of letting the system kill it.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        monitor.pauseTransfers()
        monitor.cancelTools()
        stopNow(force = true)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun stopNow(force: Boolean) {
        if (!force && monitor.isBusy) return
        if (force) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else if (lastStartId != -1 && stopSelfResult(lastStartId)) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private fun buildNotification(summary: BackgroundWorkSummary): Notification {
        ensureChannel(this)
        val text = when {
            summary.headline == null -> "Working…"
            summary.count > 1 -> "${summary.headline} and ${summary.count - 1} more"
            else -> summary.headline
        }
        val openApp = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            PendingIntent.getActivity(
                this,
                0,
                launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        return NotificationCompat.Builder(this, AndroidTransferNotificationSink.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Aether Files is working")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openApp)
            .build()
    }

    private fun notifySafely(notification: Notification) {
        // Without the notification permission the update is just hidden; the service keeps running.
        try {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification)
        } catch (_: SecurityException) {
        }
    }

    companion object {
        private const val TAG = "TransferService"
        private const val NOTIFICATION_ID = 39_999
        private const val UPDATE_INTERVAL_MS = 1_000L
        private const val IDLE_GRACE_MS = 1_500L

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, TransferForegroundService::class.java))
            }.onFailure {
                // Refused from the background (or the daily limit is used up): the work still runs while the app lives.
                Log.w(TAG, "Couldn't start the transfer service", it)
            }
        }

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(AndroidTransferNotificationSink.CHANNEL_ID) != null) return
            manager.createNotificationChannel(
                NotificationChannel(
                    AndroidTransferNotificationSink.CHANNEL_ID,
                    "File Transfers",
                    NotificationManager.IMPORTANCE_LOW,
                ),
            )
        }
    }
}
