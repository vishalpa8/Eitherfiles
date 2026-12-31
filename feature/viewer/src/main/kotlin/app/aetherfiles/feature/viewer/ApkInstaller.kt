package app.aetherfiles.feature.viewer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Hands an APK to Android's installer, which asks the user to confirm. */
object ApkInstaller {
    suspend fun install(context: Context, apk: File) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val sessionId = installer.createSession(params)
        try {
            installer.openSession(sessionId).use { session ->
                session.openWrite("app.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out, 1 shl 16) }
                    session.fsync(out)
                }
                val done = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    Intent(context, ApkInstallReceiver::class.java).setPackage(context.packageName),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(done.intentSender)
            }
        } catch (t: Throwable) {
            runCatching { installer.abandonSession(sessionId) }
            throw t
        }
    }
}

class ApkInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                runCatching { context.startActivity(Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Toast.makeText(context, "App installed.", Toast.LENGTH_SHORT).show()
            else -> Toast.makeText(context, installFailure(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)), Toast.LENGTH_LONG).show()
        }
    }
}

internal fun installFailure(status: Int, message: String?): String = when (status) {
    PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled."
    PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough free space to install the app."
    PackageInstaller.STATUS_FAILURE_CONFLICT -> "It conflicts with the installed version (a different signer, or a newer version is installed)."
    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "This app doesn't work on this phone."
    PackageInstaller.STATUS_FAILURE_INVALID -> "The APK is damaged or incomplete."
    PackageInstaller.STATUS_FAILURE_BLOCKED -> "Installation was blocked on this phone."
    else -> "Couldn't install the app${message?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: "."}"
}
