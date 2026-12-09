package com.novogence.novotunes.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novogence.novotunes.NovoTunesApplication
import com.novogence.novotunes.data.models.AppConfig
import com.novogence.novotunes.data.models.AudioFileSupport
import com.novogence.novotunes.data.models.FolderNode
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.SourceType
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.data.storage.RemoteCacheManager
import com.novogence.novotunes.playback.AudioPlayerEngine
import com.novogence.novotunes.playback.PlayerUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

sealed class SidebarSelection {
    data object AllTracks : SidebarSelection()
    data class Folder(val nodeId: String) : SidebarSelection()
}

sealed class SourceSyncState {
    data object Idle : SourceSyncState()
    data object Scanning : SourceSyncState()
    data class Ready(val trackCount: Int) : SourceSyncState()
    data class Error(val message: String) : SourceSyncState()
}

enum class TrackSortOption(val label: String) {
    FILENAME("File Order"),
    TITLE("Title"),
    ARTIST("Artist"),
    ALBUM("Album"),
    DURATION("Duration")
}

data class LibraryUiState(
    val config: AppConfig = AppConfig(),
    val sourceTrees: Map<String, FolderNode> = emptyMap(),
    val syncStates: Map<String, SourceSyncState> = emptyMap(),
    val selection: SidebarSelection = SidebarSelection.AllTracks,
    val includeSubfolders: Boolean = true,
    val searchQuery: String = "",
    val sortOption: TrackSortOption = TrackSortOption.FILENAME,
    val sortAscending: Boolean = true,
    val isScanningAny: Boolean = false,
    val cacheSizeLabel: String = "0 MB",
    val showingSettings: Boolean = false,
    val showingNowPlaying: Boolean = false,
    val showingQueueSheet: Boolean = false,
    val showingSleepTimerDialog: Boolean = false,
    val showingAddSourceDialog: Boolean = false,
    val addSourceInitialType: SourceType = SourceType.SMB,
    val editingSource: MusicSource? = null
) {
    val enabledSources: List<MusicSource>
        get() = config.sources.filter { it.isEnabled }

    val allTracks: List<Track>
        get() = enabledSources.flatMap { source ->
            sourceTrees[source.id]?.allTracksRecursive.orEmpty()
        }

    val selectedFolderNode: FolderNode?
        get() {
            val sel = selection as? SidebarSelection.Folder ?: return null
            for (tree in sourceTrees.values) {
                tree.findNode(sel.nodeId)?.let { return it }
            }
            return null
        }

    val currentHeaderTitle: String
        get() = when (selection) {
            is SidebarSelection.AllTracks -> "All Music"
            is SidebarSelection.Folder -> selectedFolderNode?.name ?: "Folder"
        }

    val currentHeaderSubtitle: String
        get() = when (selection) {
            is SidebarSelection.AllTracks -> {
                val count = enabledSources.size
                "$count configured ${if (count == 1) "source" else "sources"}"
            }

            is SidebarSelection.Folder -> {
                val node = selectedFolderNode ?: return ""
                val sourceName = config.sources.firstOrNull { it.id == node.sourceId }?.name.orEmpty()
                if (node.relativePath.isEmpty()) sourceName else "$sourceName / ${node.relativePath}"
            }
        }

    val shouldShowFolderSubpath: Boolean
        get() = selection is SidebarSelection.AllTracks || includeSubfolders

    val displayedTracks: List<Track>
        get() {
            val base = when (selection) {
                is SidebarSelection.AllTracks -> allTracks
                is SidebarSelection.Folder -> {
                    val node = selectedFolderNode
                    if (node != null) {
                        if (includeSubfolders) node.allTracksRecursive else node.directTracks
                    } else {
                        emptyList()
                    }
                }
            }

            val trimmed = searchQuery.trim()
            val filtered = if (trimmed.isEmpty()) {
                base
            } else {
                base.filter { track ->
                    track.title.contains(trimmed, ignoreCase = true) ||
                        track.artist.contains(trimmed, ignoreCase = true) ||
                        track.album.contains(trimmed, ignoreCase = true) ||
                        track.fileName.contains(trimmed, ignoreCase = true) ||
                        track.relativeFolderPath.contains(trimmed, ignoreCase = true)
                }
            }

            return sortTracks(filtered)
        }

    private fun sortTracks(tracks: List<Track>): List<Track> {
        val comparator = Comparator<Track> { lhs, rhs ->
            val primary = when (sortOption) {
                TrackSortOption.FILENAME -> {
                    val folderCmp = AudioFileSupport.naturalCompare(lhs.relativeFolderPath, rhs.relativeFolderPath)
                    if (folderCmp != 0) {
                        folderCmp
                    } else {
                        val numCmp = (lhs.trackNumber ?: Int.MAX_VALUE).compareTo(rhs.trackNumber ?: Int.MAX_VALUE)
                        if (numCmp != 0) numCmp else AudioFileSupport.naturalCompare(lhs.fileName, rhs.fileName)
                    }
                }

                TrackSortOption.TITLE -> AudioFileSupport.naturalCompare(lhs.title, rhs.title)

                TrackSortOption.ARTIST -> {
                    val cmp = AudioFileSupport.naturalCompare(lhs.artist, rhs.artist)
                    if (cmp != 0) cmp else AudioFileSupport.naturalCompare(lhs.title, rhs.title)
                }

                TrackSortOption.ALBUM -> {
                    val cmp = AudioFileSupport.naturalCompare(lhs.album, rhs.album)
                    if (cmp != 0) {
                        cmp
                    } else {
                        val numCmp = (lhs.trackNumber ?: Int.MAX_VALUE).compareTo(rhs.trackNumber ?: Int.MAX_VALUE)
                        if (numCmp != 0) numCmp else AudioFileSupport.naturalCompare(lhs.fileName, rhs.fileName)
                    }
                }

                TrackSortOption.DURATION -> {
                    val lDur = lhs.durationSeconds?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                    val rDur = rhs.durationSeconds?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                    lDur.compareTo(rDur)
                }
            }
            if (primary != 0) primary else lhs.id.compareTo(rhs.id)
        }
        val sorted = tracks.sortedWith(comparator)
        return if (sortAscending) sorted else sorted.reversed()
    }
}

