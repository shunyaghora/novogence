package com.novogence.novotunes.playback

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.PlaybackQueue
import com.novogence.novotunes.data.models.RepeatMode
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.data.storage.SecretStore
import com.novogence.novotunes.services.MetadataExtractor
import com.novogence.novotunes.services.SftpService
import com.novogence.novotunes.services.SmbService
import com.novogence.novotunes.services.WebDAVService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

data class PlayerUiState(
    val queue: PlaybackQueue = PlaybackQueue(),
    val isPlaying: Boolean = false,
    val isLoadingTrack: Boolean = false,
    val currentTimeSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val volume: Float = 1.0f,
    val isMuted: Boolean = false,
    val currentArtwork: Bitmap? = null,
    val lastPlaybackError: String? = null
) {
    val currentTrack: Track? get() = queue.currentTrack
}

class AudioPlayerEngine(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val secretStore: SecretStore,
    private val smbService: SmbService,
    private val sftpService: SftpService,
    private val webDAVService: WebDAVService,
    private val metadataExtractor: MetadataExtractor,
    initialShuffle: Boolean = false,
    initialRepeat: RepeatMode = RepeatMode.OFF,
    initialVolume: Double = 1.0,
    private val sourceLookup: (String) -> MusicSource?
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(
        PlayerUiState(
            queue = PlaybackQueue(shuffleEnabled = initialShuffle, repeatMode = initialRepeat),
            volume = initialVolume.toFloat().coerceIn(0f, 1f)
        )
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    var onTrackMetadataUpdated: ((Track) -> Unit)? = null
    var onPlaybackPreferencesChanged: (() -> Unit)? = null

    private var loadJob: Job? = null
    private var prefetchJob: Job? = null
    private var tickerJob: Job? = null

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    init {
        exoPlayer.volume = _state.value.volume
        exoPlayer.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(isPlaying = isPlaying) }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_READY -> {
                        val durMs = exoPlayer.duration
                        if (durMs != C.TIME_UNSET && durMs > 0) {
                            _state.update {
                                it.copy(
                                    durationSeconds = durMs / 1000.0,
                                    isLoadingTrack = false
                                )
                            }
                        } else {
                            _state.update { it.copy(isLoadingTrack = false) }
                        }
                    }

                    Player.STATE_BUFFERING -> {
                        _state.update { it.copy(isLoadingTrack = true) }
                    }

                    Player.STATE_ENDED -> {
                        nextTrack(automatic = true)
                    }

                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val title = _state.value.currentTrack?.title ?: "track"
                _state.update {
                    it.copy(
                        isPlaying = false,
                        isLoadingTrack = false,
                        lastPlaybackError = "Playback failed for \"$title\": ${error.localizedMessage ?: error.errorCodeName}"
                    )
                }
            }
        })

        startPositionTicker()
    }

    private fun startPositionTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                val player = exoPlayer
                if (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING) {
                    val posSec = (player.currentPosition.coerceAtLeast(0L)) / 1000.0
                    val durMs = player.duration
                    val durSec = if (durMs != C.TIME_UNSET && durMs > 0) durMs / 1000.0 else _state.value.durationSeconds
                    _state.update { current ->
                        if (kotlin.math.abs(current.currentTimeSeconds - posSec) > 0.05 ||
                            kotlin.math.abs(current.durationSeconds - durSec) > 0.25
                        ) {
                            current.copy(currentTimeSeconds = posSec, durationSeconds = durSec)
                        } else {
                            current
                        }
                    }
                }
                delay(250L)
            }
        }
    }

    private fun ensurePlaybackServiceStarted() {
        try {
            val intent = Intent(context, PlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        } catch (_: Exception) {
            // Foreground service may be restricted if called from background; playback still continues in-process
        }
    }

    fun play(tracks: List<Track>, startingAtTrackId: String? = null) {
        val updatedQueue = _state.value.queue.withQueue(tracks, startingAtTrackId)
        _state.update { it.copy(queue = updatedQueue) }
        val track = updatedQueue.currentTrack ?: return
        startLoadingAndPlaying(track)
    }

    fun jumpToQueueTrack(trackId: String) {
        val (updatedQueue, track) = _state.value.queue.jumpTo(trackId)
        _state.update { it.copy(queue = updatedQueue) }
        if (track != null) {
            startLoadingAndPlaying(track)
        }
    }

    fun togglePlayPause() {
        if (_state.value.currentTrack == null) return
        if (exoPlayer.isPlaying) {
            pause()
        } else {
            resume()
        }
    }

    fun pause() {
        exoPlayer.pause()
        _state.update { it.copy(isPlaying = false) }
    }

    fun resume() {
        if (_state.value.currentTrack == null) return
        ensurePlaybackServiceStarted()
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0)
        }
        exoPlayer.play()
        _state.update { it.copy(isPlaying = true) }
    }

    fun stop() {
        loadJob?.cancel()
        prefetchJob?.cancel()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        _state.update {
            it.copy(
                isPlaying = false,
                isLoadingTrack = false,
                currentTimeSeconds = 0.0,
                durationSeconds = 0.0,
                currentArtwork = null
            )
        }
    }

    fun clearQueue() {
        stop()
        _state.update { it.copy(queue = it.queue.cleared()) }
    }

    fun nextTrack(automatic: Boolean = false) {
        val currentState = _state.value
        if (automatic && currentState.queue.repeatMode == RepeatMode.ONE && currentState.currentTrack != null) {
            seekTo(0.0)
            exoPlayer.play()
            _state.update { it.copy(isPlaying = true) }
            return
        }

        val (updatedQueue, next) = currentState.queue.advanceNext(automatic = automatic)
        _state.update { it.copy(queue = updatedQueue) }
        if (next != null) {
            startLoadingAndPlaying(next)
        } else {
            exoPlayer.pause()
            _state.update { it.copy(isPlaying = false, currentTimeSeconds = 0.0) }
        }
    }

    fun previousTrack() {
        val currentSec = (exoPlayer.currentPosition.coerceAtLeast(0L)) / 1000.0
        if (currentSec > 3.0) {
            seekTo(0.0)
            return
        }
        val (updatedQueue, prev) = _state.value.queue.movePrevious()
        _state.update { it.copy(queue = updatedQueue) }
        if (prev != null) {
            startLoadingAndPlaying(prev)
        }
    }

    fun seekTo(seconds: Double) {
        val dur = _state.value.durationSeconds.coerceAtLeast(0.0)
        val clamped = if (dur > 0.0) seconds.coerceIn(0.0, dur) else seconds.coerceAtLeast(0.0)
        exoPlayer.seekTo((clamped * 1000.0).toLong())
        _state.update { it.copy(currentTimeSeconds = clamped) }
    }

    fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        val muted = _state.value.isMuted
        exoPlayer.volume = if (muted) 0f else clamped
        _state.update { it.copy(volume = clamped) }
        onPlaybackPreferencesChanged?.invoke()
    }

    fun toggleMute() {
        val newMuted = !_state.value.isMuted
        exoPlayer.volume = if (newMuted) 0f else _state.value.volume
        _state.update { it.copy(isMuted = newMuted) }
    }

    fun toggleShuffle() {
        val updated = _state.value.queue.withShuffle(!_state.value.queue.shuffleEnabled)
        _state.update { it.copy(queue = updated) }
        onPlaybackPreferencesChanged?.invoke()
        schedulePrefetchForNextTrack()
    }

    fun cycleRepeatMode() {
        val updated = _state.value.queue.withNextRepeatMode()
        _state.update { it.copy(queue = updated) }
        onPlaybackPreferencesChanged?.invoke()
        schedulePrefetchForNextTrack()
    }

    fun enqueueNext(track: Track) {
        val wasEmpty = _state.value.currentTrack == null
        val updated = _state.value.queue.withEnqueuedNext(track)
        _state.update { it.copy(queue = updated) }
        if (wasEmpty) {
            updated.currentTrack?.let { startLoadingAndPlaying(it) }
        } else {
            schedulePrefetchForNextTrack()
        }
    }

    fun appendToQueue(track: Track) {
        val wasEmpty = _state.value.currentTrack == null
        val updated = _state.value.queue.withAppended(track)
        _state.update { it.copy(queue = updated) }
        if (wasEmpty) {
            updated.currentTrack?.let { startLoadingAndPlaying(it) }
        }
    }

    fun dismissError() {
        _state.update { it.copy(lastPlaybackError = null) }
    }

    @OptIn(UnstableApi::class)
    private fun startLoadingAndPlaying(track: Track) {
        loadJob?.cancel()
        ensurePlaybackServiceStarted()

        _state.update {
            it.copy(
                lastPlaybackError = null,
                isLoadingTrack = true,
                currentTimeSeconds = 0.0,
                durationSeconds = track.durationSeconds ?: 0.0,
                currentArtwork = null
            )
        }

        loadJob = scope.launch {
            try {
                // Quick local folder artwork preview before full extraction
                val initialArtBytes = withContext(Dispatchers.IO) {
                    metadataExtractor.loadLocalFolderArtwork(track.folderArtworkUri)
                }
                if (initialArtBytes != null) {
                    decodeBitmap(initialArtBytes)?.let { bmp ->
                        _state.update { it.copy(currentArtwork = bmp) }
                    }
                }

                val resolved = resolvePlayableAsset(track)
                val mediaMeta = buildMediaMetadata(track, initialArtBytes)
                val mediaItem = MediaItem.Builder()
                    .setMediaId(track.id)
                    .setUri(resolved.uri)
                    .setMediaMetadata(mediaMeta)
                    .build()

                if (resolved.httpHeaders.isNotEmpty()) {
                    val dataSourceFactory = OkHttpDataSource.Factory(httpClient)
                        .setDefaultRequestProperties(resolved.httpHeaders)
                    val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory)
                        .createMediaSource(mediaItem)
                    exoPlayer.setMediaSource(mediaSource)
                } else {
                    exoPlayer.setMediaItem(mediaItem)
                }

                exoPlayer.volume = if (_state.value.isMuted) 0f else _state.value.volume
                exoPlayer.prepare()
                exoPlayer.play()

                // Async metadata + artwork extraction
                val extracted = metadataExtractor.extract(
                    track = track,
                    localFile = resolved.localFile,
                    contentUri = resolved.contentUri,
                    remoteUrl = resolved.remoteUrl,
                    httpHeaders = resolved.httpHeaders,
                    includeArtwork = true
                )

                val enriched = track.copy(
                    title = extracted.title ?: track.title,
                    artist = extracted.artist ?: track.artist,
                    album = extracted.album ?: track.album,
                    trackNumber = extracted.trackNumber ?: track.trackNumber,
                    durationSeconds = extracted.durationSeconds ?: track.durationSeconds
                )

                _state.update { current ->
                    current.copy(
                        queue = current.queue.withUpdatedTrack(enriched),
                        durationSeconds = enriched.durationSeconds ?: current.durationSeconds
                    )
                }
                onTrackMetadataUpdated?.invoke(enriched)

                var finalArtBytes = extracted.artworkBytes
                if (finalArtBytes == null && track.folderArtworkUri?.startsWith("http") == true) {
                    val source = sourceLookup(track.sourceId)
                    if (source != null) {
                        val pwd = secretStore.loadPassword(source.id)
                        finalArtBytes = webDAVService.fetchBytes(track.folderArtworkUri, source.username, pwd)
                    }
                }

                if (finalArtBytes != null) {
                    decodeBitmap(finalArtBytes)?.let { bmp ->
                        _state.update { it.copy(currentArtwork = bmp) }
                    }
                }

                // Update Media3 notification metadata with enriched title/artist/album/artwork
                val currentItem = exoPlayer.currentMediaItem
                if (currentItem != null && currentItem.mediaId == track.id) {
                    val updatedItem = currentItem.buildUpon()
                        .setMediaMetadata(buildMediaMetadata(enriched, finalArtBytes ?: initialArtBytes))
                        .build()
                    exoPlayer.replaceMediaItem(exoPlayer.currentMediaItemIndex, updatedItem)
                }

                schedulePrefetchForNextTrack()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isLoadingTrack = false,
                        isPlaying = false,
                        lastPlaybackError = "Could not play \"${track.title}\": ${e.localizedMessage ?: e.javaClass.simpleName}"
                    )
                }
            }
        }
    }

    private data class ResolvedAsset(
        val uri: Uri,
        val localFile: File? = null,
        val contentUri: Uri? = null,
        val remoteUrl: String? = null,
        val httpHeaders: Map<String, String> = emptyMap()
    )

    private suspend fun resolvePlayableAsset(track: Track): ResolvedAsset {
        return when (val loc = track.location) {
            is TrackLocation.LocalUri -> {
                val uri = Uri.parse(loc.uriString)
                ResolvedAsset(uri = uri, contentUri = uri)
            }

            is TrackLocation.LocalFile -> {
                val file = File(loc.path)
                ResolvedAsset(uri = Uri.fromFile(file), localFile = file)
            }

            is TrackLocation.Smb -> {
                val source = sourceLookup(loc.sourceId)
                    ?: throw IllegalStateException("Configured SMB source no longer exists.")
                val password = secretStore.loadPassword(source.id)
                val cached = smbService.ensureLocalCachedFile(source, loc.remotePath, password)
                ResolvedAsset(uri = Uri.fromFile(cached), localFile = cached)
            }

            is TrackLocation.Sftp -> {
                val source = sourceLookup(loc.sourceId)
                    ?: throw IllegalStateException("Configured SFTP source no longer exists.")
                val password = secretStore.loadPassword(source.id)
                val sshKey = secretStore.loadSshKey(source.id)
                val cached = sftpService.ensureLocalCachedFile(source, loc.remotePath, password, sshKey)
                ResolvedAsset(uri = Uri.fromFile(cached), localFile = cached)
            }

            is TrackLocation.WebDav -> {
                val source = sourceLookup(loc.sourceId)
                    ?: throw IllegalStateException("Configured WebDAV source no longer exists.")
                val password = secretStore.loadPassword(source.id)
                val headers = WebDAVService.authorizationHeaders(source.username, password)
                ResolvedAsset(
                    uri = Uri.parse(loc.remoteUrl),
                    remoteUrl = loc.remoteUrl,
                    httpHeaders = headers
                )
            }
        }
    }

    private fun schedulePrefetchForNextTrack() {
        prefetchJob?.cancel()
        val next = _state.value.queue.nextPrefetchTrack ?: return
        when (val loc = next.location) {
            is TrackLocation.Smb -> {
                val source = sourceLookup(loc.sourceId) ?: return
                prefetchJob = scope.launch(Dispatchers.IO) {
                    try {
                        val pwd = secretStore.loadPassword(source.id)
                        smbService.ensureLocalCachedFile(source, loc.remotePath, pwd)
                    } catch (_: Exception) {
                    }
                }
            }

            is TrackLocation.Sftp -> {
                val source = sourceLookup(loc.sourceId) ?: return
                prefetchJob = scope.launch(Dispatchers.IO) {
                    try {
                        val pwd = secretStore.loadPassword(source.id)
                        val key = secretStore.loadSshKey(source.id)
                        sftpService.ensureLocalCachedFile(source, loc.remotePath, pwd, key)
                    } catch (_: Exception) {
                    }
                }
            }

            is TrackLocation.LocalUri,
            is TrackLocation.LocalFile,
            is TrackLocation.WebDav -> Unit
        }
    }

    private fun buildMediaMetadata(track: Track, artworkBytes: ByteArray?): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist.ifEmpty { track.sourceName })
            .setAlbumTitle(track.album)
        if (artworkBytes != null && artworkBytes.isNotEmpty()) {
            builder.setArtworkData(artworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
        return builder.build()
    }

    private suspend fun decodeBitmap(bytes: ByteArray): Bitmap? = withContext(Dispatchers.Default) {
        try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }

    fun release() {
        loadJob?.cancel()
        prefetchJob?.cancel()
        tickerJob?.cancel()
        exoPlayer.release()
    }
}
