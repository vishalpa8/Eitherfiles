package app.aetherfiles.feature.applock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Lets the debug shell (`adb shell`, and a script left running on the phone) wake App Lock after a force-stop.
 * Only the shell and the system can send it: the manifest asks the sender for the DUMP permission, which other
 * apps can't hold. A stopped app can't start its own service from the background, so this sets the watchdog's exact
 * alarm for a second from now, and Android allows the service to start from that.
 */
@AndroidEntryPoint
class AppLockPingReceiver : BroadcastReceiver() {
    @Inject
    lateinit var store: AppLockStore

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        if (store.state.value.selected.isNotEmpty() && AppLockPermissions.hasAll(context)) {
            AppLockWatchdog.schedule(context, PING_DELAY_MS)
        }
    }

    companion object {
        const val ACTION = "app.aetherfiles.feature.applock.PING"
        private const val PING_DELAY_MS = 1_000L
    }
}
