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
import android.net.Uri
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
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

    @Volatile
    private var checkJob: Job? = null

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
    override val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val _dismissedVersion = MutableStateFlow<String?>(null)
    override val dismissedVersion: StateFlow<String?> = _dismissedVersion.asStateFlow()

    @Volatile
    private var lastOffer: AppUpdateInfo? = null

    init {
        scope.launch { cleanUp() }
    }

    override fun canRequestPackageInstalls(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    override fun dismissOffer() {
        val current = (_state.value as? AppUpdateState.Available)?.info
            ?: (_state.value as? AppUpdateState.Error)?.retryInfo
            ?: lastOffer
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
        if (checkJob?.isActive == true) return

        if (!silent) {
            _dismissedVersion.value = null
            _state.value = AppUpdateState.Checking
        }

        checkJob = scope.launch {
            try {
                val info = fetchLatestUpdate()
                if (installing.get()) return@launch
                if (info == null) {
                    if (!silent) _state.value = AppUpdateState.UpToDate
                } else {
                    lastOffer = info
                    _state.value = AppUpdateState.Available(info)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: UpdateException) {
                if (!silent && !installing.get()) _state.value = AppUpdateState.Error(e.message ?: "Couldn't check for updates.")
            } catch (_: Exception) {
                if (!silent && !installing.get()) _state.value = AppUpdateState.Error("Couldn't reach GitHub. Check your internet connection.")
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
        checkJob?.cancel()

        scope.launch {
            var activeSessionId: Int? = null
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

                val (sessionId, answer) = commit(apk, info)
                activeSessionId = sessionId
                val result = withTimeoutOrNull(ANSWER_WAIT_MS) { answer.await() }
                if (result == null) {
                    abandonSessionQuietly(sessionId)
                    UpdateReceiver.cancelExpect(sessionId)
                    UpdatedReceiver.forgetUpdate(context)
                    _state.value = AppUpdateState.Error("The install didn't finish. Try again.", info)
                } else if (result.first != PackageInstaller.STATUS_SUCCESS) {
                    _state.value = AppUpdateState.Error(explain(result.first, result.second), info)
                }
            } catch (cancel: CancellationException) {
                activeSessionId?.let { id ->
                    abandonSessionQuietly(id)
                    UpdateReceiver.cancelExpect(id)
                }
                UpdatedReceiver.forgetUpdate(context)
                throw cancel
            } catch (e: UpdateException) {
                activeSessionId?.let { id ->
                    abandonSessionQuietly(id)
                    UpdateReceiver.cancelExpect(id)
                }
                UpdatedReceiver.forgetUpdate(context)
                _state.value = AppUpdateState.Error(e.message ?: "Update failed.", info)
            } catch (_: IOException) {
                activeSessionId?.let { id ->
                    abandonSessionQuietly(id)
                    UpdateReceiver.cancelExpect(id)
                }
                UpdatedReceiver.forgetUpdate(context)
                _state.value = AppUpdateState.Error("The download stopped. Check your connection and try again.", info)
            } catch (_: Exception) {
                activeSessionId?.let { id ->
                    abandonSessionQuietly(id)
                    UpdateReceiver.cancelExpect(id)
                }
                UpdatedReceiver.forgetUpdate(context)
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
        val url = apkObj.getString("url").trim()
        val sha = apkObj.getString("sha256").trim()
        validateAllowedUrl(url)
        if (!SHA256_REGEX.matches(sha)) {
            throw UpdateException("The update information is incomplete.")
        }
        AppUpdateInfo(
            version = manifest.getString("version").trim(),
            versionCode = code,
            notes = manifest.optString("notes").trim(),
            downloadUrl = url,
            sha256 = sha,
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
        val archive = pm.getPackageArchiveInfo(apk.path, ARCHIVE_SIGNING_FLAGS)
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
        val installedPkg = pm.getPackageInfo(context.packageName, SIGNING_FLAGS)
        val incoming = signerDigests(archive)
        val installed = signerDigests(installedPkg)
        if (incoming.isEmpty() || installed.isEmpty()) {
            reject("Couldn't verify the update's signing certificate, so it wasn't installed.")
        }
        val multiSigner = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            (archive.signingInfo?.hasMultipleSigners() == true || installedPkg.signingInfo?.hasMultipleSigners() == true)
        val matches = if (multiSigner) incoming == installed else incoming.intersect(installed).isNotEmpty()
        if (!matches) {
            reject("The update isn't signed with the same key as this app, so it wasn't installed.")
        }
    }

    private fun apkFileFor(info: AppUpdateInfo): File {
        downloads.mkdirs()
        val safeName = "update-${info.versionCode}.apk"
        val candidate = File(downloads, safeName)
        val canonicalBase = downloads.canonicalPath.trimEnd(File.separatorChar) + File.separator
        if (!candidate.canonicalPath.startsWith(canonicalBase)) {
            throw UpdateException("Invalid update cache path.")
        }
        return candidate
    }

    private fun existingDownload(info: AppUpdateInfo): File? {
        val file = apkFileFor(info)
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
        val target = apkFileFor(info)
        val part = File(downloads, "${target.name}.part")
        val digest = MessageDigest.getInstance("SHA-256")
        val connection = openFollowingAllowedRedirects(info.downloadUrl)
        try {
            val total = connection.contentLengthLong.takeIf { it > 0L }
            if (total != null && total > MAX_APK_BYTES) {
                throw UpdateException("The update file is larger than expected.")
            }
            val usable = downloads.usableSpace
            if (total != null && usable in 1 until (total + SPACE_MARGIN_BYTES)) {
                throw UpdateException("Not enough free space to download the update.")
            }
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    var done = 0L
                    var reported = -1
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK_BYTES) {
                            throw UpdateException("The update file is larger than expected.")
                        }
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                        val percent = total?.let { ((done * 100L) / it).toInt().coerceIn(0, 100) } ?: 0
                        if (percent != reported) {
                            reported = percent
                            _state.value = AppUpdateState.Downloading(info, percent / 100f)
                        }
                    }
                }
            }
        } catch (err: Throwable) {
            part.delete()
            throw err
        } finally {
            connection.disconnect()
        }

        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (!actual.equals(info.sha256, ignoreCase = true)) {
            part.delete()
            throw UpdateException("The download was damaged. Try again.")
        }
        try {
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: IOException) {
            part.delete()
            throw IOException("Couldn't finalize downloaded APK.")
        }
        return target
    }

    private fun commit(apk: File, info: AppUpdateInfo): Pair<Int, CompletableDeferred<Pair<Int, String?>>> {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val sessionId = installer.createSession(params)
        val answer = UpdateReceiver.expect(sessionId)
        try {
            installer.openSession(sessionId).use { session ->
                // Stream-verify SHA-256 while writing into the PackageInstaller session to eliminate cache TOCTOU.
                val digest = MessageDigest.getInstance("SHA-256")
                session.openWrite("aether-files.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { input ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            digest.update(buf, 0, n)
                            out.write(buf, 0, n)
                        }
                    }
                    session.fsync(out)
                }
                val writtenHash = digest.digest().joinToString("") { "%02x".format(it) }
                if (!writtenHash.equals(info.sha256, ignoreCase = true)) {
                    apk.delete()
                    throw UpdateException("The downloaded update changed unexpectedly. Try again.")
                }
                if (isBusy()) {
                    throw UpdateException(BUSY_MESSAGE)
                }
                UpdatedReceiver.expectUpdate(context)
                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    Intent(context, UpdateReceiver::class.java),
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                session.commit(pendingIntent.intentSender)
            }
            return sessionId to answer
        } catch (err: Throwable) {
            abandonSessionQuietly(sessionId)
            UpdateReceiver.cancelExpect(sessionId)
            UpdatedReceiver.forgetUpdate(context)
            throw err
        }
    }

    private fun abandonSessionQuietly(sessionId: Int) {
        runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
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
        val connection = openFollowingAllowedRedirects(
            RELEASE_API,
            extraHeaders = mapOf("Accept" to "application/vnd.github+json"),
        )
        try {
            val body = readBoundedText(connection, MAX_JSON_BYTES)
            val tag = JSONObject(body).getString("tag_name").trim()
            if (tag.isEmpty() || '/' in tag || ".." in tag) {
                throw UpdateException("The update information is damaged. Try again later.")
            }
            val encodedTag = Uri.encode(tag)
            return "https://github.com/$GITHUB_REPO/releases/download/$encodedTag/update.json"
        } finally {
            connection.disconnect()
        }
    }

    private fun readJson(url: String): JSONObject {
        val connection = openFollowingAllowedRedirects(url)
        try {
            return JSONObject(readBoundedText(connection, MAX_JSON_BYTES))
        } finally {
            connection.disconnect()
        }
    }

    private fun readBoundedText(connection: HttpURLConnection, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        connection.inputStream.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) throw IOException("Response exceeded $maxBytes bytes")
                out.write(buf, 0, n)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun validateAllowedUrl(rawUrl: String): URL {
        val parsed = runCatching { URL(rawUrl) }.getOrNull()
            ?: throw UpdateException("Invalid update URL.")
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            throw UpdateException("Update downloads must use HTTPS.")
        }
        val host = parsed.host.lowercase(Locale.ROOT)
        if (host !in ALLOWED_HOSTS) {
            throw UpdateException("Refused update download from untrusted host.")
        }
        return parsed
    }

    private fun openFollowingAllowedRedirects(
        initialUrl: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpURLConnection {
        var current = validateAllowedUrl(initialUrl)
        repeat(MAX_REDIRECTS + 1) {
            val conn = (current.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("Pragma", "no-cache")
                extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) throw IOException("Empty redirect location")
                val resolved = URL(current, location)
                current = validateAllowedUrl(resolved.toString())
            } else if (code == HttpURLConnection.HTTP_OK) {
                return conn
            } else {
                conn.disconnect()
                throw IOException("Unexpected HTTP status $code")
            }
        }
        throw IOException("Too many redirects")
    }

    private fun cleanUp() = runCatching {
        val installed = installedCode()
        downloads.listFiles()?.forEach { apk ->
            if (apk.name.endsWith(".part")) {
                apk.delete()
                return@forEach
            }
            val info = context.packageManager.getPackageArchiveInfo(apk.path, 0)
            val code = info?.let { PackageInfoCompat.getLongVersionCode(it) }
            if (code == null || code <= installed) apk.delete()
        }
        // Abandon any stale PackageInstaller sessions left behind by a prior interrupted update.
        runCatching {
            val installer = context.packageManager.packageInstaller
            installer.mySessions.forEach { session ->
                runCatching { installer.abandonSession(session.sessionId) }
            }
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
        private const val MAX_REDIRECTS = 5
        private const val MAX_JSON_BYTES = 256 * 1024
        private const val MAX_APK_BYTES = 256L * 1024 * 1024
        private const val SPACE_MARGIN_BYTES = 32L * 1024 * 1024
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")
        private val ALLOWED_HOSTS = setOf(
            "github.com",
            "api.github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
            "github-releases.githubusercontent.com",
        )
    }
}

