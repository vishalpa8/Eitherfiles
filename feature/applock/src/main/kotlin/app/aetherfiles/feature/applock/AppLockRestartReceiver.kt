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
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            AppLockService.sync(context, store)
        }
    }
}