class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as NovoTunesApplication

    val player: AudioPlayerEngine get() = app.audioEngine
    val playerState: StateFlow<PlayerUiState> get() = app.audioEngine.state

    private val _uiState = MutableStateFlow(
        LibraryUiState(
            config = app.currentConfig,
            includeSubfolders = app.currentConfig.includeSubfoldersByDefault
        )
    )
    val uiState: StateFlow<LibraryUiState> = _uiState.asStateFlow()

    private val enrichmentJobs = mutableMapOf<String, Job>()
    private val configSaveMutex = Mutex()
    private var pendingRestoreSelectionNodeId: String? = player.restoredSelectionFolderNodeId
    private val metadataCallback: (Track) -> Unit = { updatedTrack ->
        applyTrackMetadataUpdate(updatedTrack)
    }
    private val prefsCallback: () -> Unit = {
        syncPlaybackPrefsToConfig()
    }

    init {
        player.onTrackMetadataUpdated = metadataCallback
        player.onPlaybackPreferencesChanged = prefsCallback

        viewModelScope.launch {
            refreshCacheSizeLabel()
            rescanAllSources()
        }
    }

    override fun onCleared() {
        if (player.onTrackMetadataUpdated === metadataCallback) {
            player.onTrackMetadataUpdated = null
        }
        if (player.onPlaybackPreferencesChanged === prefsCallback) {
            player.onPlaybackPreferencesChanged = null
        }
        enrichmentJobs.values.forEach { it.cancel() }
        enrichmentJobs.clear()
        super.onCleared()
    }

    // Navigation & UI toggles
    fun selectAllTracks() {
        pendingRestoreSelectionNodeId = null
        player.setActiveSelectionFolderNodeId(null)
        _uiState.update { it.copy(selection = SidebarSelection.AllTracks) }
    }

    fun selectFolder(nodeId: String) {
        pendingRestoreSelectionNodeId = null
        player.setActiveSelectionFolderNodeId(nodeId)
        _uiState.update { it.copy(selection = SidebarSelection.Folder(nodeId)) }
    }

    fun setIncludeSubfolders(include: Boolean) {
        _uiState.update { it.copy(includeSubfolders = include) }
        saveConfig()
    }

    fun setAutoTrackAdvance(enabled: Boolean) {
        player.setAutoTrackAdvance(enabled)
        val updated = _uiState.value.config.copy(autoTrackAdvance = enabled)
        _uiState.update { it.copy(config = updated) }
        persistConfigAsync(updated)
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setSortOption(option: TrackSortOption) {
        _uiState.update { it.copy(sortOption = option) }
    }

    fun setSortAscending(ascending: Boolean) {
        _uiState.update { it.copy(sortAscending = ascending) }
    }

    fun setShowingSettings(showing: Boolean) {
        _uiState.update { it.copy(showingSettings = showing) }
        if (showing) {
            viewModelScope.launch { refreshCacheSizeLabel() }
        }
    }

    fun setShowingNowPlaying(showing: Boolean) {
        _uiState.update { it.copy(showingNowPlaying = showing) }
    }

    fun setShowingQueueSheet(showing: Boolean) {
        _uiState.update { it.copy(showingQueueSheet = showing) }
    }

    fun setShowingSleepTimerDialog(showing: Boolean) {
        _uiState.update { it.copy(showingSleepTimerDialog = showing) }
    }

    fun openAddSourceDialog(initialType: SourceType = SourceType.SMB) {
        _uiState.update {
            it.copy(
                showingAddSourceDialog = true,
                addSourceInitialType = initialType,
                editingSource = null
            )
        }
    }

    fun openEditSourceDialog(source: MusicSource) {
        _uiState.update {
            it.copy(
                showingAddSourceDialog = true,
                addSourceInitialType = source.type,
                editingSource = source
            )
        }
    }

    fun dismissSourceDialog() {
        _uiState.update { it.copy(showingAddSourceDialog = false, editingSource = null) }
    }

    // Source management
    fun addLocalFolderFromTreeUri(treeUri: Uri) {
        val resolver = app.contentResolver
        try {
            resolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        } catch (_: SecurityException) {
            // Some providers may not support persistable permissions; still attempt scan
        }

        val doc = runCatching { DocumentFile.fromTreeUri(app, treeUri) }.getOrNull()
        val folderName = doc?.name?.takeIf { it.isNotBlank() }
            ?: treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')
            ?: "Music Folder"

        val source = MusicSource(
            name = folderName,
            type = SourceType.LOCAL,
            location = treeUri.toString(),
            recursive = true,
            isEnabled = true
        )
        addSource(source, password = null, sshPrivateKey = null)
    }

    fun addSource(source: MusicSource, password: String?, sshPrivateKey: String?) {
        _uiState.update { state ->
            state.copy(config = state.config.copy(sources = state.config.sources + source))
        }
        saveConfig()
        viewModelScope.launch {
            if (!password.isNullOrEmpty()) {
                app.secretStore.savePassword(password, source.id)
            }
            if (!sshPrivateKey.isNullOrBlank()) {
                app.secretStore.saveSshKey(sshPrivateKey, source.id)
            }
            rescanSource(source)
        }
    }

    fun updateSource(source: MusicSource, newPassword: String?, newSshPrivateKey: String?) {
        _uiState.update { state ->
            val updatedList = state.config.sources.map { if (it.id == source.id) source else it }
            state.copy(config = state.config.copy(sources = updatedList))
        }
        saveConfig()
        viewModelScope.launch {
            if (newPassword != null) {
                app.secretStore.savePassword(newPassword, source.id)
            }
            if (newSshPrivateKey != null) {
                app.secretStore.saveSshKey(newSshPrivateKey, source.id)
            }
            if (source.isEnabled) {
                rescanSource(source)
            } else {
                enrichmentJobs.remove(source.id)?.cancel()
                _uiState.update { state ->
                    state.copy(
                        sourceTrees = state.sourceTrees - source.id,
                        syncStates = state.syncStates + (source.id to SourceSyncState.Idle)
                    )
                }
            }
        }
    }

    fun toggleSourceEnabled(source: MusicSource, enabled: Boolean) {
        updateSource(source.copy(isEnabled = enabled), newPassword = null, newSshPrivateKey = null)
    }

    fun removeSource(source: MusicSource) {
        enrichmentJobs.remove(source.id)?.cancel()
        _uiState.update { state ->
            val remaining = state.config.sources.filterNot { it.id == source.id }
            val currentSel = state.selection
            val nextSel = if (currentSel is SidebarSelection.Folder && currentSel.nodeId.startsWith("${source.id}::")) {
                SidebarSelection.AllTracks
            } else {
                currentSel
            }
            state.copy(
                config = state.config.copy(sources = remaining),
                sourceTrees = state.sourceTrees - source.id,
                syncStates = state.syncStates - source.id,
                selection = nextSel
            )
        }
        saveConfig()
        viewModelScope.launch {
            app.secretStore.deleteSecretsForSource(source.id)
        }
    }

    fun rescanAllSources() {
        viewModelScope.launch {
            _uiState.update { it.copy(isScanningAny = true) }
            val sources = _uiState.value.enabledSources
            coroutineScope {
                sources.map { src -> async { rescanSourceInternal(src) } }.awaitAll()
            }
            _uiState.update { it.copy(isScanningAny = false) }
        }
    }

    fun rescanSource(source: MusicSource) {
        viewModelScope.launch {
            rescanSourceInternal(source)
        }
    }

    private suspend fun rescanSourceInternal(source: MusicSource) {
        if (!source.isEnabled) {
            _uiState.update { state ->
                state.copy(
                    sourceTrees = state.sourceTrees - source.id,
                    syncStates = state.syncStates + (source.id to SourceSyncState.Idle)
                )
            }
            return
        }

        _uiState.update { state ->
            state.copy(syncStates = state.syncStates + (source.id to SourceSyncState.Scanning))
        }

        try {
            val password = app.secretStore.loadPassword(source.id)
            val sshKey = app.secretStore.loadSshKey(source.id)

            val tree = when (source.type) {
                SourceType.LOCAL -> app.localFolderScanner.scan(source)
                SourceType.SMB -> app.smbService.scan(source, password)
                SourceType.SFTP -> app.sftpService.scan(source, password, sshKey)
                SourceType.WEBDAV -> app.webDAVService.scan(source, password)
            }

            _uiState.update { state ->
                val updatedTrees = state.sourceTrees + (source.id to tree)
                val targetRestoreId = pendingRestoreSelectionNodeId
                val restoredSelection = if (targetRestoreId != null && tree.findNode(targetRestoreId) != null) {
                    pendingRestoreSelectionNodeId = null
                    SidebarSelection.Folder(targetRestoreId)
                } else {
                    state.selection
                }
                state.copy(
                    sourceTrees = updatedTrees,
                    syncStates = state.syncStates + (source.id to SourceSyncState.Ready(tree.totalTrackCount)),
                    selection = restoredSelection
                )
            }

            // Hydrate restored single-track queue with the folder's/selection's full track list
            val restoredTrack = playerState.value.currentTrack
            if (restoredTrack != null && restoredTrack.sourceId == source.id) {
                val tracksForQueue = _uiState.value.displayedTracks
                if (tracksForQueue.any { it.id == restoredTrack.id }) {
                    player.hydrateRestoredQueue(tracksForQueue)
                } else {
                    player.hydrateRestoredQueue(tree.allTracksRecursive)
                }
            }

            if (source.type == SourceType.LOCAL) {
                startBackgroundMetadataEnrichment(source.id, tree.allTracksRecursive)
            }
        } catch (e: Exception) {
            _uiState.update { state ->
                state.copy(
                    syncStates = state.syncStates + (
                        source.id to SourceSyncState.Error(e.localizedMessage ?: e.javaClass.simpleName)
                    )
                )
            }
        }
    }

    private fun startBackgroundMetadataEnrichment(sourceId: String, tracks: List<Track>) {
        enrichmentJobs.remove(sourceId)?.cancel()
        enrichmentJobs[sourceId] = viewModelScope.launch(Dispatchers.IO) {
            val batch = LinkedHashMap<String, Track>()
            var lastFlushMs = System.currentTimeMillis()

            for (track in tracks) {
                if (!isActive) return@launch
                val meta = try {
                    when (val loc = track.location) {
                        is TrackLocation.LocalUri -> app.metadataExtractor.extract(
                            track = track,
                            contentUri = Uri.parse(loc.uriString),
                            includeArtwork = false
                        )

                        is TrackLocation.LocalFile -> app.metadataExtractor.extract(
                            track = track,
                            localFile = File(loc.path),
                            includeArtwork = false
                        )

                        else -> continue
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    continue
                }

                val updated = track.copy(
                    title = meta.title ?: track.title,
                    artist = meta.artist ?: track.artist,
                    album = meta.album ?: track.album,
                    trackNumber = meta.trackNumber ?: track.trackNumber,
                    durationSeconds = meta.durationSeconds ?: track.durationSeconds
                )
                if (updated != track) {
                    batch[updated.id] = updated
                }

                val now = System.currentTimeMillis()
                if (batch.size >= 15 || (batch.isNotEmpty() && now - lastFlushMs >= 300L)) {
                    applyTrackMetadataBatch(sourceId, batch.toMap())
                    batch.clear()
                    lastFlushMs = now
                }
            }

            if (batch.isNotEmpty() && isActive) {
                applyTrackMetadataBatch(sourceId, batch.toMap())
            }
        }
    }

    private fun applyTrackMetadataUpdate(updated: Track) {
        applyTrackMetadataBatch(updated.sourceId, mapOf(updated.id to updated))
    }

    private fun applyTrackMetadataBatch(sourceId: String, updates: Map<String, Track>) {
        if (updates.isEmpty()) return
        _uiState.update { state ->
            val tree = state.sourceTrees[sourceId] ?: return@update state
            val replaced = tree.replaceTracks(updates)
            if (replaced === tree) state
            else state.copy(sourceTrees = state.sourceTrees + (sourceId to replaced))
        }
    }

    // Playback helpers
    fun playTrack(track: Track) {
        val list = _uiState.value.displayedTracks
        if (list.any { it.id == track.id }) {
            player.play(list, startingAtTrackId = track.id)
        } else {
            player.play(listOf(track), startingAtTrackId = track.id)
        }
    }

    fun playCurrentSelection(shuffled: Boolean = false) {
        val list = _uiState.value.displayedTracks
        if (list.isEmpty()) return
        if (shuffled && !playerState.value.queue.shuffleEnabled) {
            player.toggleShuffle()
        } else if (!shuffled && playerState.value.queue.shuffleEnabled) {
            // Keep user's explicit Play button sequential unless already shuffled? Match macOS:
            // macOS leaves shuffle as-is when Play is clicked, enables shuffle when Shuffle is clicked.
        }
        val startId = if (shuffled) list.random().id else list.first().id
        player.play(list, startingAtTrackId = startId)
    }

    fun playFolderNode(node: FolderNode, recursive: Boolean) {
        val tracks = if (recursive) node.allTracksRecursive else node.directTracks
        if (tracks.isEmpty()) return
        pendingRestoreSelectionNodeId = null
        player.setActiveSelectionFolderNodeId(node.id)
        _uiState.update {
            it.copy(
                selection = SidebarSelection.Folder(node.id),
                includeSubfolders = recursive
            )
        }
        saveConfig()
        player.play(tracks, startingAtTrackId = tracks.first().id)
    }

    // Config & Cache
    private fun persistConfigAsync(config: AppConfig) {
        app.currentConfig = config
        viewModelScope.launch(Dispatchers.IO) {
            configSaveMutex.withLock {
                try {
                    app.configStore.save(config)
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun saveConfig() {
        val state = _uiState.value
        val updated = state.config.copy(includeSubfoldersByDefault = state.includeSubfolders)
        _uiState.update { it.copy(config = updated) }
        persistConfigAsync(updated)
    }

    private fun syncPlaybackPrefsToConfig() {
        val pState = playerState.value
        val updated = _uiState.value.config.copy(
            autoTrackAdvance = pState.autoTrackAdvance,
            shuffleEnabled = pState.queue.shuffleEnabled,
            repeatMode = pState.queue.repeatMode,
            volume = pState.volume.toDouble()
        )
        _uiState.update { it.copy(config = updated) }
        persistConfigAsync(updated)
    }

    fun updateCacheLimit(maxMB: Int) {
        val updated = _uiState.value.config.copy(remoteCacheMaxMB = maxMB)
        _uiState.update { it.copy(config = updated) }
        persistConfigAsync(updated)
        viewModelScope.launch {
            app.cacheManager.updateLimit(maxMB)
            app.cacheManager.pruneIfNeeded()
            refreshCacheSizeLabel()
        }
    }

    fun clearRemoteCache() {
        viewModelScope.launch {
            app.cacheManager.clearAll()
            refreshCacheSizeLabel()
        }
    }

    suspend fun refreshCacheSizeLabel() {
        val bytes = app.cacheManager.currentCacheSizeBytes()
        _uiState.update { it.copy(cacheSizeLabel = RemoteCacheManager.formatByteSize(bytes)) }
    }

    fun exportConfigJson(): String = app.configStore.exportJson(_uiState.value.config)

    fun configFilePath(): String = app.configStore.configPath
}
