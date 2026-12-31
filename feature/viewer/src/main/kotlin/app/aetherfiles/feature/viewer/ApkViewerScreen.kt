package app.aetherfiles.feature.viewer

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherCard
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherLoadingState
import app.aetherfiles.core.designsystem.components.AetherSectionHeader
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.components.rememberUpdateInstaller
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface ApkLoad {
    data object Loading : ApkLoad
    data object Unreadable : ApkLoad
    data class Ready(val info: ApkInfo) : ApkLoad
}

/** An APK's name, version, compatibility, signer and permissions, with Install. */
@Composable
fun ApkViewerScreen(entry: FileEntry, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val iconPx = with(LocalDensity.current) { 72.dp.roundToPx() }
    var refresh by remember { mutableIntStateOf(0) }
    val load by produceState<ApkLoad>(ApkLoad.Loading, entry.reference.id, refresh) {
        value = withContext(Dispatchers.IO) {
            ApkInfoReader.read(context.applicationContext, File(entry.reference.id), iconPx)?.let { ApkLoad.Ready(it) } ?: ApkLoad.Unreadable
        }
    }
    var installing by remember { mutableStateOf(false) }
    val install = rememberUpdateInstaller(
        canInstall = { context.packageManager.canRequestPackageInstalls() },
        install = {
            installing = true
            scope.launch {
                runCatching { ApkInstaller.install(context.applicationContext, File(entry.reference.id)) }
                    .onFailure { Toast.makeText(context, "Couldn't start the installation: ${it.message}", Toast.LENGTH_LONG).show() }
                installing = false
                refresh++
            }
        },
    )

    Column(modifier = modifier.fillMaxSize()) {
        AetherTopBar(title = entry.name, subtitle = FileFormatters.formatBytes(entry.sizeBytes), onBack = onBack)
        when (val state = load) {
            ApkLoad.Loading -> AetherLoadingState(message = "Reading app…")
            ApkLoad.Unreadable -> AetherErrorState(
                title = "Can't read this app",
                message = "The file is damaged, incomplete, or part of a split app (.apks/.xapk) that can't be installed on its own.",
            )
            is ApkLoad.Ready -> ApkDetails(state.info, entry, installing, onInstall = install)
        }
    }
}

@Composable
private fun ApkDetails(info: ApkInfo, entry: FileEntry, installing: Boolean, onInstall: () -> Unit) {
    val palette = AetherTheme.palette
    val installed = info.installed
    val tooNew = info.minSdk > android.os.Build.VERSION.SDK_INT
    val (action, blocker) = when {
        tooNew -> "Install" to "Needs ${ApkInfoReader.androidVersion(info.minSdk)}; this phone has ${ApkInfoReader.androidVersion(android.os.Build.VERSION.SDK_INT)}."
        installed == null -> "Install" to null
        !installed.sameSigner -> "Install" to "A different developer signed the installed copy, so this file can't update it. Uninstall that app first."
        info.versionCode > installed.versionCode -> "Update" to null
        info.versionCode == installed.versionCode -> "Reinstall" to null
        else -> "Install older version" to "A newer version is installed; Android doesn't allow going back without uninstalling first."
    }
    val (sensitive, other) = info.permissions.partition(ApkInfoReader::isSensitive)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(AetherSpacing.md),
        verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm),
    ) {
        item(key = "head") {
            AetherCard(elevated = true) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(AetherSpacing.md)) {
                    val icon = info.icon
                    if (icon != null) {
                        Image(icon.asImageBitmap(), contentDescription = null, modifier = Modifier.size(64.dp))
                    } else {
                        Icon(Icons.Outlined.Android, contentDescription = null, tint = palette.accent, modifier = Modifier.size(64.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(info.label, style = MaterialTheme.typography.titleLarge, color = palette.inkPrimary)
                        Text(info.packageName, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
                        Text(
                            "Version ${info.versionName ?: "?"} (${info.versionCode})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.inkPrimary,
                        )
                    }
                }
                Column(modifier = Modifier.padding(top = AetherSpacing.md), verticalArrangement = Arrangement.spacedBy(AetherSpacing.xs)) {
                    blocker?.let { Warning(it) }
                    AetherButton(onClick = onInstall, enabled = blocker == null && !installing, modifier = Modifier.fillMaxWidth()) {
                        Text(if (installing) "Starting…" else action)
                    }
                }
            }
        }
        item(key = "details") {
            AetherCard {
                Detail("Installed", installed?.let { "Version ${it.versionName ?: "?"} (${it.versionCode})" } ?: "Not installed")
                Detail("Needs", if (info.minSdk > 0) ApkInfoReader.androidVersion(info.minSdk) else "Unknown")
                Detail("Built for", ApkInfoReader.androidVersion(info.targetSdk))
                Detail("Size", FileFormatters.formatBytes(entry.sizeBytes))
                Detail("Signer (SHA-256)", info.signerSha256.firstOrNull()?.chunked(2)?.joinToString(":")?.uppercase() ?: "Not signed")
            }
        }
        if (info.permissions.isEmpty()) {
            item(key = "no-perms") { Detail("Permissions", "None") }
        }
        if (sensitive.isNotEmpty()) {
            item(key = "sensitive-header") {
                AetherSectionHeader("Sensitive permissions (${sensitive.size})", modifier = Modifier.semantics { heading() })
            }
            items(sensitive, key = { "s-$it" }) { PermissionRow(it, highlight = true) }
        }
        if (other.isNotEmpty()) {
            item(key = "other-header") {
                AetherSectionHeader("Other permissions (${other.size})", modifier = Modifier.semantics { heading() })
            }
            items(other, key = { "o-$it" }) { PermissionRow(it, highlight = false) }
        }
    }
}

@Composable
private fun Warning(text: String) {
    val palette = AetherTheme.palette
    Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs), verticalAlignment = Alignment.Top) {
        Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = palette.warmAccent, modifier = Modifier.size(18.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary)
    }
}

@Composable
private fun Detail(label: String, value: String) {
    val palette = AetherTheme.palette
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(AetherSpacing.md)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = palette.inkSecondary)
        Text(value, style = MaterialTheme.typography.bodySmall, color = palette.inkPrimary, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PermissionRow(permission: String, highlight: Boolean) {
    val palette = AetherTheme.palette
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = AetherSpacing.xs, vertical = 2.dp)) {
        Text(
            ApkInfoReader.permissionLabel(permission),
            style = MaterialTheme.typography.bodyMedium,
            color = if (highlight) palette.warmAccent else palette.inkPrimary,
        )
        if (permission.startsWith("android.permission.")) {
            Text(permission, style = MaterialTheme.typography.labelSmall, color = palette.inkMuted)
        }
    }
}
