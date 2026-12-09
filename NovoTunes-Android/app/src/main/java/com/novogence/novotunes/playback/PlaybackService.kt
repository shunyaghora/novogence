package com.novogence.novotunes.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.novogence.novotunes.MainActivity
import com.novogence.novotunes.NovoTunesApplication

/**
 * Background Media3 MediaSessionService providing Android media notification controls,
 * lockscreen artwork/metadata, and Bluetooth/headset transport button support.
 *
 * Lifecycle is managed cleanly by Media3 via MediaController binding (never manual startForegroundService).
 */
class PlaybackService : MediaSessionService() {
    private var mediaSession: MediaSession? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val app = application as NovoTunesApplication
        val engine = app.audioEngine

        val forwardingPlayer = object : ForwardingPlayer(engine.exoPlayer) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .addAll(
                        COMMAND_SEEK_TO_NEXT,
                        COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                        COMMAND_SEEK_TO_PREVIOUS,
                        COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
                    )
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    COMMAND_SEEK_TO_NEXT,
                    COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    COMMAND_SEEK_TO_PREVIOUS,
                    COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun hasNextMediaItem(): Boolean = engine.state.value.currentTrack != null

            override fun hasPreviousMediaItem(): Boolean = engine.state.value.currentTrack != null

            override fun seekToNext() {
                engine.nextTrack(automatic = false)
            }

            override fun seekToNextMediaItem() {
                engine.nextTrack(automatic = false)
            }

            override fun seekToPrevious() {
                engine.previousTrack()
            }

            override fun seekToPreviousMediaItem() {
                engine.previousTrack()
            }
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivity = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSession.Builder(this, forwardingPlayer)
            .setSessionActivity(sessionActivity)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        try {
            (application as? NovoTunesApplication)?.audioEngine?.savePlaybackStateBlocking()
            val player = mediaSession?.player
            if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
                stopSelf()
            }
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        try {
            (application as? NovoTunesApplication)?.audioEngine?.savePlaybackStateBlocking()
            mediaSession?.release()
        } catch (_: Throwable) {
        }
        mediaSession = null
        super.onDestroy()
    }
}
