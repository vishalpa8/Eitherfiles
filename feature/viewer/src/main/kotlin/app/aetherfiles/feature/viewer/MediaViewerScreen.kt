package app.aetherfiles.feature.viewer

import android.content.ComponentName
import android.view.View
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.media3.ui.PlayerView
import app.aetherfiles.core.designsystem.components.AetherButton
import app.aetherfiles.core.designsystem.components.AetherErrorState
import app.aetherfiles.core.designsystem.components.AetherSystemBarsHidden
import app.aetherfiles.core.designsystem.components.AetherTopBar
import app.aetherfiles.core.designsystem.theme.AetherSpacing
import app.aetherfiles.core.designsystem.theme.AetherTheme
import app.aetherfiles.core.model.FileEntry
import app.aetherfiles.core.model.FileFormatters
import java.io.File

/**
 * Plays a video or audio file full screen through [MediaPlaybackService]. Video pauses when the app
 * leaves the screen; audio goes on with its notification. Leaving the viewer ends playback.
 */
@OptIn(UnstableApi::class)
@Composable
fun MediaViewerScreen(
    entry: FileEntry,
    onBack: () -> Unit,
    onOpenExternal: ((FileEntry) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val palette = AetherTheme.palette
    val isVideo = remember(entry) { ViewerRouter.isVideo(entry) }
    val isStream = entry.reference.providerId == ViewerRouter.STREAM_PROVIDER_ID
    val positions = remember { PlaybackPositions(context.applicationContext) }
    val positionKey = remember(entry) { PlaybackPositions.keyOf(entry.reference.id, entry.sizeBytes, entry.lastModifiedEpochMs) }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    var error by remember(entry.reference.id) { mutableStateOf<String?>(null) }
    var chromeVisible by remember { mutableStateOf(true) }

    // Each app window has its own viewer but they share one player; a window only touches its own item.
    val mediaId = remember(entry) { "${entry.reference.id}#${System.nanoTime()}" }
    fun owns(player: Player) = player.currentMediaItem?.mediaId == mediaId

    fun savePosition(player: Player) {
        if (owns(player)) positions.save(positionKey, player.currentPosition, player.duration)
    }

    DisposableEffect(entry.reference.id) {
        val token = SessionToken(context, ComponentName(context, MediaPlaybackService::class.java))
        val future = MediaController.Builder(context, token).buildAsync()
        var connected: MediaController? = null
        val listener = object : Player.Listener {
            override fun onPlayerError(e: PlaybackException) {
                if (connected?.let(::owns) == true) error = playbackErrorMessage(e.errorCode)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) connected?.let(::savePosition)
            }
        }
        future.addListener(
            {
                val c = runCatching { future.get() }.getOrNull()
                if (c == null) {
                    error = "The player couldn't start."
                    return@addListener
                }
                connected = c
                val uri = if (isStream) entry.reference.id.toUri() else File(entry.reference.id).toUri()
                val item = MediaItem.Builder()
                    .setMediaId(mediaId)
                    .setUri(uri)
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(entry.name).setDisplayTitle(entry.name).build())
                    .build()
                c.addListener(listener)
                c.setMediaItem(item, positions.positionFor(positionKey))
                c.prepare()
                c.play()
                controller = c
            },
            ContextCompat.getMainExecutor(context),
        )
        onDispose {
            connected?.let { c ->
                c.removeListener(listener)
                if (owns(c)) {
                    savePosition(c)
                    c.stop()
                    c.clearMediaItems()
                }
            }
            controller = null
            MediaController.releaseFuture(future)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, isVideo) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                controller?.takeIf(::owns)?.let { c ->
                    savePosition(c)
                    if (isVideo) c.pause()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    AetherSystemBarsHidden(hidden = isVideo && !chromeVisible && error == null)

    // Dark for audio too: the player's controls are white.
    Box(modifier = modifier.fillMaxSize().background(Color.Black)) {
        if (!isVideo) {
            Column(
                // Above the play button, which sits at the centre.
                modifier = Modifier.align(Alignment.Center).padding(bottom = 360.dp, start = AetherSpacing.lg, end = AetherSpacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.sm),
            ) {
                Icon(Icons.Outlined.MusicNote, contentDescription = null, tint = palette.accent, modifier = Modifier.size(96.dp))
                Text(entry.name, style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.Center)
            }
        }
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    setShowNextButton(false)
                    setShowPreviousButton(false)
                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                    if (isVideo) {
                        setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { chromeVisible = it == View.VISIBLE })
                    } else {
                        // Audio keeps its controls; album art, when the file has it, covers the note.
                        controllerShowTimeoutMs = 0
                        controllerHideOnTouch = false
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        // A SurfaceView cuts a black hole through the window even with nothing to draw.
                        videoSurfaceView?.visibility = View.GONE
                    }
                    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                        (view as PlayerView).keepControlsClearOfSystemBars()
                        insets
                    }
                    doOnAttach { keepControlsClearOfSystemBars() }
                }
            },
            update = { view ->
                view.player = controller
                if (!isVideo && controller != null) view.showController()
            },
            onRelease = { view -> view.player = null },
            modifier = Modifier.fillMaxSize(),
        )
        // The screen stays on only while a video is actually playing.
        val c = controller
        if (isVideo && c != null) KeepScreenOnWhilePlaying(c)

        error?.let { message ->
            Column(
                modifier = Modifier.align(Alignment.Center).background(palette.canvas).padding(AetherSpacing.lg),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AetherSpacing.md),
            ) {
                AetherErrorState(title = "Can't play this file", message = message)
                if (onOpenExternal != null && !isStream) {
                    AetherButton(onClick = { onOpenExternal(entry) }) { Text("Open with another app") }
                }
            }
        }

        AnimatedVisibility(
            visible = chromeVisible || !isVideo || error != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            AetherTopBar(
                title = entry.name,
                subtitle = if (entry.sizeBytes > 0) FileFormatters.formatBytes(entry.sizeBytes) else null,
                onBack = onBack,
                modifier = Modifier
                    .background(palette.surfacePrimary)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            )
        }
    }
}

/** The video stays full-bleed; only the seek bar and buttons move out from under the navigation bar and cutout. */
private fun PlayerView.keepControlsClearOfSystemBars() {
    val types = WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
    // Measured as if shown, so the controls don't jump when the bars come and go.
    val bars = ViewCompat.getRootWindowInsets(this)?.getInsetsIgnoringVisibility(types) ?: return
    findViewById<View>(androidx.media3.ui.R.id.exo_controller)?.setPadding(bars.left, 0, bars.right, bars.bottom)
}

@Composable
private fun KeepScreenOnWhilePlaying(player: Player) {
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(player, view) {
        view.keepScreenOn = player.isPlaying
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                view.keepScreenOn = isPlaying
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            view.keepScreenOn = false
        }
    }
}

/** What went wrong, in words, from a Media3 [PlaybackException] error code. */
internal fun playbackErrorMessage(code: Int): String = when (code) {
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    -> "This phone can't decode the video or audio in this file."
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    -> "The file is damaged, or in a format the player can't read."
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "The file isn't there any more."
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    -> "The file couldn't be read."
    PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
    -> "This file is copy-protected."
    else -> "Couldn't play this file."
}
