package com.novogence.novotunes

import com.novogence.novotunes.data.models.AppConfig
import com.novogence.novotunes.data.models.FolderTreeBuilder
import com.novogence.novotunes.data.models.MusicSource
import com.novogence.novotunes.data.models.SourceType
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import com.novogence.novotunes.viewmodel.LibraryUiState
import com.novogence.novotunes.viewmodel.SidebarSelection
import com.novogence.novotunes.viewmodel.TrackSortOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class LibrarySortingStressTest {

    @Test
    fun folderTreeAndUiSortingNeverViolateTimSortContractWithMixedNullTrackNumbersAndNaN() {
        val source = MusicSource(
            id = "src-stress",
            name = "Big Library",
            type = SourceType.LOCAL,
            location = "/music"
        )

        val rng = Random(12345)
        val folders = listOf("", "Rock", "rock", "Jazz/Album 2", "Jazz/Album 10", "Classical/Disc 1")
        val names = listOf("Zebra.mp3", "Middle.mp3", "Alpha.mp3", "2 - Song.flac", "10 - Song.flac", "1 - Intro.m4a")

        // Generate 200 adversarial tracks (far above Java TimSort's 32-element threshold)
        val tracks = (1..200).map { idx ->
            val folder = folders[rng.nextInt(folders.size)]
            val name = "${names[rng.nextInt(names.size)]}-$idx.mp3"
            val trackNum = when (idx % 3) {
                0 -> null
                1 -> (idx % 12) + 1
                else -> 15 - (idx % 15)
            }
            val duration = when (idx % 7) {
                0 -> null
                1 -> Double.NaN
                2 -> Double.POSITIVE_INFINITY
                3 -> -10.0
                else -> rng.nextDouble(10.0, 600.0)
            }
            Track.create(
                sourceId = source.id,
                sourceName = source.name,
                relativeFolderPath = folder,
                fileName = name,
                location = TrackLocation.LocalFile("/music/$folder/$name"),
                title = if (idx % 4 == 0) "Title ${200 - idx}" else null,
                artist = if (idx % 5 == 0) "" else "Artist ${idx % 9}",
                album = "Album ${idx % 6}",
                trackNumber = trackNum,
                durationSeconds = duration
            )
        }

        val tree = FolderTreeBuilder.buildTree(source, tracks)
        assertEquals(200, tree.totalTrackCount)

        // Exercise every sort option & direction in LibraryUiState
        for (option in TrackSortOption.entries) {
            for (asc in listOf(true, false)) {
                val state = LibraryUiState(
                    config = AppConfig(sources = listOf(source)),
                    sourceTrees = mapOf(source.id to tree),
                    selection = SidebarSelection.AllTracks,
                    sortOption = option,
                    sortAscending = asc
                )
                val sorted = state.displayedTracks
                assertEquals(200, sorted.size)
            }
        }
    }

    @Test
    fun batchReplaceTracksUpdatesNestedFoldersCleanly() {
        val source = MusicSource(id = "src-batch", name = "Music", type = SourceType.LOCAL, location = "/m")
        val t1 = Track.create(source.id, source.name, "A/B", "01.mp3", TrackLocation.LocalFile("/m/A/B/01.mp3"))
        val t2 = Track.create(source.id, source.name, "C", "02.mp3", TrackLocation.LocalFile("/m/C/02.mp3"))
        val tree = FolderTreeBuilder.buildTree(source, listOf(t1, t2))

        val updates = mapOf(
            t1.id to t1.copy(title = "Updated One", durationSeconds = 123.0, trackNumber = 1),
            t2.id to t2.copy(title = "Updated Two", durationSeconds = 245.0, trackNumber = 2)
        )
        val updatedTree = tree.replaceTracks(updates)
        val all = updatedTree.allTracksRecursive.associateBy { it.id }

        assertEquals("Updated One", all[t1.id]?.title)
        assertEquals(123.0, all[t1.id]?.durationSeconds ?: 0.0, 0.001)
        assertEquals("Updated Two", all[t2.id]?.title)
        assertEquals(2, all[t2.id]?.trackNumber)
    }

    @Test
    fun formatTimeHandlesNonFiniteAndNegativeInputsSafely() {
        assertEquals("0:00", Track.formatTime(Double.NaN))
        assertEquals("0:00", Track.formatTime(Double.POSITIVE_INFINITY))
        assertEquals("0:00", Track.formatTime(Double.NEGATIVE_INFINITY))
        assertEquals("0:00", Track.formatTime(-42.5))
        assertTrue(Track.create("s", "S", "", "a.mp3", TrackLocation.LocalFile("/a.mp3"), durationSeconds = Double.NaN).formattedDuration == "--:--")
    }
}
