package app.aetherfiles.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.edit
import androidx.core.content.pm.PackageInfoCompat
import app.aetherfiles.MainActivity
import app.aetherfiles.core.model.AppUpdateInfo
import app.aetherfiles.core.model.AppUpdateManager
import app.aetherfiles.core.model.AppUpdateState
import app.aetherfiles.core.nearby.NearbyService
import app.aetherfiles.core.operations.FileOperationEngine
import app.aetherfiles.core.operations.RecycleBinManager
import app.aetherfiles.core.operations.ToolJobRunner
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Updates directly from GitHub Releases (`vishalpa8/Eitherfiles`).
 * Verifies every APK against its SHA-256 manifest digest and commits via Android's
 * PackageInstaller (seamless on Android 12+ once unknown-app installs are permitted).
 */
@Singleton
class AppUpdater @Inject constructor(
    @ApplicationContext private val context: Context,
    private val operationEngine: FileOperationEngine,
    private val recycleBin: RecycleBinManager,
    private val toolJobs: ToolJobRunner,
) : AppUpdateManager {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val downloads = File(context.cacheDir, "updates")
    private val installing = AtomicBoolean(false)

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    override val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val _dismissedVersion = MutableStateFlow<String?>(null)
    override val dismissedVersion: StateFlow<String?> = _dismissedVersion.asStateFlow()

    private var lastOffer: AppUpdateInfo? = null

    init {
        cleanUp()
    }

    override fun canRequestPackageInstalls(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    override fun dismissOffer() {
        val current = (_state.value as? AppUpdateState.Available)?.info ?: lastOffer
        if (current != null) {
            _dismissedVersion.value = current.version
        }
    }

    override fun checkForUpdate(silent: Boolean) {
        if (installing.get()) return
        val currentState = _state.value
        if (currentState is AppUpdateState.Checking ||
            currentState is AppUpdateState.Downloading ||
            currentState is AppUpdateState.Installing
        ) return

        if (!silent) {
            _dismissedVersion.value = null
            _state.value = AppUpdateState.Checking
        }

        scope.launch {
            try {
                val info = fetchLatestUpdate()
                if (info == null) {
                    if (!silent) _state.value = AppUpdateState.UpToDate
                } else {
                    lastOffer = info
                    _state.value = AppUpdateState.Available(info)
                }
            } catch (e: UpdateException) {
                if (!silent) _state.value = AppUpdateState.Error(e.message ?: "Couldn't check for updates.")
            } catch (_: Exception) {
                if (!silent) _state.value = AppUpdateState.Error("Couldn't reach GitHub. Check your internet connection.")
            }
        }
    }

    override fun installUpdate() {
        val info = when (val s = _state.value) {
            is AppUpdateState.Available -> s.info
            is AppUpdateState.Error -> s.retryInfo ?: lastOffer
            else -> lastOffer
        } ?: return

        if (!installing.compareAndSet(false, true)) return

        scope.launch {
            try {
                if (isBusy()) {
                    _state.value = AppUpdateState.Error(BUSY_MESSAGE, info)
                    return@launch
                }
                if (!canRequestPackageInstalls()) {
                    _state.value = AppUpdateState.Error("Allow Aether Files to install updates in Settings.", info)
                    return@launch
                }

                _state.value = AppUpdateState.Downloading(info, 0f)
                val apk = existingDownload(info) ?: download(info)
                verifyApk(apk, info)
                _state.value = AppUpdateState.Installing(info)

                if (isBusy()) {
                    _state.value = AppUpdateState.Error(BUSY_MESSAGE, info)
                    return@launch
                }

                val answer = commit(apk)
                val result = withTimeoutOrNull(ANSWER_WAIT_MS) { answer.await() }
                if (result == null) {
                    _state.value = AppUpdateState.Error("The install didn't finish. Try again.", info)
                } else if (result.first != PackageInstaller.STATUS_SUCCESS) {
                    _state.value = AppUpdateState.Error(explain(result.first, result.second), info)
                }
            } catch (e: UpdateException) {
                _state.value = AppUpdateState.Error(e.message ?: "Update failed.", info)
            } catch (_: IOException) {
                _state.value = AppUpdateState.Error("The download stopped. Check your connection and try again.", info)
            } catch (_: Exception) {
                _state.value = AppUpdateState.Error("Couldn't install the update. Try again.", info)
            } finally {
                installing.set(false)
            }
        }
    }

    private suspend fun fetchLatestUpdate(): AppUpdateInfo? = withContext(Dispatchers.IO) {
        val manifest = newestManifest()
        val code = manifest.optLong("code", -1L)
        if (code <= installedCode()) return@withContext null

        val apks = manifest.optJSONObject("apks")
            ?: throw UpdateException("The update information is incomplete.")
        val chosenKey = Build.SUPPORTED_ABIS.firstOrNull(apks::has)
            ?: "universal".takeIf(apks::has)
            ?: throw UpdateException("A newer version exists, but isn't available for this phone yet.")

        val apkObj = apks.getJSONObject(chosenKey)
        AppUpdateInfo(
            version = manifest.getString("version"),
            versionCode = code,
            notes = manifest.optString("notes").trim(),
            downloadUrl = apkObj.getString("url"),
            sha256 = apkObj.getString("sha256"),
        )
    }

    /** Installing restarts the app, which would cut a copy, restore, purge or nearby transfer off halfway. */
    private fun isBusy(): Boolean =
        operationEngine.activeOperations.value.isNotEmpty() ||
            recycleBin.progress.value.isNotEmpty() ||
            toolJobs.running.value.isNotEmpty() ||
            NearbyService.active

    /**
     * Android already refuses a different signing key, but only after the session starts. Checking
     * first means a wrong, older or foreign APK is deleted with a clear message and never reaches the
     * installer, so the installed app is left exactly as it was.
     */
    private fun verifyApk(apk: File, info: AppUpdateInfo) {
        fun reject(message: String): Nothing {
            apk.delete()
            throw UpdateException(message)
        }
        val pm = context.packageManager
        val archive = pm.getPackageArchiveInfo(apk.path, SIGNING_FLAGS)
            ?: reject("The download isn't a valid app. Try again.")
        if (archive.packageName != context.packageName) {
            reject("The download is a different app, so it wasn't installed.")
        }
        val code = PackageInfoCompat.getLongVersionCode(archive)
        if (code != info.versionCode || code <= installedCode()) {
            reject("The download doesn't match the announced version, so it wasn't installed.")
        }
        val minSdk = archive.applicationInfo?.minSdkVersion ?: 0
        if (minSdk > Build.VERSION.SDK_INT) {
            reject("This update needs a newer version of Android.")
        }
        val incoming = signerDigests(archive)
        val installed = signerDigests(pm.getPackageInfo(context.packageName, SIGNING_FLAGS))
        if (incoming.isNotEmpty() && installed.isNotEmpty() && incoming.intersect(installed).isEmpty()) {
            reject("The update isn't signed with the same key as this app, so it wasn't installed.")
        }
    }

    private fun existingDownload(info: AppUpdateInfo): File? {
        val file = File(downloads, "aether-files-${info.version}.apk")
        if (!file.exists()) return null
        if (runCatching { sha256(file) }.getOrNull().equals(info.sha256, ignoreCase = true)) {
            return file
        }
        file.delete()
        return null
    }

    private fun download(info: AppUpdateInfo): File {
        downloads.mkdirs()
        downloads.listFiles()?.forEach { it.delete() }
        val target = File(downloads, "aether-files-${info.version}.apk")
        val part = File(downloads, "${target.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = open(info.downloadUrl)
        try {
            val total = connection.contentLengthLong.takeIf { it > 0L }
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var done = 0L
                    var reported = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        done += n
                        val percent = total?.let { ((done * 100L) / it).toInt().coerceIn(0, 100) } ?: 0
                        if (percent != reported) {
                            reported = percent
                            _state.value = AppUpdateState.Downloading(info, percent / 100f)
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }

        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(info.sha256, ignoreCase = true)) {
            part.delete()
            throw UpdateException("The download was damaged. Try again.")
        }
        if (!part.renameTo(target)) throw IOException("Couldn't finalize downloaded APK.")
        return target
    }

    private fun commit(apk: File): CompletableDeferred<Pair<Int, String?>> {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        val answer = UpdateReceiver.expect(sessionId)
        UpdatedReceiver.expectUpdate(context)
        installer.openSession(sessionId).use { session ->
            session.openWrite("aether-files.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, UpdateReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            session.commit(pendingIntent.intentSender)
        }
        return answer
    }

    /**
     * Queries both the direct `latest/download/update.json` redirect and the GitHub Releases API
     * so stale CDN redirects never mask a freshly published release.
     */
    private fun newestManifest(): JSONObject {
        val answers = mutableListOf<JSONObject>()
        var failure: Exception? = null
        val readers = listOf<() -> JSONObject>(
            { readJson(MANIFEST_URL) },
            { readJson(releaseApiManifestUrl()) },
        )
        for (reader in readers) {
            try {
                answers += reader()
            } catch (e: Exception) {
                failure = e
            }
        }
        if (answers.isEmpty()) {
            throw when (failure) {
                is JSONException -> UpdateException("The update information is damaged. Try again later.")
                else -> UpdateException("Couldn't reach GitHub. Check your internet connection.")
            }
        }
        return answers.maxBy { it.optLong("code", -1L) }
    }

    private fun releaseApiManifestUrl(): String {
        val connection = open(RELEASE_API)
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val tag = JSONObject(body).getString("tag_name")
            return "https://github.com/$GITHUB_REPO/releases/download/$tag/update.json"
        } finally {
            connection.disconnect()
        }
    }

    private fun readJson(url: String): JSONObject {
        val connection = open(url)
        try {
            return JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            useCaches = false
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Pragma", "no-cache")
        }

    private fun cleanUp() = runCatching {
        val installed = installedCode()
        downloads.listFiles()?.forEach { apk ->
            val info = context.packageManager.getPackageArchiveInfo(apk.path, 0)
            val code = info?.let { PackageInfoCompat.getLongVersionCode(it) }
            if (code == null || code <= installed) apk.delete()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun installedCode(): Long {
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        return PackageInfoCompat.getLongVersionCode(pkg)
    }

    private fun explain(status: Int, message: String?): String = when {
        message?.contains("unknown source", ignoreCase = true) == true ->
            if (Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                "Samsung's Auto Blocker stopped the update. Turn it off in Settings > Security and privacy > Auto Blocker, then try again."
            } else {
                "Allow installing from Aether Files in Settings, then try again."
            }
        status == PackageInstaller.STATUS_FAILURE_ABORTED -> "The update was cancelled."
        status == PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough free space to install the update."
        status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
            "This update can't replace the installed app (different signing key). Uninstall and install the latest release from GitHub."
        else -> "The update didn't install: ${message ?: "status $status"}"
    }

    private class UpdateException(message: String) : Exception(message)

    companion object {
        const val GITHUB_REPO = "vishalpa8/Eitherfiles"
        const val MANIFEST_URL = "https://github.com/$GITHUB_REPO/releases/latest/download/update.json"
        const val RELEASE_API = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"
        private const val ANSWER_WAIT_MS = 5 * 60_000L
        private const val BUSY_MESSAGE = "Wait for file transfers and Recycle Bin work to finish first."
    }
}

@Suppress("DEPRECATION")
internal val SIGNING_FLAGS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
    PackageManager.GET_SIGNING_CERTIFICATES
} else {
    PackageManager.GET_SIGNATURES
}

/** SHA-256 of each certificate the package is signed with, including earlier keys it rotated from. */
internal fun signerDigests(info: PackageInfo): Set<String> {
    val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        val signing = info.signingInfo ?: return emptySet()
        if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
    } else {
        @Suppress("DEPRECATION")
        info.signatures
    } ?: return emptySet()
    val sha = MessageDigest.getInstance("SHA-256")
    return signatures.mapTo(mutableSetOf()) { signature ->
        sha.digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            confirmIntent?.let {
                runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            return
        }

        if (status != PackageInstaller.STATUS_SUCCESS) {
            UpdatedReceiver.forgetUpdate(context)
        }
        waiting.remove(sessionId)?.complete(status to message)
    }

    companion object {
        private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Pair<Int, String?>>>()

        fun expect(sessionId: Int): CompletableDeferred<Pair<Int, String?>> =
            CompletableDeferred<Pair<Int, String?>>().also { waiting[sessionId] = it }
    }
}

class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val askedAt = prefs.getLong(KEY_UPDATING, 0L)
        forgetUpdate(context)
        if (System.currentTimeMillis() - askedAt > EXPECT_FOR_MS) return

        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull().orEmpty()
        val open = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        runCatching { context.startActivity(open) }

        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_HIGH),
            )
            val tap = PendingIntent.getActivity(
                context,
                0,
                open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            manager.notify(
                NOTIFICATION_ID,
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle(if (version.isNotBlank()) "Aether Files updated to $version" else "Aether Files updated")
                    .setContentText("Tap to open")
                    .setAutoCancel(true)
                    .setTimeoutAfter(NOTICE_FOR_MS)
                    .setContentIntent(tap)
                    .build(),
            )
        }
    }

    companion object {
        private const val PREFS = "aether_updater"
        private const val KEY_UPDATING = "updating_since"
        private const val CHANNEL_ID = "app_updates"
        private const val NOTIFICATION_ID = 42
        private const val NOTICE_FOR_MS = 2 * 60_000L
        private const val EXPECT_FOR_MS = 15 * 60_000L

        fun expectUpdate(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
                putLong(KEY_UPDATING, System.currentTimeMillis())
            }
        }

        fun forgetUpdate(context: Context) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { remove(KEY_UPDATING) }
        }

        fun dismiss(context: Context) {
            context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }
}
