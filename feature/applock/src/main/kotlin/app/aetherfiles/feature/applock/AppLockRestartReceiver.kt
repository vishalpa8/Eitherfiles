package app.aetherfiles.feature.applock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Brings App Lock back after a restart or an app update, which both stop it. */
@AndroidEntryPoint
class AppLockRestartReceiver : BroadcastReceiver() {
    @Inject
    lateinit var store: AppLockStore

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, AppLockWatchdog.ACTION -> {
                AppLockService.sync(context, store)
                // Keeps the watchdog going even if the service couldn't start this time; sync cancels it when there's nothing to watch.
                if (store.state.value.selected.isNotEmpty() && AppLockPermissions.hasAll(context)) AppLockWatchdog.schedule(context, if (context.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false) AppLockWatchdog.ASLEEP_MS else AppLockWatchdog.AWAKE_MS)
            }
        }
    }
}
