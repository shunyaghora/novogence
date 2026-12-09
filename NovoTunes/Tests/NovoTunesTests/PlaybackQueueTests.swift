import Foundation
import Testing
@testable import NovoTunesCore

@Suite("PlaybackQueue Tests")
struct PlaybackQueueTests {
    private func sampleTracks(count: Int) -> [Track] {
        let sourceID = UUID()
        return (1...count).map { i in
            Track(
                sourceID: sourceID,
                sourceName: "Test",
                relativeFolderPath: "Album",
                fileName: String(format: "%02d Track %d.mp3", i, i),
                location: .local(url: URL(fileURLWithPath: "/tmp/t\(i).mp3")),
                title: "Track \(i)"
            )
        }
    }

    @Test("Advances sequentially and respects repeat modes")
    func sequentialAndRepeat() {
        let tracks = sampleTracks(count: 3)
        var queue = PlaybackQueue(shuffleEnabled: false, repeatMode: .off)
        queue.setQueue(tracks: tracks, startingAt: tracks[0].id)

        #expect(queue.currentTrack?.id == tracks[0].id)
        #expect(queue.advanceNext()?.id == tracks[1].id)
        #expect(queue.advanceNext()?.id == tracks[2].id)
        #expect(queue.advanceNext() == nil)

        // Repeat All wraps around
        queue.repeatMode = .all
        #expect(queue.advanceNext()?.id == tracks[0].id)
        #expect(queue.movePrevious()?.id == tracks[2].id)

        // Repeat One stays on same track when automatic
        queue.repeatMode = .one
        #expect(queue.advanceNext(automatic: true)?.id == tracks[2].id)
        // Manual next advances past Repeat One
        #expect(queue.advanceNext(automatic: false)?.id == tracks[0].id)
    }

    @Test("Shuffle keeps current track first and contains every track once")
    func shufflePreservesCurrent() {
        let tracks = sampleTracks(count: 10)
        var queue = PlaybackQueue(shuffleEnabled: false, repeatMode: .off)
        queue.setQueue(tracks: tracks, startingAt: tracks[4].id)

        queue.setShuffle(true)
        #expect(queue.currentTrack?.id == tracks[4].id)
        #expect(queue.currentOrderIndex == 0)
        #expect(Set(queue.orderedTracks.map(\.id)) == Set(tracks.map(\.id)))
        #expect(queue.orderedTracks.count == tracks.count)

        queue.setShuffle(false)
        #expect(queue.currentTrack?.id == tracks[4].id)
        #expect(queue.orderedTracks.map(\.id) == tracks.map(\.id))
    }

    @Test("Enqueue next inserts directly after current track")
    func enqueueNextWorks() {
        let tracks = sampleTracks(count: 3)
        var queue = PlaybackQueue()
        queue.setQueue(tracks: Array(tracks.prefix(2)), startingAt: tracks[0].id)
        queue.enqueueNext(tracks[2])

        #expect(queue.advanceNext()?.id == tracks[2].id)
        #expect(queue.advanceNext()?.id == tracks[1].id)
    }
}
