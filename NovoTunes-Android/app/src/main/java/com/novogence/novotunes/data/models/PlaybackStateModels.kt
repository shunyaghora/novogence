package com.novogence.novotunes.data.models

import kotlinx.serialization.Serializable

@Serializable
data class SavedTrackLocation(
    val kind: String,
    val value: String,
    val sourceId: String? = null
) {
    fun toTrackLocation(): TrackLocation = when (kind) {
        KIND_LOCAL_URI -> TrackLocation.LocalUri(value)
        KIND_LOCAL_FILE -> TrackLocation.LocalFile(value)
        KIND_SMB -> TrackLocation.Smb(sourceId.orEmpty(), value)
        KIND_SFTP -> TrackLocation.Sftp(sourceId.orEmpty(), value)
        KIND_WEBDAV -> TrackLocation.WebDav(sourceId.orEmpty(), value)
        else -> TrackLocation.LocalFile(value)
    }

    companion object {
        const val KIND_LOCAL_URI = "local_uri"
        const val KIND_LOCAL_FILE = "local_file"
        const val KIND_SMB = "smb"
        const val KIND_SFTP = "sftp"
        const val KIND_WEBDAV = "webdav"

        fun from(location: TrackLocation): SavedTrackLocation = when (location) {
            is TrackLocation.LocalUri -> SavedTrackLocation(KIND_LOCAL_URI, location.uriString)
            is TrackLocation.LocalFile -> SavedTrackLocation(KIND_LOCAL_FILE, location.path)
            is TrackLocation.Smb -> SavedTrackLocation(KIND_SMB, location.remotePath, location.sourceId)
            is TrackLocation.Sftp -> SavedTrackLocation(KIND_SFTP, location.remotePath, location.sourceId)
            is TrackLocation.WebDav -> SavedTrackLocation(KIND_WEBDAV, location.remoteUrl, location.sourceId)
        }
    }
}

@Serializable
data class SavedTrack(
    val id: String,
    val sourceId: String,
    val sourceName: String,
    val relativeFolderPath: String,
    val fileName: String,
    val location: SavedTrackLocation,
    val title: String,
    val artist: String,
    val album: String,
    val trackNumber: Int? = null,
    val durationSeconds: Double? = null,
    val fileSize: Long? = null,
    val folderArtworkUri: String? = null
) {
    fun toTrack(): Track = Track(
        id = id,
        sourceId = sourceId,
        sourceName = sourceName,
        relativeFolderPath = relativeFolderPath,
        fileName = fileName,
        location = location.toTrackLocation(),
        title = title,
        artist = artist,
        album = album,
        trackNumber = trackNumber,
        durationSeconds = durationSeconds?.takeIf { it.isFinite() && it >= 0.0 },
        fileSize = fileSize,
        folderArtworkUri = folderArtworkUri
    )

    companion object {
        fun from(track: Track): SavedTrack = SavedTrack(
            id = track.id,
            sourceId = track.sourceId,
            sourceName = track.sourceName,
            relativeFolderPath = track.relativeFolderPath,
            fileName = track.fileName,
            location = SavedTrackLocation.from(track.location),
            title = track.title,
            artist = track.artist,
            album = track.album,
            trackNumber = track.trackNumber,
            durationSeconds = track.durationSeconds?.takeIf { it.isFinite() && it >= 0.0 },
            fileSize = track.fileSize,
            folderArtworkUri = track.folderArtworkUri
        )
    }
}

@Serializable
data class LastPlaybackState(
    val track: SavedTrack,
    val positionSeconds: Double = 0.0,
    val selectionFolderNodeId: String? = null
)
