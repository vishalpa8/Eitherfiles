package app.aetherfiles.feature.viewer

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import java.security.MessageDigest

/** What an APK file is, read with Android's own package parser; nothing in it is run. */
data class ApkInfo(
    val label: String,
    val packageName: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    val icon: Bitmap?,
    val permissions: List<String>,
    val signerSha256: Set<String>,
    val installed: Installed?,
) {
    data class Installed(val versionName: String?, val versionCode: Long, val sameSigner: Boolean)
}

object ApkInfoReader {
    /** Null when the file isn't an app Android can read (damaged, split-only, or not an APK). */
    fun read(context: Context, file: File, iconPx: Int): ApkInfo? {
        val pm = context.packageManager
        val path = file.absolutePath
        val archive = pm.getPackageArchiveInfo(path, ARCHIVE_FLAGS) ?: return null
        val app = archive.applicationInfo ?: return null
        // The parser leaves these empty; resources (label, icon) are loaded from them.
        app.sourceDir = path
        app.publicSourceDir = path
        val signers = signerDigests(archive)
        val installed = runCatching { pm.getPackageInfo(archive.packageName, INSTALLED_FLAGS) }.getOrNull()?.let {
            ApkInfo.Installed(
                versionName = it.versionName,
                versionCode = longVersionCode(it),
                sameSigner = signers.isNotEmpty() && signerDigests(it).intersect(signers).isNotEmpty(),
            )
        }
        return ApkInfo(
            label = runCatching { app.loadLabel(pm).toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: archive.packageName,
            packageName = archive.packageName,
            versionName = archive.versionName,
            versionCode = longVersionCode(archive),
            minSdk = app.minSdkVersion,
            targetSdk = app.targetSdkVersion,
            icon = runCatching { app.loadIcon(pm).toBitmap(iconPx, iconPx) }.getOrNull(),
            permissions = archive.requestedPermissions.orEmpty().distinct().sorted(),
            signerSha256 = signers,
            installed = installed,
        )
    }

    /** "Android 8.0 (API 26)", or just the API level for releases this list doesn't know. */
    fun androidVersion(api: Int): String {
        val name = ANDROID_NAMES[api] ?: return "API $api"
        return "Android $name (API $api)"
    }

    /** "android.permission.READ_CONTACTS" reads as "Read contacts"; other apps' own permissions stay as they are. */
    fun permissionLabel(permission: String): String {
        val prefix = "android.permission."
        if (!permission.startsWith(prefix)) return permission
        val words = permission.removePrefix(prefix).lowercase().split('_').filter { it.isNotEmpty() }
        return words.joinToString(" ").replaceFirstChar { it.uppercase() }
    }

    /** Permissions that let an app see private data or act for the user, listed first. */
    fun isSensitive(permission: String): Boolean = permission in SENSITIVE

    @Suppress("DEPRECATION")
    private fun signerDigests(info: PackageInfo): Set<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.let { if (it.hasMultipleSigners()) it.apkContentsSigners else it.signingCertificateHistory }
        } else {
            null
        } ?: info.signatures ?: return emptySet()
        val sha = MessageDigest.getInstance("SHA-256")
        return signatures.mapTo(mutableSetOf()) { sig -> sha.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) } }
    }

    @Suppress("DEPRECATION")
    private fun longVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    @Suppress("DEPRECATION")
    private val SIGNING_FLAG = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    private val ARCHIVE_FLAGS = PackageManager.GET_PERMISSIONS or SIGNING_FLAG
    private val INSTALLED_FLAGS = SIGNING_FLAG

    private val ANDROID_NAMES = mapOf(
        21 to "5.0", 22 to "5.1", 23 to "6.0", 24 to "7.0", 25 to "7.1", 26 to "8.0", 27 to "8.1",
        28 to "9", 29 to "10", 30 to "11", 31 to "12", 32 to "12L", 33 to "13", 34 to "14", 35 to "15",
        36 to "16", 37 to "17",
    )

    private val SENSITIVE = setOf(
        "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS", "android.permission.READ_SMS",
        "android.permission.SEND_SMS", "android.permission.RECEIVE_SMS", "android.permission.READ_CALL_LOG",
        "android.permission.CALL_PHONE", "android.permission.RECORD_AUDIO", "android.permission.CAMERA",
        "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_BACKGROUND_LOCATION",
        "android.permission.READ_PHONE_STATE", "android.permission.MANAGE_EXTERNAL_STORAGE",
        "android.permission.READ_EXTERNAL_STORAGE", "android.permission.READ_MEDIA_IMAGES",
        "android.permission.READ_MEDIA_VIDEO", "android.permission.SYSTEM_ALERT_WINDOW",
        "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.BIND_ACCESSIBILITY_SERVICE",
        "android.permission.BIND_DEVICE_ADMIN", "android.permission.QUERY_ALL_PACKAGES",
        "android.permission.BODY_SENSORS", "android.permission.READ_CALENDAR",
    )
}
