package app.aetherfiles.feature.applock

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings

/** The two special accesses App Lock needs, and where in Settings each is switched on. */
object AppLockPermissions {
    fun hasUsageAccess(context: Context): Boolean {
        val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        }
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun hasAll(context: Context): Boolean = hasUsageAccess(context) && canDrawOverlays(context)

    /** This app's own Usage access page where Android has one, else the list of apps. */
    fun openUsageAccess(context: Context) = open(context, Settings.ACTION_USAGE_ACCESS_SETTINGS)

    fun openOverlay(context: Context) = open(context, Settings.ACTION_MANAGE_OVERLAY_PERMISSION)

    private fun open(context: Context, action: String) {
        val own = Intent(action, Uri.fromParts("package", context.packageName, null))
        runCatching { context.startActivity(own) }
            .recoverCatching { context.startActivity(Intent(action)) }
    }
}
