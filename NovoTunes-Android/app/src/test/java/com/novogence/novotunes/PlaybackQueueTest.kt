package com.novogence.novotunes

import com.novogence.novotunes.data.models.PlaybackQueue
import com.novogence.novotunes.data.models.RepeatMode
import com.novogence.novotunes.data.models.Track
import com.novogence.novotunes.data.models.TrackLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaybackQueueTest {

    private fun sampleTracks(count: Int): List<Track> = (1..count).map { i ->
        Track.create(
            sourceId = "src-1",
            sourceName = "Local Music",
            relativeFolderPath = "Artist/Album",
            fileName = "%02d - Song %d.mp3".format(i, i),
            location = TrackLocation.LocalFile("/music/$i.mp3")
        )
    }

    @Test
    fun sequentialAdvanceAndRepeatOff() {
        val tracks = sampleTracks(3)
        var q = PlaybackQueue().withQueue(tracks, startingAtTrackId = tracks[0].id)
        assertEquals(tracks[0].id, q.currentTrack?.id)

        val (q2, t2) = q.advanceNext(automatic = true)
        q = q2
        assertEquals(tracks[1].id, t2?.id)

        val (q3, t3) = q.advanceNext(automatic = true)
        q = q3
        assertEquals(tracks[2].id, t3?.id)

        val (q4, t4) = q.advanceNext(automatic = true)
        assertNull(t4)
        assertEquals(tracks[2].id, q4.currentTrack?.id)
    }

    @Test
    fun repeatAllWrapsAround() {
        val tracks = sampleTracks(2)
        var q = PlaybackQueue(repeatMode = RepeatMode.ALL)
            .withQueue(tracks, startingAtTrackId = tracks[1].id)

        val (qNext, nextTrack) = q.advanceNext(automatic = true)
        q = qNext
        assertEquals(tracks[0].id, nextTrack?.id)

        val (qPrev, prevTrack) = q.movePrevious()
        assertEquals(tracks[1].id, prevTrack?.id)
        assertEquals(tracks[1].id, qPrev.currentTrack?.id)
    }

    @Test
    fun repeatOneRepeatsAutomaticallyButAdvancesManually() {
        val tracks = sampleTracks(2)
        val q = PlaybackQueue(repeatMode = RepeatMode.ONE)
            .withQueue(tracks, startingAtTrackId = tracks[0].id)

        val (_, autoNext) = q.advanceNext(automatic = true)
        assertEquals(tracks[0].id, autoNext?.id)

        val (_, manualNext) = q.advanceNext(automatic = false)
        assertEquals(tracks[1].id, manualNext?.id)
    }

    @Test
    fun shuffleKeepsCurrentTrackFirstAndRestoresOrderWhenDisabled() {
        val tracks = sampleTracks(10)
        val q = PlaybackQueue()
            .withQueue(tracks, startingAtTrackId = tracks[4].id)
            .withShuffle(true, random = Random(42))

        assertEquals(tracks[4].id, q.currentTrack?.id)
        assertEquals(0, q.currentOrderIndex)
        assertEquals(10, q.orderedTracks.size)

        val unshuffled = q.withShuffle(false)
        assertEquals(tracks[4].id, unshuffled.currentTrack?.id)
        assertEquals(4, unshuffled.currentOrderIndex)
        assertEquals(tracks.map { it.id }, unshuffled.orderedTracks.map { it.id })
    }

    @Test
    fun enqueueNextAndAppendWorkCorrectly() {
        val tracks = sampleTracks(3)
        val extraNext = Track.create(
            sourceId = "src-1",
            sourceName = "Local",
            relativeFolderPath = "",
            fileName = "urgent.flac",
            location = TrackLocation.LocalFile("/music/urgent.flac")
        )
        val extraEnd = Track.create(
            sourceId = "src-1",
            sourceName = "Local",
            relativeFolderPath = "",
            fileName = "later.mp3",
            location = TrackLocation.LocalFile("/music/later.mp3")
        )

        var q = PlaybackQueue().withQueue(tracks, startingAtTrackId = tracks[0].id)
        q = q.withEnqueuedNext(extraNext).withAppended(extraEnd)

        val (q2, next) = q.advanceNext()
        assertEquals(extraNext.id, next?.id)
        assertEquals(extraEnd.id, q2.orderedTracks.last().id)

        val (qJump, jumped) = q2.jumpTo(tracks[2].id)
        assertEquals(tracks[2].id, jumped?.id)
        assertTrue(qJump.upcomingTracks.any { it.id == extraEnd.id })
    }

    @Test
    fun duplicateQueueEntriesAndEmptyQueueAreSafe() {
        val empty = PlaybackQueue()
        assertNull(empty.currentTrack)
        assertNull(empty.advanceNext().second)
        assertNull(empty.movePrevious().second)
        assertNull(empty.jumpTo("missing").second)

        val tracks = sampleTracks(2)
        var q = PlaybackQueue().withQueue(tracks, startingAtTrackId = tracks[0].id)
        // Re-enqueue track[0] twice (same track ID)
        q = q.withEnqueuedNext(tracks[0]).withAppended(tracks[0])
        assertEquals(4, q.orderedTracks.size)

        val (q2, next) = q.advanceNext()
        assertEquals(tracks[0].id, next?.id)
        assertEquals(1, q2.currentOrderIndex)

        val cleared = q2.cleared()
        assertNull(cleared.currentTrack)
        assertTrue(cleared.orderedTracks.isEmpty())
    }
}
