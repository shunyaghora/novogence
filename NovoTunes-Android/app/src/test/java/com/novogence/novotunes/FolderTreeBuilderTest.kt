package com.novogence.novotunes

import com.novogence.novotunes.data.models.AudioFileSupport
import com.novogence.novotunes.data.models.FolderTreeBuilder
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.SourceType
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderTreeBuilderTest {

    @Test
    fun buildsNestedHierarchyAndSortsNaturally() {
        val source = MusicSource(
            id = "src-local",
            name = "My Music",
            type = SourceType.LOCAL,
            location = "/storage/emulated/0/Music"
        )

        val tracks = listOf(
            Track.create(source.id, source.name, "Rock/Album A", "10 - Finale.mp3", TrackLocation.LocalFile("/a/10.mp3")),
            Track.create(source.id, source.name, "Rock/Album A", "2 - Second.mp3", TrackLocation.LocalFile("/a/2.mp3")),
            Track.create(source.id, source.name, "Rock/Album A", "1 - Intro.mp3", TrackLocation.LocalFile("/a/1.mp3")),
            Track.create(source.id, source.name, "Jazz", "Blue.flac", TrackLocation.LocalFile("/j/blue.flac")),
            Track.create(source.id, source.name, "", "root_demo.wav", TrackLocation.LocalFile("/root.wav"))
        )

        val root = FolderTreeBuilder.buildTree(source, tracks)
        assertEquals(1, root.directTrackCount)
        assertEquals(5, root.totalTrackCount)
        assertEquals(listOf("Jazz", "Rock"), root.subfolders.map { it.name })

        val rock = root.subfolders.first { it.name == "Rock" }
        assertEquals(0, rock.directTrackCount)
        assertEquals(3, rock.totalTrackCount)

        val albumA = rock.subfolders.single()
        assertEquals("Album A", albumA.name)
        assertEquals(
            listOf("1 - Intro.mp3", "2 - Second.mp3", "10 - Finale.mp3"),
            albumA.directTracks.map { it.fileName }
        )

        val found = root.findNode(albumA.id)
        assertNotNull(found)
        assertEquals("Rock/Album A", found?.relativePath)
    }

    @Test
    fun audioFileSupportFiltersCorrectly() {
        assertTrue(AudioFileSupport.isSupportedAudioFile("song.mp3"))
        assertTrue(AudioFileSupport.isSupportedAudioFile("lossless.FLAC"))
        assertTrue(AudioFileSupport.isSupportedAudioFile("podcast.m4b"))
        assertTrue(AudioFileSupport.isSupportedAudioFile("voice.opus"))
        assertFalse(AudioFileSupport.isSupportedAudioFile("notes.txt"))
        assertFalse(AudioFileSupport.isSupportedAudioFile("cover.jpg"))

        assertTrue(AudioFileSupport.isCoverImage("Cover.JPG"))
        assertTrue(AudioFileSupport.isCoverImage("folder.png"))
        assertFalse(AudioFileSupport.isCoverImage("track.mp3"))

        assertTrue(AudioFileSupport.shouldSkipDirectory(".git"))
        assertTrue(AudioFileSupport.shouldSkipDirectory("@eaDir"))
        assertTrue(AudioFileSupport.shouldSkipDirectory("__MACOSX"))
        assertFalse(AudioFileSupport.shouldSkipDirectory("Albums"))

        assertTrue(AudioFileSupport.shouldSkipFile(".DS_Store"))
        assertTrue(AudioFileSupport.shouldSkipFile("._01 Song.mp3"))
        assertFalse(AudioFileSupport.shouldSkipFile("01 Song.mp3"))
    }

    @Test
    fun formatsTrackDuration() {
        assertEquals("0:00", Track.formatTime(0.0))
        assertEquals("3:05", Track.formatTime(185.4))
        assertEquals("1:02:09", Track.formatTime(3729.0))
    }
}
