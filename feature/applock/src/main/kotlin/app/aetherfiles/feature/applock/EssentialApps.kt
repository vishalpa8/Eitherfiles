package app.aetherfiles.feature.applock

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.telecom.TelecomManager

/**
 * Apps that are never locked: the home screen, Settings and the phone app (locking them could cut off
 * calls or the way back), and Aether Files itself.
 */
internal fun essentialPackages(context: Context): Set<String> {
    val pm = context.packageManager
    fun handlers(intent: Intent) = runCatching {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { it.activityInfo.packageName }
    }.getOrDefault(emptyList())
    return buildSet {
        add(context.packageName)
        addAll(handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)))
        addAll(handlers(Intent(Settings.ACTION_SETTINGS)))
        addAll(handlers(Intent(Intent.ACTION_DIAL)))
        runCatching { context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage }.getOrNull()?.let(::add)
    }
}
