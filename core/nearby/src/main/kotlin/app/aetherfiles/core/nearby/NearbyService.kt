package app.aetherfiles.core.nearby

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/**
 * Keeps a nearby transfer running with the screen off or the app in the background:
 * a connected-device foreground service with progress in its notification, holding a
 * wake lock and a low-latency Wi-Fi lock only while data moves.
 */
class NearbyService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private val release = Runnable { releaseLocks() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // A service started this way must reach the foreground even when told to stop already.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification(this, current),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0,
            )
        } catch (_: Exception) {
            // Refused on this device; the transfer runs without the service.
            stopSelf()
            return START_NOT_STICKY
        }
        // Published before reading [active]; [stop] writes [active] before reading [instance], so one
        // of the two always sees the other and the service never outlives a stop.
        instance = this
        if (!active) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    /** Keeps the CPU awake and Wi-Fi at full speed while data moves, and lets both go once it stops. */
    private fun hold() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aether:nearby")
                ?.apply { setReferenceCounted(false) }
            @Suppress("DEPRECATION") // The low-latency mode needs API 29; older devices get full high-performance.
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = getSystemService(WifiManager::class.java)
                ?.createWifiLock(mode, "aether:nearby")
                ?.apply { setReferenceCounted(false) }
        }
        runCatching { wakeLock?.acquire(IDLE_RELEASE_MS * 2) }
        runCatching { wifiLock?.acquire() }
        handler.removeCallbacks(release)
        handler.postDelayed(release, IDLE_RELEASE_MS)
    }

    private fun releaseLocks() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        handler.removeCallbacks(release)
        releaseLocks()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "aether_nearby"
        private const val NOTIFICATION_ID = 41_000

        /** Locks are let go this long after the last progress update. */
        private const val IDLE_RELEASE_MS = 15_000L

        @Volatile
        private var current = NearbyNote("Nearby transfer", "", null)

        @Volatile
        private var instance: NearbyService? = null

        /** True between [start] and [stop]; the app updater waits while it is. */
        @Volatile
        var active = false
            private set

        fun start(context: Context, note: NearbyNote) {
            current = note
            active = true
            context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
                NotificationChannel(CHANNEL, "Nearby transfers", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Progress of files sent to or received from nearby devices."
                },
            )
            try {
                context.startForegroundService(Intent(context, NearbyService::class.java))
            } catch (_: IllegalStateException) {
                // Not allowed from the background; the transfer runs without the service.
            }
        }

        /** Shows [note]; any non-null percent (0..100 moving, or -1 reconnecting) holds the locks. */
        fun update(context: Context, note: NearbyNote) {
            if (!active) return
            current = note
            runCatching {
                context.getSystemService(NotificationManager::class.java)
                    ?.notify(NOTIFICATION_ID, notification(context, note))
            }
            if (note.percent != null) instance?.hold()
        }

        fun stop(context: Context) {
            active = false
            // Stopping a service before its onStartCommand reached the foreground crashes the app
            // ("did not then call startForeground"); until then it stops itself once started.
            if (instance != null) runCatching { context.stopService(Intent(context, NearbyService::class.java)) }
            runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        }

        private fun notification(context: Context, note: NearbyNote): Notification {
            val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
                PendingIntent.getActivity(context, 0, it.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
            }
            return NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentTitle(note.title)
                .setContentText(note.text)
                .apply { note.percent?.let { setProgress(100, it.coerceAtLeast(0), it < 0) } }
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(open)
                .build()
        }
    }
}
