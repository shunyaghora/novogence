package com.novogence.novotunes.data.models

import kotlin.random.Random

/**
 * Immutable-snapshot friendly playback queue matching NovoTunes for macOS.
 */
data class PlaybackQueue(
    val items: List<Track> = emptyList(),
    val playOrder: List<Int> = emptyList(),
    val currentOrderIndex: Int? = null,
    val shuffleEnabled: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF
) {
    val currentTrack: Track?
        get() {
            val orderIdx = currentOrderIndex ?: return null
            if (orderIdx !in playOrder.indices) return null
            val itemIdx = playOrder[orderIdx]
            return items.getOrNull(itemIdx)
        }

    val orderedTracks: List<Track>
        get() = playOrder.mapNotNull { items.getOrNull(it) }

    val upcomingTracks: List<Track>
        get() {
            val idx = currentOrderIndex
            if (idx == null || idx + 1 >= playOrder.count()) {
                return if (repeatMode == RepeatMode.ALL && playOrder.isNotEmpty()) {
                    orderedTracks
                } else {
                    emptyList()
                }
            }
            return orderedTracks.subList(idx + 1, orderedTracks.size)
        }

    val nextPrefetchTrack: Track?
        get() {
            val idx = currentOrderIndex ?: return null
            if (playOrder.isEmpty()) return null
            if (repeatMode == RepeatMode.ONE) return currentTrack
            val nextIdx = idx + 1
            if (nextIdx < playOrder.size) return items.getOrNull(playOrder[nextIdx])
            if (repeatMode == RepeatMode.ALL) return items.getOrNull(playOrder[0])
            return null
        }

    fun withQueue(
        tracks: List<Track>,
        startingAtTrackId: String? = null,
        random: Random = Random.Default
    ): PlaybackQueue {
        if (tracks.isEmpty()) {
            return copy(items = emptyList(), playOrder = emptyList(), currentOrderIndex = null)
        }
        val startItemIdx = startingAtTrackId
            ?.let { id -> tracks.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
            ?: 0

        return if (shuffleEnabled) {
            val remaining = tracks.indices.filter { it != startItemIdx }.shuffled(random)
            copy(
                items = tracks,
                playOrder = listOf(startItemIdx) + remaining,
                currentOrderIndex = 0
            )
        } else {
            copy(
                items = tracks,
                playOrder = tracks.indices.toList(),
                currentOrderIndex = startItemIdx
            )
        }
    }

    fun withShuffle(enabled: Boolean, random: Random = Random.Default): PlaybackQueue {
        if (shuffleEnabled == enabled) return this
        if (items.isEmpty()) return copy(shuffleEnabled = enabled)

        val currentItemIdx = currentOrderIndex?.let { playOrder.getOrNull(it) }
        return if (enabled) {
            if (currentItemIdx != null) {
                val others = items.indices.filter { it != currentItemIdx }.shuffled(random)
                copy(
                    shuffleEnabled = true,
                    playOrder = listOf(currentItemIdx) + others,
                    currentOrderIndex = 0
                )
            } else {
                copy(
                    shuffleEnabled = true,
                    playOrder = items.indices.shuffled(random),
                    currentOrderIndex = 0
                )
            }
        } else {
            copy(
                shuffleEnabled = false,
                playOrder = items.indices.toList(),
                currentOrderIndex = currentItemIdx ?: 0
            )
        }
    }

    fun withNextRepeatMode(): PlaybackQueue = copy(repeatMode = repeatMode.next)

    /**
     * Advances to the next track. When [automatic] is true (track finished playing naturally),
     * [RepeatMode.ONE] repeats the current track.
     */
    fun advanceNext(automatic: Boolean = false): Pair<PlaybackQueue, Track?> {
        val orderIdx = currentOrderIndex ?: return this to null
        if (playOrder.isEmpty()) return this to null

        if (automatic && repeatMode == RepeatMode.ONE) {
            return this to currentTrack
        }

        val nextOrder = orderIdx + 1
        if (nextOrder < playOrder.size) {
            val updated = copy(currentOrderIndex = nextOrder)
            return updated to updated.currentTrack
        }

        if (repeatMode == RepeatMode.ALL || (repeatMode == RepeatMode.ONE && !automatic)) {
            val updated = copy(currentOrderIndex = 0)
            return updated to updated.currentTrack
        }

        return this to null
    }

    fun movePrevious(): Pair<PlaybackQueue, Track?> {
        val orderIdx = currentOrderIndex ?: return this to null
        if (playOrder.isEmpty()) return this to null

        val prevOrder = orderIdx - 1
        if (prevOrder >= 0) {
            val updated = copy(currentOrderIndex = prevOrder)
            return updated to updated.currentTrack
        }

        if (repeatMode == RepeatMode.ALL) {
            val updated = copy(currentOrderIndex = playOrder.lastIndex)
            return updated to updated.currentTrack
        }

        val updated = copy(currentOrderIndex = 0)
        return updated to updated.currentTrack
    }

    fun jumpTo(trackId: String): Pair<PlaybackQueue, Track?> {
        val itemIdx = items.indexOfFirst { it.id == trackId }
        if (itemIdx < 0) return this to null
        val orderIdx = playOrder.indexOf(itemIdx)
        if (orderIdx < 0) return this to null
        val updated = copy(currentOrderIndex = orderIdx)
        return updated to updated.currentTrack
    }

    fun withUpdatedTrack(updated: Track): PlaybackQueue {
        val idx = items.indexOfFirst { it.id == updated.id }
        if (idx < 0) return this
        val copyList = items.toMutableList()
        copyList[idx] = updated
        return copy(items = copyList)
    }

    fun withEnqueuedNext(track: Track): PlaybackQueue {
        val newIndex = items.size
        val newItems = items + track
        val orderIdx = currentOrderIndex
        return if (orderIdx != null) {
            val newOrder = playOrder.toMutableList()
            val insertAt = (orderIdx + 1).coerceAtMost(newOrder.size)
            newOrder.add(insertAt, newIndex)
            copy(items = newItems, playOrder = newOrder)
        } else {
            copy(items = newItems, playOrder = listOf(newIndex), currentOrderIndex = 0)
        }
    }

    fun withAppended(track: Track): PlaybackQueue {
        val newIndex = items.size
        val newItems = items + track
        val newOrder = playOrder + newIndex
        return copy(
            items = newItems,
            playOrder = newOrder,
            currentOrderIndex = currentOrderIndex ?: 0
        )
    }

    fun cleared(): PlaybackQueue =
        copy(items = emptyList(), playOrder = emptyList(), currentOrderIndex = null)
}
