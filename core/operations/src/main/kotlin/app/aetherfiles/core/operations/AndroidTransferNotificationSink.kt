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
import app.aetherfiles.core.storage.diagnostics.DiagnosticsLog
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
    private val diagnostics: DiagnosticsLog,
) : TransferNotificationSink {

    private val stateLock = Any()
    private val lastNotifiedMonoMs = HashMap<String, Long>()
    private val lastStatus = HashMap<String, OperationStatus>()
    private val terminalIds = LinkedHashSet<String>()

    // Hashing operation ids into a small range let two transfers share (and overwrite) one notification.
    private val notificationIds = HashMap<String, Int>()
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
        if (isInstantType(progress.type)) return
        if (!canPostNotifications()) return
        val notifId = synchronized(stateLock) {
            if (progress.operationId in terminalIds) return
            val now = System.nanoTime() / 1_000_000L
            val prevMs = lastNotifiedMonoMs[progress.operationId]
            val prevStatus = lastStatus[progress.operationId]
            if (prevMs != null && prevStatus == progress.status && progress.status == OperationStatus.RUNNING &&
                now - prevMs < NOTIFY_THROTTLE_MS
            ) {
                return
            }
            lastNotifiedMonoMs[progress.operationId] = now
            lastStatus[progress.operationId] = progress.status
            notificationIdForLocked(progress.operationId)
        }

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

        notifySafely(notifId, notification)
    }

    override fun onFinished(record: OperationJournalRecord) {
        if (record.status == OperationStatus.FAILED || record.status == OperationStatus.PARTIAL_FAILURE) {
            diagnostics.record(
                DiagnosticsLog.OPERATION,
                "${record.title}: ${record.errorMessage ?: record.status.name}",
                "${record.type} · ${record.completedItems} of ${record.totalItems} items · ${record.status}",
            )
        }
        val instant = isInstantType(record.type)
        if (record.status == OperationStatus.CANCELLED || (instant && record.status == OperationStatus.COMPLETED) ||
            !canPostNotifications()
        ) {
            onRemoved(record.id)
            return
        }
        val notifId = synchronized(stateLock) {
            lastNotifiedMonoMs.remove(record.id)
            lastStatus.remove(record.id)
            if (record.status != OperationStatus.PAUSED) {
                markTerminalLocked(record.id)
            } else {
                terminalIds.remove(record.id)
            }
            val id = notificationIdForLocked(record.id)
            // Forgotten once final, so a later onRemoved never takes the outcome notification away. A paused
            // job keeps its id: resuming replaces the "Paused" notification and cancelling removes it.
            if (record.status != OperationStatus.PAUSED) notificationIds.remove(record.id)
            id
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
            .setContentIntent(openAppIntent)
            .build()

        notifySafely(notifId, notification)
    }

    override fun onRemoved(operationId: String) {
        val removedId = synchronized(stateLock) {
            lastNotifiedMonoMs.remove(operationId)
            lastStatus.remove(operationId)
            markTerminalLocked(operationId)
            notificationIds.remove(operationId)
        }
        removedId?.let { NotificationManagerCompat.from(context).cancel(it) }
    }

    private fun isInstantType(type: OperationType): Boolean =
        type == OperationType.RENAME || type == OperationType.CREATE_FOLDER || type == OperationType.CREATE_FILE

    private fun markTerminalLocked(operationId: String) {
        terminalIds.add(operationId)
        if (terminalIds.size > MAX_TERMINAL_IDS) {
            val it = terminalIds.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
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

    private fun notificationIdForLocked(operationId: String): Int =
        notificationIds.getOrPut(operationId) {
            nextNotificationId.getAndUpdate { if (it >= LAST_NOTIFICATION_ID) FIRST_NOTIFICATION_ID else it + 1 }
        }

    companion object {
        const val CHANNEL_ID = "aether_transfers"
        private const val NOTIFY_THROTTLE_MS = 500L
        private const val FIRST_NOTIFICATION_ID = 40_000
        private const val LAST_NOTIFICATION_ID = 79_999
        private const val MAX_TERMINAL_IDS = 512
    }
}
