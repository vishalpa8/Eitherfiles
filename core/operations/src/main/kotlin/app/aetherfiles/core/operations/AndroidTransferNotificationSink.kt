package app.aetherfiles.core.operations

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Throttled Android notification sink for active transfers and terminal outcomes.
 * Safely respects POST_NOTIFICATIONS runtime permission on API 33+.
 */
@Singleton
class AndroidTransferNotificationSink @Inject constructor(
    @ApplicationContext private val context: Context,
) : TransferNotificationSink {

    private val lastNotifiedMs = ConcurrentHashMap<String, Long>()

    init {
        ensureChannel()
    }

    override fun onProgress(progress: OperationProgress) {
        if (!canPostNotifications()) return
        val now = System.currentTimeMillis()
        val prev = lastNotifiedMs[progress.operationId] ?: 0L
        if (now - prev < NOTIFY_THROTTLE_MS && progress.status == OperationStatus.RUNNING) return
        lastNotifiedMs[progress.operationId] = now

        val pct = (progress.fraction * 100).toInt().coerceIn(0, 100)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(progress.title)
            .setContentText(progress.currentItemName ?: "Working (${progress.completedItems}/${progress.totalItems})")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, progress.totalItems == 0)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        notifySafely(notificationIdFor(progress.operationId), notification)
    }

    override fun onFinished(record: OperationJournalRecord) {
        lastNotifiedMs.remove(record.id)
        if (!canPostNotifications()) return

        val notifId = notificationIdFor(record.id)
        if (record.status == OperationStatus.CANCELLED) {
            NotificationManagerCompat.from(context).cancel(notifId)
            return
        }

        val subtitle = when (record.status) {
            OperationStatus.COMPLETED -> "Completed (${record.completedItems}/${record.totalItems} items)"
            OperationStatus.PAUSED -> record.recoveryMessage ?: "Paused — open Transfers to resume"
            OperationStatus.PARTIAL_FAILURE -> "Completed with errors: ${record.errorMessage ?: ""}"
            OperationStatus.FAILED -> record.errorMessage ?: "Operation failed"
            else -> record.status.name
        }

        val icon = when (record.status) {
            OperationStatus.COMPLETED -> android.R.drawable.stat_sys_download_done
            OperationStatus.PAUSED -> android.R.drawable.ic_media_pause
            else -> android.R.drawable.stat_notify_error
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(icon)
            .setContentTitle(record.title)
            .setContentText(subtitle)
            .setOngoing(false)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        notifySafely(notifId, notification)
    }

    private fun notifySafely(id: Int, notification: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            NotificationManagerCompat.from(context).notify(id, notification)
        } catch (_: SecurityException) {
            // Ignored if the user revoked notification permission concurrently.
        }
    }

    private fun ensureChannel() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "File Transfers",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Live progress and completion alerts for file copy, move, and delete operations."
        }
        manager.createNotificationChannel(channel)
    }

    private fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun notificationIdFor(operationId: String): Int = 40_000 + (operationId.hashCode() and 0x7FFF)

    companion object {
        const val CHANNEL_ID = "aether_transfers"
        private const val NOTIFY_THROTTLE_MS = 500L
    }
}
