package app.aetherfiles.core.operations

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.aetherfiles.core.model.runSuspendCatching
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TrashWorkerEntryPoint {
    fun recycleBinManager(): RecycleBinManager
}

/**
 * Periodic WorkManager task enforcing the configured Recycle Bin retention policy.
 */
class TrashCleanupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = runSuspendCatching {
        val entryPoint = EntryPointAccessors.fromApplication(
            applicationContext,
            TrashWorkerEntryPoint::class.java,
        )
        entryPoint.recycleBinManager().purgeExpired()
        Result.success()
    }.getOrElse {
        Result.retry()
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "aether_trash_retention_cleanup"

        fun schedulePeriodic(context: Context) {
            val request = PeriodicWorkRequestBuilder<TrashCleanupWorker>(1, TimeUnit.DAYS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                // UPDATE keeps the schedule of work enqueued by older versions and gives it the new constraints.
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }
    }
}
