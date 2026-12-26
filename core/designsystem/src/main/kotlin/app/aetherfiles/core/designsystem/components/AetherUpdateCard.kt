package app.aetherfiles.core.designsystem.components

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
                is AppUpdateState.Downloading -> if (state.progress >= 0f) {
                    "Downloading v${state.info.version} · ${(state.progress * 100).toInt()}%"
                } else {
                    "Downloading v${state.info.version}…"
                }
                is AppUpdateState.Installing -> "Installing v${state.info.version}…"
                is AppUpdateState.Error -> state.message
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (state is AppUpdateState.Error) palette.destructive else palette.inkSecondary,
        )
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
                AetherProgressBar(fraction = state.progress.takeIf { it >= 0f })
            }
            is AppUpdateState.Installing -> {
                Spacer(modifier = Modifier.height(AetherSpacing.xs))
                AetherProgressBar(fraction = null)
            }
            else -> Unit
        }
        val hasActions = when (state) {
            is AppUpdateState.Available -> true
            is AppUpdateState.Error -> state.retryInfo != null || onCheck != null
            AppUpdateState.Idle, AppUpdateState.UpToDate -> onCheck != null
            AppUpdateState.Checking, is AppUpdateState.Downloading, is AppUpdateState.Installing -> false
        }
        if (hasActions) {
            Spacer(modifier = Modifier.height(AetherSpacing.xs))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(AetherSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.xxs),
            ) {
                when (state) {
                    is AppUpdateState.Available -> {
                        AetherButton(onClick = onInstall) { Text("Update") }
                        onLater?.let { AetherCancelButton(onClick = it, label = "Later") }
                    }
                    is AppUpdateState.Error -> {
                        if (state.retryInfo != null) {
                            AetherButton(onClick = onInstall) { Text("Try again") }
                            onLater?.let { AetherCancelButton(onClick = it, label = "Later") }
                        }
                        if (onCheck != null) {
                            CheckButton("Check again", onCheck)
                        }
                    }
                    AppUpdateState.Idle, AppUpdateState.UpToDate -> {
                        onCheck?.let { CheckButton("Check for updates", it) }
                    }
                    AppUpdateState.Checking, is AppUpdateState.Downloading, is AppUpdateState.Installing -> Unit
                }
            }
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
                val intent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.fromParts("package", context.packageName, null),
                )
                try {
                    launcher.launch(intent)
                } catch (_: ActivityNotFoundException) {
                    runCatching { launcher.launch(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                }
            }
        }
    }
}

@Composable
private fun CheckButton(label: String, onClick: () -> Unit) {
    AetherTextButton(onClick = onClick) { Text(label, color = AetherTheme.palette.accent) }
}
