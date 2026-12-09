import Foundation

public struct PlaybackQueue: Sendable, Equatable {
    public private(set) var items: [Track] = []
    public private(set) var playOrder: [Int] = []
    public private(set) var currentOrderIndex: Int?
    public var shuffleEnabled: Bool = false
    public var repeatMode: RepeatMode = .off

    public init(shuffleEnabled: Bool = false, repeatMode: RepeatMode = .off) {
        self.shuffleEnabled = shuffleEnabled
        self.repeatMode = repeatMode
    }

    public var currentTrack: Track? {
        guard let orderIndex = currentOrderIndex,
              playOrder.indices.contains(orderIndex) else {
            return nil
        }
        let itemIndex = playOrder[orderIndex]
        return items.indices.contains(itemIndex) ? items[itemIndex] : nil
    }

    public var orderedTracks: [Track] {
        playOrder.compactMap { items.indices.contains($0) ? items[$0] : nil }
    }

    public var upcomingTracks: [Track] {
        guard let currentOrderIndex, currentOrderIndex + 1 < playOrder.count else {
            if repeatMode == .all, !playOrder.isEmpty {
                return orderedTracks
            }
            return []
        }
        return Array(orderedTracks[(currentOrderIndex + 1)...])
    }

    public var nextPrefetchTrack: Track? {
        guard !playOrder.isEmpty, let currentOrderIndex else { return nil }
        if repeatMode == .one {
            return currentTrack
        }
        let nextIndex = currentOrderIndex + 1
        if nextIndex < playOrder.count {
            return items[playOrder[nextIndex]]
        }
        if repeatMode == .all {
            return items[playOrder[0]]
        }
        return nil
    }

    public mutating func setQueue(tracks: [Track], startingAt trackID: String? = nil) {
        items = tracks
        guard !tracks.isEmpty else {
            playOrder = []
            currentOrderIndex = nil
            return
        }

        let startItemIndex = trackID.flatMap { id in tracks.firstIndex(where: { $0.id == id }) } ?? 0

        if shuffleEnabled {
            var remaining = Array(tracks.indices).filter { $0 != startItemIndex }
            remaining.shuffle()
            playOrder = [startItemIndex] + remaining
            currentOrderIndex = 0
        } else {
            playOrder = Array(tracks.indices)
            currentOrderIndex = startItemIndex
        }
    }

    public mutating func setShuffle(_ enabled: Bool) {
        guard shuffleEnabled != enabled else { return }
        shuffleEnabled = enabled
        guard !items.isEmpty else { return }

        let currentItemIndex = currentOrderIndex.flatMap { playOrder.indices.contains($0) ? playOrder[$0] : nil }

        if enabled {
            if let currentItemIndex {
                var others = Array(items.indices).filter { $0 != currentItemIndex }
                others.shuffle()
                playOrder = [currentItemIndex] + others
                currentOrderIndex = 0
            } else {
                playOrder = Array(items.indices).shuffled()
                currentOrderIndex = 0
            }
        } else {
            playOrder = Array(items.indices)
            currentOrderIndex = currentItemIndex ?? 0
        }
    }

    public mutating func cycleRepeatMode() {
        repeatMode = repeatMode.next
    }

    /// Advances to the next track. When `automatic` is true (track finished playing naturally),
    /// `.repeatOne` repeats the current track.
    public mutating func advanceNext(automatic: Bool = false) -> Track? {
        guard !playOrder.isEmpty, let orderIndex = currentOrderIndex else { return nil }

        if automatic && repeatMode == .one {
            return currentTrack
        }

        let nextOrder = orderIndex + 1
        if nextOrder < playOrder.count {
            currentOrderIndex = nextOrder
            return currentTrack
        }

        if repeatMode == .all || (repeatMode == .one && !automatic) {
            currentOrderIndex = 0
            return currentTrack
        }

        return nil
    }

    /// Moves to the previous track.
    public mutating func movePrevious() -> Track? {
        guard !playOrder.isEmpty, let orderIndex = currentOrderIndex else { return nil }

        let prevOrder = orderIndex - 1
        if prevOrder >= 0 {
            currentOrderIndex = prevOrder
            return currentTrack
        }

        if repeatMode == .all {
            currentOrderIndex = playOrder.count - 1
            return currentTrack
        }

        currentOrderIndex = 0
        return currentTrack
    }

    public mutating func jumpTo(trackID: String) -> Track? {
        guard let itemIndex = items.firstIndex(where: { $0.id == trackID }),
              let orderIndex = playOrder.firstIndex(of: itemIndex) else {
            return nil
        }
        currentOrderIndex = orderIndex
        return currentTrack
    }

    public mutating func updateTrack(_ updated: Track) {
        if let idx = items.firstIndex(where: { $0.id == updated.id }) {
            items[idx] = updated
        }
    }

    public mutating func enqueueNext(_ track: Track) {
        let newIndex = items.count
        items.append(track)
        if let orderIndex = currentOrderIndex {
            playOrder.insert(newIndex, at: min(orderIndex + 1, playOrder.count))
        } else {
            playOrder = [newIndex]
            currentOrderIndex = 0
        }
    }

    public mutating func append(_ track: Track) {
        let newIndex = items.count
        items.append(track)
        playOrder.append(newIndex)
        if currentOrderIndex == nil {
            currentOrderIndex = 0
        }
    }

    public mutating func clear() {
        items = []
        playOrder = []
        currentOrderIndex = nil
    }
}
