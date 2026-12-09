package com.novogence.novotunes.playback

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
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
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.novogence.novotunes.data.models.LastPlaybackState
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.PlaybackQueue
import com.novogence.novotunes.data.models.RepeatMode
import com.novogence.novotunes.data.models.SavedTrack
import com.novogence.novotunes.data.models.SleepTimerCalculator
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.data.storage.PlaybackStateStore
import com.novogence.novotunes.data.storage.SecretStore
import com.novogence.novotunes.services.MetadataExtractor
import com.novogence.novotunes.services.SftpService
import com.novogence.novotunes.services.SmbService
import com.novogence.novotunes.services.WebDAVService
import kotlinx.coroutines.CancellationException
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
    val autoTrackAdvance: Boolean = true,
    val sleepTimerRemainingSeconds: Long? = null,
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
    private val playbackStateStore: PlaybackStateStore,
    initialShuffle: Boolean = false,
    initialRepeat: RepeatMode = RepeatMode.OFF,
    initialVolume: Double = 1.0,
    initialAutoTrackAdvance: Boolean = true,
    private val sourceLookup: (String) -> MusicSource?
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(
        PlayerUiState(
            queue = PlaybackQueue(shuffleEnabled = initialShuffle, repeatMode = initialRepeat),
            volume = initialVolume.toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f,
            autoTrackAdvance = initialAutoTrackAdvance
        )
    )
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    @Volatile
    var onTrackMetadataUpdated: ((Track) -> Unit)? = null

    @Volatile
    var onPlaybackPreferencesChanged: (() -> Unit)? = null

    private var loadJob: Job? = null
    private var prefetchJob: Job? = null
    private var tickerJob: Job? = null
    private var sleepTimerJob: Job? = null
    private var sleepTimerEndElapsedMs: Long? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null

    @Volatile
    private var activeSelectionFolderNodeId: String? = null

    @Volatile
    var restoredSelectionFolderNodeId: String? = null
        private set

    private var restoredPendingRemoteLoad: Boolean = false
    private var restoredSingleTrackId: String? = null
    private var lastPersistElapsedMs: Long = 0L
    private var lastPersistedTrackId: String? = null
    private var lastPersistedTimeSec: Double = -1.0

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
        restoreSavedPlaybackState()
    }

    fun setActiveSelectionFolderNodeId(nodeId: String?) {
        activeSelectionFolderNodeId = nodeId
    }

    private fun restoreSavedPlaybackState() {
        val saved = playbackStateStore.load() ?: return
        val track = saved.track.toTrack()
        val rawPos = saved.positionSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val dur = track.durationSeconds?.takeIf { it.isFinite() && it > 0.0 }
        val clampedPos = if (dur != null) rawPos.coerceIn(0.0, dur) else rawPos

        activeSelectionFolderNodeId = saved.selectionFolderNodeId
        restoredSelectionFolderNodeId = saved.selectionFolderNodeId
        restoredSingleTrackId = track.id

        val restoredQueue = _state.value.queue.withQueue(listOf(track), startingAtTrackId = track.id)
        _state.update {
            it.copy(
                queue = restoredQueue,
                isPlaying = false,
                isLoadingTrack = false,
                currentTimeSeconds = clampedPos,
                durationSeconds = dur ?: 0.0
            )
        }

        if (track.location.isRemote) {
            restoredPendingRemoteLoad = true
        } else {
            startLoadingAndPlaying(
                track = track,
                startPositionSeconds = clampedPos,
                autoPlay = false,
                silentOnError = true
            )
        }
    }

    /**
     * When the library finishes scanning after app restart, silently expands a restored
     * single-track queue into the full folder/selection queue without restarting playback
     * or altering the restored timestamp.
     */
    fun hydrateRestoredQueue(tracks: List<Track>) {
        scope.launch {
            val targetId = restoredSingleTrackId ?: return@launch
            val current = _state.value
            if (current.queue.items.size != 1 || current.currentTrack?.id != targetId) {
                restoredSingleTrackId = null
                return@launch
            }
            if (tracks.size <= 1 || tracks.none { it.id == targetId }) return@launch

            val hydrated = current.queue.withQueue(tracks, startingAtTrackId = targetId)
            val currentTrack = current.currentTrack
            val finalQueue = if (currentTrack != null) hydrated.withUpdatedTrack(currentTrack) else hydrated
            restoredSingleTrackId = null
            _state.update { it.copy(queue = finalQueue) }
            schedulePrefetchForNextTrack()
        }
    }

    private fun buildCurrentPlaybackSnapshot(): LastPlaybackState? {
        val currentState = _state.value
        val track = currentState.currentTrack ?: return null
        val livePos = if (!restoredPendingRemoteLoad &&
            exoPlayer.mediaItemCount > 0 &&
            (exoPlayer.playbackState == Player.STATE_READY || exoPlayer.playbackState == Player.STATE_BUFFERING)
        ) {
            (exoPlayer.currentPosition.coerceAtLeast(0L)) / 1000.0
        } else {
            currentState.currentTimeSeconds
        }
        val safePos = livePos.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val enrichedTrack = if (currentState.durationSeconds.isFinite() && currentState.durationSeconds > 0.0 &&
            (track.durationSeconds == null || track.durationSeconds <= 0.0)
        ) {
            track.copy(durationSeconds = currentState.durationSeconds)
        } else {
            track
        }
        return LastPlaybackState(
            track = SavedTrack.from(enrichedTrack),
            positionSeconds = safePos,
            selectionFolderNodeId = activeSelectionFolderNodeId
        )
    }

    private fun persistPlaybackStateAsync(force: Boolean) {
        val snapshot = buildCurrentPlaybackSnapshot() ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force &&
            snapshot.track.id == lastPersistedTrackId &&
            kotlin.math.abs(snapshot.positionSeconds - lastPersistedTimeSec) < 2.0 &&
            now - lastPersistElapsedMs < 5_000L
        ) {
            return
        }
        lastPersistElapsedMs = now
        lastPersistedTrackId = snapshot.track.id
        lastPersistedTimeSec = snapshot.positionSeconds
        scope.launch(Dispatchers.IO) {
            playbackStateStore.save(snapshot)
        }
    }

    /**
     * Synchronously persists the current track and timestamp. Call from Activity.onStop()
     * and Service.onTaskRemoved() so the state is guaranteed written before process termination.
     */
    fun savePlaybackStateBlocking() {
        val snapshot = try {
            buildCurrentPlaybackSnapshot()
        } catch (_: Throwable) {
            val s = _state.value
            val t = s.currentTrack ?: return
            LastPlaybackState(
                track = SavedTrack.from(t),
                positionSeconds = s.currentTimeSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                selectionFolderNodeId = activeSelectionFolderNodeId
            )
        } ?: return
        lastPersistElapsedMs = SystemClock.elapsedRealtime()
        lastPersistedTrackId = snapshot.track.id
        lastPersistedTimeSec = snapshot.positionSeconds
        playbackStateStore.save(snapshot)
    }

    /**
     * Binds to PlaybackService using Media3's MediaController so MediaSessionService
     * automatically manages its foreground notification lifecycle without ever triggering
     * ForegroundServiceDidNotStartInTimeException.
     */
    private fun ensureSessionConnected() {
        if (controllerFuture != null) return
        try {
            val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
            val future = MediaController.Builder(context, token).buildAsync()
            future.addListener(
                {
                    try {
                        future.get()
                    } catch (_: Throwable) {
                        controllerFuture = null
                    }
                },
                ContextCompat.getMainExecutor(context)
            )
            controllerFuture = future
        } catch (_: Throwable) {
            controllerFuture = null
        }
    }

    private fun startPositionTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (isActive) {
                try {
                    val player = exoPlayer
                    if (!restoredPendingRemoteLoad &&
                        player.mediaItemCount > 0 &&
                        (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
                    ) {
                        val posSec = (player.currentPosition.coerceAtLeast(0L)) / 1000.0
                        val durMs = player.duration
                        val durSec = if (durMs != C.TIME_UNSET && durMs > 0) {
                            durMs / 1000.0
                        } else {
                            _state.value.durationSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                        }
                        _state.update { current ->
                            if (kotlin.math.abs(current.currentTimeSeconds - posSec) > 0.05 ||
                                kotlin.math.abs(current.durationSeconds - durSec) > 0.25
                            ) {
                                current.copy(currentTimeSeconds = posSec, durationSeconds = durSec)
                            } else {
                                current
                            }
                        }
                        if (player.isPlaying) {
                            persistPlaybackStateAsync(force = false)
                        }
                    }
                } catch (_: Throwable) {
                }
                delay(250L)
            }
        }
    }

    fun play(tracks: List<Track>, startingAtTrackId: String? = null) {
        scope.launch {
            restoredSingleTrackId = null
            val updatedQueue = _state.value.queue.withQueue(tracks, startingAtTrackId)
            _state.update { it.copy(queue = updatedQueue) }
            val track = updatedQueue.currentTrack ?: return@launch
            startLoadingAndPlaying(track)
        }
    }

    fun jumpToQueueTrack(trackId: String) {
        scope.launch {
            val (updatedQueue, track) = _state.value.queue.jumpTo(trackId)
            _state.update { it.copy(queue = updatedQueue) }
            if (track != null) {
                startLoadingAndPlaying(track)
            }
        }
    }

    fun togglePlayPause() {
        scope.launch {
            if (_state.value.currentTrack == null) return@launch
            if (exoPlayer.isPlaying) {
                pauseInternal()
            } else {
                resumeInternal()
            }
        }
    }

    fun pause() {
        scope.launch { pauseInternal() }
    }

    private fun pauseInternal() {
        exoPlayer.pause()
        _state.update { it.copy(isPlaying = false) }
        persistPlaybackStateAsync(force = true)
    }

    fun resume() {
        scope.launch { resumeInternal() }
    }

    private fun resumeInternal() {
        val currentTrack = _state.value.currentTrack ?: return
        if (restoredPendingRemoteLoad || exoPlayer.mediaItemCount == 0) {
            restoredPendingRemoteLoad = false
            startLoadingAndPlaying(
                track = currentTrack,
                startPositionSeconds = _state.value.currentTimeSeconds,
                autoPlay = true,
                silentOnError = false
            )
            return
        }
        ensureSessionConnected()
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            exoPlayer.seekTo(0)
        }
        exoPlayer.play()
        _state.update { it.copy(isPlaying = true) }
    }

    fun stop() {
        scope.launch {
            stopInternal()
        }
    }

    private fun stopInternal() {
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
        scope.launch {
            restoredPendingRemoteLoad = false
            restoredSingleTrackId = null
            stopInternal()
            _state.update { it.copy(queue = it.queue.cleared()) }
            withContext(Dispatchers.IO) {
                playbackStateStore.clear()
            }
        }
    }

    fun nextTrack(automatic: Boolean = false) {
        scope.launch {
            val currentState = _state.value
            if (automatic && currentState.queue.repeatMode == RepeatMode.ONE && currentState.currentTrack != null) {
                seekToInternal(0.0)
                exoPlayer.play()
                _state.update { it.copy(isPlaying = true) }
                return@launch
            }

            if (automatic && !currentState.autoTrackAdvance) {
                exoPlayer.pause()
                exoPlayer.seekTo(0)
                _state.update { it.copy(isPlaying = false, currentTimeSeconds = 0.0) }
                persistPlaybackStateAsync(force = true)
                return@launch
            }

            val (updatedQueue, next) = currentState.queue.advanceNext(automatic = automatic)
            _state.update { it.copy(queue = updatedQueue) }
            if (next != null) {
                startLoadingAndPlaying(next)
            } else {
                exoPlayer.pause()
                _state.update { it.copy(isPlaying = false, currentTimeSeconds = 0.0) }
                persistPlaybackStateAsync(force = true)
            }
        }
    }

    fun setAutoTrackAdvance(enabled: Boolean) {
        scope.launch {
            if (_state.value.autoTrackAdvance == enabled) return@launch
            _state.update { it.copy(autoTrackAdvance = enabled) }
            onPlaybackPreferencesChanged?.invoke()
            if (enabled) {
                schedulePrefetchForNextTrack()
            }
        }
    }

    /**
     * Starts a one-time sleep timer that pauses playback after [durationMinutes]
     * and automatically disables itself once triggered.
     */
    fun startSleepTimer(durationMinutes: Int) {
        scope.launch {
            val now = SystemClock.elapsedRealtime()
            val endMs = SleepTimerCalculator.endTimeMillis(now, durationMinutes)
            startSleepTimerUntil(endMs)
        }
    }

    fun extendSleepTimer(extraMinutes: Int) {
        scope.launch {
            val now = SystemClock.elapsedRealtime()
            val baseEnd = sleepTimerEndElapsedMs?.takeIf { it > now } ?: now
            val maxEnd = SleepTimerCalculator.endTimeMillis(now, SleepTimerCalculator.MAX_MINUTES)
            val newEnd = (baseEnd + extraMinutes.coerceAtLeast(1) * 60_000L).coerceAtMost(maxEnd)
            startSleepTimerUntil(newEnd)
        }
    }

    fun cancelSleepTimer() {
        scope.launch {
            clearSleepTimerInternal()
        }
    }

    private fun startSleepTimerUntil(endElapsedMs: Long) {
        sleepTimerJob?.cancel()
        sleepTimerEndElapsedMs = endElapsedMs
        val initialRemaining = SleepTimerCalculator.remainingSeconds(endElapsedMs, SystemClock.elapsedRealtime())
        _state.update { it.copy(sleepTimerRemainingSeconds = initialRemaining) }

        sleepTimerJob = scope.launch {
            while (isActive) {
                val now = SystemClock.elapsedRealtime()
                val target = sleepTimerEndElapsedMs ?: break
                if (SleepTimerCalculator.isExpired(target, now)) {
                    pauseInternal()
                    clearSleepTimerInternal()
                    break
                }
                val remaining = SleepTimerCalculator.remainingSeconds(target, now)
                _state.update { current ->
                    if (current.sleepTimerRemainingSeconds != remaining) {
                        current.copy(sleepTimerRemainingSeconds = remaining)
                    } else {
                        current
                    }
                }
                delay(500L)
            }
        }
    }

    private fun clearSleepTimerInternal() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        sleepTimerEndElapsedMs = null
        _state.update { it.copy(sleepTimerRemainingSeconds = null) }
    }

    fun previousTrack() {
        scope.launch {
            val currentSec = (exoPlayer.currentPosition.coerceAtLeast(0L)) / 1000.0
            if (currentSec > 3.0) {
                seekToInternal(0.0)
                return@launch
            }
            val (updatedQueue, prev) = _state.value.queue.movePrevious()
            _state.update { it.copy(queue = updatedQueue) }
            if (prev != null) {
                startLoadingAndPlaying(prev)
            }
        }
    }

    fun seekTo(seconds: Double) {
        scope.launch { seekToInternal(seconds) }
    }

    private fun seekToInternal(seconds: Double) {
        val safeSec = seconds.takeIf { it.isFinite() } ?: 0.0
        val dur = _state.value.durationSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val clamped = if (dur > 0.0) safeSec.coerceIn(0.0, dur) else safeSec.coerceAtLeast(0.0)
        if (!restoredPendingRemoteLoad && exoPlayer.mediaItemCount > 0) {
            exoPlayer.seekTo((clamped * 1000.0).toLong())
        }
        _state.update { it.copy(currentTimeSeconds = clamped) }
        persistPlaybackStateAsync(force = true)
    }

    fun setVolume(volume: Float, persist: Boolean = true) {
        scope.launch {
            val clamped = volume.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
            val muted = _state.value.isMuted
            exoPlayer.volume = if (muted) 0f else clamped
            _state.update { it.copy(volume = clamped) }
            if (persist) {
                onPlaybackPreferencesChanged?.invoke()
            }
        }
    }

    fun persistPlaybackPreferences() {
        onPlaybackPreferencesChanged?.invoke()
    }

    fun toggleMute() {
        scope.launch {
            val newMuted = !_state.value.isMuted
            exoPlayer.volume = if (newMuted) 0f else _state.value.volume
            _state.update { it.copy(isMuted = newMuted) }
        }
    }

    fun toggleShuffle() {
        scope.launch {
            val updated = _state.value.queue.withShuffle(!_state.value.queue.shuffleEnabled)
            _state.update { it.copy(queue = updated) }
            onPlaybackPreferencesChanged?.invoke()
            schedulePrefetchForNextTrack()
        }
    }

    fun cycleRepeatMode() {
        scope.launch {
            val updated = _state.value.queue.withNextRepeatMode()
            _state.update { it.copy(queue = updated) }
            onPlaybackPreferencesChanged?.invoke()
            schedulePrefetchForNextTrack()
        }
    }

    fun enqueueNext(track: Track) {
        scope.launch {
            val wasEmpty = _state.value.currentTrack == null
            val updated = _state.value.queue.withEnqueuedNext(track)
            _state.update { it.copy(queue = updated) }
            if (wasEmpty) {
                updated.currentTrack?.let { startLoadingAndPlaying(it) }
            } else {
                schedulePrefetchForNextTrack()
            }
        }
    }

    fun appendToQueue(track: Track) {
        scope.launch {
            val wasEmpty = _state.value.currentTrack == null
            val updated = _state.value.queue.withAppended(track)
            _state.update { it.copy(queue = updated) }
            if (wasEmpty) {
                updated.currentTrack?.let { startLoadingAndPlaying(it) }
            }
        }
    }

    fun dismissError() {
        _state.update { it.copy(lastPlaybackError = null) }
    }

    @OptIn(UnstableApi::class)
    private fun startLoadingAndPlaying(
        track: Track,
        startPositionSeconds: Double = 0.0,
        autoPlay: Boolean = true,
        silentOnError: Boolean = false
    ) {
        loadJob?.cancel()
        restoredPendingRemoteLoad = false
        if (autoPlay) {
            ensureSessionConnected()
        }

        val initialDuration = track.durationSeconds?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeStartSec = startPositionSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val startPosMs = (safeStartSec * 1000.0).toLong()

        _state.update {
            it.copy(
                lastPlaybackError = null,
                isLoadingTrack = autoPlay,
                currentTimeSeconds = safeStartSec,
                durationSeconds = initialDuration,
                currentArtwork = null
            )
        }

        loadJob = scope.launch {
            try {
                val resolved = resolvePlayableAsset(track)

                // For local & cached remote files (LocalUri, LocalFile, SMB, SFTP), extract metadata
                // and scaled artwork upfront (~10-20ms) so MediaSession receives rich metadata on the
                // very first MediaItem without needing mid-playback replaceMediaItem().
                var activeTrack = track
                var uiArtwork: Bitmap? = null
                var notificationArtBytes: ByteArray? = null

                if (resolved.localFile != null || resolved.contentUri != null) {
                    val extracted = metadataExtractor.extract(
                        track = track,
                        localFile = resolved.localFile,
                        contentUri = resolved.contentUri,
                        includeArtwork = true
                    )
                    activeTrack = track.copy(
                        title = extracted.title ?: track.title,
                        artist = extracted.artist ?: track.artist,
                        album = extracted.album ?: track.album,
                        trackNumber = extracted.trackNumber ?: track.trackNumber,
                        durationSeconds = extracted.durationSeconds ?: track.durationSeconds
                    )
                    val artRaw = extracted.artworkBytes
                    if (artRaw != null) {
                        val (bmp, notifBytes) = withContext(Dispatchers.Default) {
                            MetadataExtractor.decodeScaledBitmap(artRaw, maxDimension = 512) to
                                MetadataExtractor.encodeNotificationArtwork(artRaw, maxDimension = 384)
                        }
                        uiArtwork = bmp
                        notificationArtBytes = notifBytes
                    }

                    _state.update { current ->
                        current.copy(
                            queue = current.queue.withUpdatedTrack(activeTrack),
                            durationSeconds = activeTrack.durationSeconds?.takeIf { it.isFinite() && it > 0.0 }
                                ?: current.durationSeconds,
                            currentArtwork = uiArtwork
                        )
                    }
                    if (activeTrack != track) {
                        onTrackMetadataUpdated?.invoke(activeTrack)
                    }
                }

                val mediaMeta = buildMediaMetadata(activeTrack, notificationArtBytes)
                val mediaItem = MediaItem.Builder()
                    .setMediaId(activeTrack.id)
                    .setUri(resolved.uri)
                    .setMediaMetadata(mediaMeta)
                    .build()

                if (resolved.httpHeaders.isNotEmpty()) {
                    val dataSourceFactory = OkHttpDataSource.Factory(httpClient)
                        .setDefaultRequestProperties(resolved.httpHeaders)
                    val mediaSource = ProgressiveMediaSource.Factory(dataSourceFactory)
                        .createMediaSource(mediaItem)
                    exoPlayer.setMediaSource(mediaSource, startPosMs)
                } else {
                    exoPlayer.setMediaItem(mediaItem, startPosMs)
                }

                exoPlayer.volume = if (_state.value.isMuted) 0f else _state.value.volume
                exoPlayer.playWhenReady = autoPlay
                exoPlayer.prepare()
                if (autoPlay) {
                    exoPlayer.play()
                }
                persistPlaybackStateAsync(force = true)

                // For WebDAV remote streams, enrich metadata & remote folder cover asynchronously
                // without calling replaceMediaItem() (which would restart the ProgressiveMediaSource stream).
                if (resolved.remoteUrl != null) {
                    val extracted = metadataExtractor.extract(
                        track = activeTrack,
                        remoteUrl = resolved.remoteUrl,
                        httpHeaders = resolved.httpHeaders,
                        includeArtwork = true
                    )
                    val enriched = activeTrack.copy(
                        title = extracted.title ?: activeTrack.title,
                        artist = extracted.artist ?: activeTrack.artist,
                        album = extracted.album ?: activeTrack.album,
                        trackNumber = extracted.trackNumber ?: activeTrack.trackNumber,
                        durationSeconds = extracted.durationSeconds ?: activeTrack.durationSeconds
                    )
                    var artRaw = extracted.artworkBytes
                    if (artRaw == null && track.folderArtworkUri?.startsWith("http") == true) {
                        val source = sourceLookup(track.sourceId)
                        if (source != null) {
                            val pwd = secretStore.loadPassword(source.id)
                            artRaw = webDAVService.fetchBytes(track.folderArtworkUri, source.username, pwd)
                        }
                    }
                    val bmp = artRaw?.let { bytes ->
                        withContext(Dispatchers.Default) {
                            MetadataExtractor.decodeScaledBitmap(bytes, maxDimension = 512)
                        }
                    }
                    _state.update { current ->
                        current.copy(
                            queue = current.queue.withUpdatedTrack(enriched),
                            durationSeconds = enriched.durationSeconds?.takeIf { it.isFinite() && it > 0.0 }
                                ?: current.durationSeconds,
                            currentArtwork = bmp ?: current.currentArtwork
                        )
                    }
                    if (enriched != activeTrack) {
                        onTrackMetadataUpdated?.invoke(enriched)
                    }
                }

                schedulePrefetchForNextTrack()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Throwable) {
                _state.update {
                    it.copy(
                        isLoadingTrack = false,
                        isPlaying = false,
                        lastPlaybackError = if (silentOnError) null
                        else "Could not play \"${track.title}\": ${e.localizedMessage ?: e.javaClass.simpleName}"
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
                    } catch (_: Throwable) {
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
                    } catch (_: Throwable) {
                    }
                }
            }

            is TrackLocation.LocalUri,
            is TrackLocation.LocalFile,
            is TrackLocation.WebDav -> Unit
        }
    }

    private fun buildMediaMetadata(track: Track, compactArtworkBytes: ByteArray?): MediaMetadata {
        val builder = MediaMetadata.Builder()
            .setTitle(track.title)
            .setArtist(track.artist.ifEmpty { track.sourceName })
            .setAlbumTitle(track.album)
        if (compactArtworkBytes != null && compactArtworkBytes.isNotEmpty()) {
            builder.setArtworkData(compactArtworkBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
        }
        return builder.build()
    }

    fun release() {
        loadJob?.cancel()
        prefetchJob?.cancel()
        tickerJob?.cancel()
        sleepTimerJob?.cancel()
        sleepTimerEndElapsedMs = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        exoPlayer.release()
    }
}
