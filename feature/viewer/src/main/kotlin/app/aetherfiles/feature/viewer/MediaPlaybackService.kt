package app.aetherfiles.feature.viewer

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Owns the player while the media viewer is open, so audio keeps playing with the screen off and
 * shows the standard media notification (Media3 runs it in the foreground only while playing).
 */
class MediaPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            // Pauses for calls and other apps' audio, and when headphones are unplugged.
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // Keeps the CPU awake only while playing; local files need no Wi-Fi lock.
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                // Nothing left to play: once the viewer disconnects the service ends and the decoder is freed.
                if (player.playbackState == Player.STATE_IDLE && player.mediaItemCount == 0) stopSelf()
            }
        })
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { launch ->
            PendingIntent.getActivity(
                this,
                0,
                launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
        session = MediaSession.Builder(this, player)
            .setCallback(OwnAndSystemControllersOnly())
            .apply { open?.let(::setSessionActivity) }
            .build()
    }

    /**
     * The service is exported so the notification, lock screen and Bluetooth controls can reach it;
     * other apps can't connect, so they never learn which file is playing.
     */
    @OptIn(UnstableApi::class)
    private inner class OwnAndSystemControllersOnly : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            if (controller.packageName == packageName || controller.isTrusted) {
                MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            } else {
                MediaSession.ConnectionResult.reject()
            }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiping the app away ends playback instead of leaving a player running with no screen. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        session?.player?.let { player ->
            player.pause()
            player.stop()
        }
        stopSelf()
    }

    override fun onDestroy() {
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