@Suppress("DEPRECATION")
internal val SIGNING_FLAGS = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
    PackageManager.GET_SIGNING_CERTIFICATES
} else {
    PackageManager.GET_SIGNATURES
}

/** For a downloaded APK: Android 9 only reads an archive's certificates for the older flag. */
@Suppress("DEPRECATION")
internal val ARCHIVE_SIGNING_FLAGS = if (Build.VERSION.SDK_INT == Build.VERSION_CODES.P) {
    PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
} else {
    SIGNING_FLAGS
}

/** SHA-256 of each certificate the package is signed with, including earlier keys it rotated from. */
internal fun signerDigests(info: PackageInfo): Set<String> {
    val fromSigningInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
    } else {
        null
    }
    // Android 9 leaves signingInfo empty for a downloaded APK; it fills the older field instead.
    @Suppress("DEPRECATION")
    val signatures = fromSigningInfo ?: info.signatures ?: return emptySet()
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
            confirmIntent?.let { confirm ->
                val launchIntent = Intent(confirm).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(launchIntent) }
                // Android 10+ BAL may suppress startActivity from a BroadcastReceiver when backgrounded;
                // always post a high-priority notification so the user can still tap to confirm.
                postConfirmNotification(context, sessionId, launchIntent)
            }
            return
        }

        cancelConfirmNotification(context, sessionId)
        if (status != PackageInstaller.STATUS_SUCCESS) {
            UpdatedReceiver.forgetUpdate(context)
        }
        waiting.remove(sessionId)?.complete(status to message)
    }

    private fun postConfirmNotification(context: Context, sessionId: Int, launchIntent: Intent) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.createNotificationChannel(
                NotificationChannel(CONFIRM_CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_HIGH),
            )
            val tap = PendingIntent.getActivity(
                context,
                sessionId,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            manager.notify(
                CONFIRM_NOTIFICATION_BASE + (sessionId and 0x7FFF),
                Notification.Builder(context, CONFIRM_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Confirm Aether Files update")
                    .setContentText("Tap to finish installing the update")
                    .setAutoCancel(true)
                    .setContentIntent(tap)
                    .build(),
            )
        }
    }

    private fun cancelConfirmNotification(context: Context, sessionId: Int) {
        if (sessionId < 0) return
        runCatching {
            context.getSystemService(NotificationManager::class.java)
                ?.cancel(CONFIRM_NOTIFICATION_BASE + (sessionId and 0x7FFF))
        }
    }

    companion object {
        private const val CONFIRM_CHANNEL_ID = "app_updates"
        private const val CONFIRM_NOTIFICATION_BASE = 4200
        private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Pair<Int, String?>>>()

        fun expect(sessionId: Int): CompletableDeferred<Pair<Int, String?>> =
            CompletableDeferred<Pair<Int, String?>>().also { waiting[sessionId] = it }

        fun cancelExpect(sessionId: Int) {
            waiting.remove(sessionId)?.cancel()
        }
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
