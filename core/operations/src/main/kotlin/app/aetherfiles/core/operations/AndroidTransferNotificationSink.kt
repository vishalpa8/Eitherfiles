package app.aetherfiles.core.operations

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.aetherfiles.core.model.OperationJournalRecord
import app.aetherfiles.core.model.OperationProgress
import app.aetherfiles.core.model.OperationStatus
import app.aetherfiles.core.model.OperationType
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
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

    // Hashing operation ids into a small range let two transfers share (and overwrite) one notification.
    private val notificationIds = ConcurrentHashMap<String, Int>()
    private val nextNotificationId = AtomicInteger(FIRST_NOTIFICATION_ID)

    private val openAppIntent: PendingIntent? by lazy {
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            PendingIntent.getActivity(
                context,
                0,
                launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }

    init {
        ensureChannel()
        clearStaleProgress()
    }

    /** Progress notifications are ongoing; one left by a process that died would never go away. */
    private fun clearStaleProgress() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            manager.activeNotifications
                .filter { it.notification.channelId == CHANNEL_ID && it.isOngoing && it.id in FIRST_NOTIFICATION_ID..LAST_NOTIFICATION_ID }
                .forEach { manager.cancel(it.id) }
        }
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
            .setContentIntent(openAppIntent)
            .build()

        notifySafely(notificationIdFor(progress.operationId), notification)
    }

    override fun onFinished(record: OperationJournalRecord) {
        lastNotifiedMs.remove(record.id)
        // A finished rename or new folder is already visible on screen; a notification for each is noise.
        val instant = record.type == OperationType.RENAME || record.type == OperationType.CREATE_FOLDER ||
            record.type == OperationType.CREATE_FILE
        if (record.status == OperationStatus.CANCELLED || (instant && record.status == OperationStatus.COMPLETED) ||
            !canPostNotifications()
        ) {
            onRemoved(record.id)
            return
        }
        val notifId = notificationIdFor(record.id)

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
            .setContentIntent(openAppIntent)
            .build()

        notifySafely(notifId, notification)
        // Forgotten once final, so a later onRemoved never takes the outcome notification away. A paused
        // job keeps its id: resuming replaces the "Paused" notification and cancelling removes it.
        if (record.status != OperationStatus.PAUSED) notificationIds.remove(record.id)
    }

    override fun onRemoved(operationId: String) {
        lastNotifiedMs.remove(operationId)
        notificationIds.remove(operationId)?.let { NotificationManagerCompat.from(context).cancel(it) }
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

    private fun notificationIdFor(operationId: String): Int =
        notificationIds.computeIfAbsent(operationId) {
            nextNotificationId.getAndUpdate { if (it >= LAST_NOTIFICATION_ID) FIRST_NOTIFICATION_ID else it + 1 }
        }

    companion object {
        const val CHANNEL_ID = "aether_transfers"
        private const val NOTIFY_THROTTLE_MS = 500L
        private const val FIRST_NOTIFICATION_ID = 40_000
        private const val LAST_NOTIFICATION_ID = 79_999
    }
}
