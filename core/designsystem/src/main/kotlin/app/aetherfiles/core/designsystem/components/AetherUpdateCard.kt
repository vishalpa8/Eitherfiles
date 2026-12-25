package app.aetherfiles.core.designsystem.components

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.AppUpdateState

/**
 * The app update card, worded from [state]. [title] names the installed version where the card is
 * always shown; [onLater] dismisses an offer and [onCheck] looks for a new release.
 */
@Composable
fun AetherUpdateCard(
    state: AppUpdateState,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    onLater: (() -> Unit)? = null,
    onCheck: (() -> Unit)? = null,
) {
    val palette = AetherTheme.palette
    AetherCard(elevated = title == null, modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title ?: when (state) {
                        is AppUpdateState.Available -> "Update available"
                        is AppUpdateState.Error -> "Update didn't finish"
                        else -> "Updating Aether Files"
                    },
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.inkPrimary,
                )
                Text(
                    text = when (state) {
                        AppUpdateState.Idle -> "Local-first file manager for Android."
                        AppUpdateState.Checking -> "Checking for updates…"
                        AppUpdateState.UpToDate -> "You're on the latest version."
                        is AppUpdateState.Available -> "Version ${state.info.version} is ready to install."
                        is AppUpdateState.Downloading -> "Downloading v${state.info.version} · ${(state.progress * 100).toInt()}%"
                        is AppUpdateState.Installing -> "Installing v${state.info.version}…"
                        is AppUpdateState.Error -> state.message
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state is AppUpdateState.Error) palette.destructive else palette.inkSecondary,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xxs), verticalAlignment = Alignment.CenterVertically) {
                when (state) {
                    is AppUpdateState.Available -> {
                        onLater?.let { AetherCancelButton(onClick = it, label = "Later") }
                        AetherButton(onClick = onInstall) { Text("Update") }
                    }
                    is AppUpdateState.Error -> when {
                        state.retryInfo != null -> {
                            onLater?.let { AetherCancelButton(onClick = it, label = "Later") }
                            AetherButton(onClick = onInstall) { Text("Try again") }
                        }
                        onCheck != null -> CheckButton("Check again", onCheck)
                    }
                    AppUpdateState.Idle, AppUpdateState.UpToDate -> onCheck?.let { CheckButton("Check for updates", it) }
                    AppUpdateState.Checking, is AppUpdateState.Downloading, is AppUpdateState.Installing -> Unit
                }
            }
        }
        if (state is AppUpdateState.Available && state.info.notes.isNotBlank()) {
            Spacer(modifier = Modifier.height(AetherSpacing.xxs))
            Text(
                text = state.info.notes,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when (state) {
            is AppUpdateState.Downloading -> {
                Spacer(modifier = Modifier.height(AetherSpacing.xs))
                AetherProgressBar(fraction = state.progress)
            }
            is AppUpdateState.Installing -> {
                Spacer(modifier = Modifier.height(AetherSpacing.xs))
                AetherProgressBar(fraction = null)
            }
            else -> Unit
        }
    }
}

/** An action that installs the downloaded update, asking for the install-unknown-apps permission first if needed. */
@Composable
fun rememberUpdateInstaller(canInstall: () -> Boolean, install: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (canInstall()) install()
    }
    return remember(context, launcher, canInstall, install) {
        {
            if (canInstall()) {
                install()
            } else {
                launcher.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.fromParts("package", context.packageName, null)))
            }
        }
    }
}

@Composable
private fun CheckButton(label: String, onClick: () -> Unit) {
    AetherTextButton(onClick = onClick) { Text(label, color = AetherTheme.palette.accent) }
}
