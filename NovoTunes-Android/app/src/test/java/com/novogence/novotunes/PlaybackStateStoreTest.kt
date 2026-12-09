package com.novogence.novotunes

import com.novogence.novotunes.data.models.LastPlaybackState
import com.novogence.novotunes.data.models.SavedTrack
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.data.storage.PlaybackStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackStateStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun roundTripsAllTrackLocationTypesAndPosition() {
        val file = tempFolder.newFile("playback_state.json")
        file.delete()
        val store = PlaybackStateStore(file)
        assertNull(store.load())

        val locations = listOf(
            TrackLocation.LocalUri("content://com.android.externalstorage.documents/tree/primary%3AMusic/document/1"),
            TrackLocation.LocalFile("/storage/emulated/0/Music/Album/01.flac"),
            TrackLocation.Smb("src-smb", "Jazz\\Blue.flac"),
            TrackLocation.Sftp("src-sftp", "/srv/music/song.mp3"),
            TrackLocation.WebDav("src-dav", "https://cloud.example.com/dav/01.m4a")
        )

        for ((idx, loc) in locations.withIndex()) {
            val track = Track.create(
                sourceId = "src-$idx",
                sourceName = "Source $idx",
                relativeFolderPath = "Artist/Album",
                fileName = "01 - Track $idx.mp3",
                location = loc,
                title = "Track $idx",
                artist = "Artist",
                album = "Album",
                trackNumber = idx + 1,
                durationSeconds = 320.5,
                fileSize = 123456L,
                folderArtworkUri = "content://art/$idx"
            )
            val saved = LastPlaybackState(
                track = SavedTrack.from(track),
                positionSeconds = 142.75,
                selectionFolderNodeId = "src-$idx::Artist/Album"
            )
            store.save(saved)

            val loaded = store.load()
            assertNotNull(loaded)
            assertEquals(142.75, loaded!!.positionSeconds, 0.001)
            assertEquals("src-$idx::Artist/Album", loaded.selectionFolderNodeId)
            assertEquals(track, loaded.track.toTrack())
        }

        store.clear()
        assertNull(store.load())
    }

    @Test
    fun handlesCorruptFileAndNonFiniteTimestampsGracefully() {
        val file = tempFolder.newFile("corrupt_state.json")
        file.writeText("{not valid json", Charsets.UTF_8)
        val store = PlaybackStateStore(file)
        assertNull(store.load())

        val track = Track.create(
            sourceId = "src-1",
            sourceName = "Local",
            relativeFolderPath = "",
            fileName = "song.mp3",
            location = TrackLocation.LocalFile("/music/song.mp3")
        )
        store.save(LastPlaybackState(track = SavedTrack.from(track), positionSeconds = Double.NaN))
        val loaded = store.load()
        assertNotNull(loaded)
        assertEquals(0.0, loaded!!.positionSeconds, 0.001)
    }
}
