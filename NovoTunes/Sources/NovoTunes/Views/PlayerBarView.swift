import AppKit
import NovoTunesCore
import SwiftUI

struct PlayerBarView: View {
    @Bindable var player: AudioPlayerEngine
    @State private var isScrubbing = false
    @State private var scrubTime: TimeInterval = 0
    @State private var showQueuePopover = false

    var body: some View {
        HStack(spacing: 16) {
            // Track artwork & info
            nowPlayingInfo
                .frame(width: 260, alignment: .leading)

            Spacer(minLength: 8)

            // Center transport & scrubber
            VStack(spacing: 6) {
                transportButtons
                scrubberRow
            }
            .frame(maxWidth: 460)

            Spacer(minLength: 8)

            // Right: Queue & volume
            rightControls
                .frame(width: 200, alignment: .trailing)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .background(.ultraThinMaterial)
    }

    private var nowPlayingInfo: some View {
        HStack(spacing: 10) {
            ZStack {
                if let artwork = player.currentArtwork {
                    Image(nsImage: artwork)
                        .resizable()
                        .aspectRatio(contentMode: .fill)
                } else {
                    LinearGradient(
                        colors: [Color.accentColor.opacity(0.35), Color.accentColor.opacity(0.12)],
                        startPoint: .topLeading,
                        endPoint: .bottomTrailing
                    )
                    Image(systemName: "music.note")
                        .font(.title3)
                        .foregroundStyle(Color.accentColor)
                }

                if player.isLoadingTrack {
                    Color.black.opacity(0.35)
                    ProgressView()
                        .controlSize(.small)
                        .tint(.white)
                }
            }
            .frame(width: 46, height: 46)
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .overlay(
                RoundedRectangle(cornerRadius: 8)
                    .strokeBorder(Color.primary.opacity(0.08), lineWidth: 0.5)
            )

            VStack(alignment: .leading, spacing: 2) {
                if let track = player.currentTrack {
                    Text(track.title)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                    Text(track.displaySubtitle)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                } else {
                    Text("Not Playing")
                        .font(.subheadline.weight(.medium))
                        .foregroundStyle(.secondary)
                    Text("Select a folder or track")
                        .font(.caption)
                        .foregroundStyle(.tertiary)
                }
            }
        }
    }

    private var transportButtons: some View {
        HStack(spacing: 18) {
            Button {
                player.toggleShuffle()
            } label: {
                Image(systemName: "shuffle")
                    .foregroundStyle(player.queue.shuffleEnabled ? Color.accentColor : Color.secondary)
            }
            .buttonStyle(.borderless)
            .help(player.queue.shuffleEnabled ? "Shuffle On" : "Shuffle Off")

            Button {
                player.previousTrack()
            } label: {
                Image(systemName: "backward.fill")
                    .font(.system(size: 15))
            }
            .buttonStyle(.borderless)
            .disabled(player.currentTrack == nil)
            .help("Previous Track")

            Button {
                player.togglePlayPause()
            } label: {
                Image(systemName: player.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 32))
                    .foregroundStyle(player.currentTrack == nil ? Color.secondary : Color.accentColor)
            }
            .buttonStyle(.borderless)
            .disabled(player.currentTrack == nil)
            .help(player.isPlaying ? "Pause" : "Play")

            Button {
                player.nextTrack(automatic: false)
            } label: {
                Image(systemName: "forward.fill")
                    .font(.system(size: 15))
            }
            .buttonStyle(.borderless)
            .disabled(player.currentTrack == nil)
            .help("Next Track")

            Button {
                player.cycleRepeatMode()
            } label: {
                Image(systemName: player.queue.repeatMode.systemImage)
                    .foregroundStyle(player.queue.repeatMode == .off ? Color.secondary : Color.accentColor)
            }
            .buttonStyle(.borderless)
            .help(player.queue.repeatMode.label)
        }
    }

    private var scrubberRow: some View {
        let displayedTime = isScrubbing ? scrubTime : player.currentTime
        let total = max(player.duration, 1)

        return HStack(spacing: 8) {
            Text(Track.formatTime(displayedTime))
                .font(.caption2)
                .foregroundStyle(.secondary)
                .monospacedDigit()
                .frame(width: 40, alignment: .trailing)

            Slider(
                value: Binding(
                    get: { min(displayedTime, total) },
                    set: { newValue in
                        scrubTime = newValue
                    }
                ),
                in: 0...total,
                onEditingChanged: { editing in
                    isScrubbing = editing
                    if !editing {
                        player.seek(to: scrubTime)
                    }
                }
            )
            .controlSize(.mini)
            .disabled(player.currentTrack == nil || player.duration <= 0)

            Text(player.duration > 0 ? Track.formatTime(player.duration) : "--:--")
                .font(.caption2)
                .foregroundStyle(.secondary)
                .monospacedDigit()
                .frame(width: 40, alignment: .leading)
        }
    }

    private var rightControls: some View {
        HStack(spacing: 10) {
            Button {
                showQueuePopover.toggle()
            } label: {
                Image(systemName: "list.bullet")
            }
            .buttonStyle(.borderless)
            .help("Up Next Queue")
            .popover(isPresented: $showQueuePopover, arrowEdge: .top) {
                QueuePopoverView(player: player)
            }

            Button {
                player.isMuted.toggle()
            } label: {
                Image(systemName: volumeIcon)
                    .frame(width: 18)
            }
            .buttonStyle(.borderless)
            .help(player.isMuted ? "Unmute" : "Mute")

            Slider(value: $player.volume, in: 0...1)
                .controlSize(.mini)
                .frame(width: 90)
        }
    }

    private var volumeIcon: String {
        if player.isMuted || player.volume <= 0.01 {
            return "speaker.slash.fill"
        } else if player.volume < 0.35 {
            return "speaker.wave.1.fill"
        } else if player.volume < 0.7 {
            return "speaker.wave.2.fill"
        } else {
            return "speaker.wave.3.fill"
        }
    }
}

struct QueuePopoverView: View {
    @Bindable var player: AudioPlayerEngine

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Up Next")
                    .font(.headline)
                Spacer()
                if !player.queue.items.isEmpty {
                    Text("\(player.queue.orderedTracks.count) tracks")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.horizontal, 14)
            .padding(.vertical, 10)

            Divider()

            if player.queue.orderedTracks.isEmpty {
                VStack(spacing: 8) {
                    Spacer()
                    Image(systemName: "text.badge.plus")
                        .font(.title2)
                        .foregroundStyle(.tertiary)
                    Text("Queue is empty")
                        .font(.subheadline)
                        .foregroundStyle(.secondary)
                    Spacer()
                }
                .frame(maxWidth: .infinity)
            } else {
                List {
                    ForEach(player.queue.orderedTracks) { track in
                        let isCurrent = track.id == player.currentTrack?.id
                        Button {
                            player.jumpToQueueTrack(id: track.id)
                        } label: {
                            HStack(spacing: 8) {
                                if isCurrent {
                                    Image(systemName: player.isPlaying ? "speaker.wave.2.fill" : "pause.fill")
                                        .font(.caption)
                                        .foregroundStyle(Color.accentColor)
                                        .frame(width: 14)
                                } else {
                                    Color.clear.frame(width: 14, height: 14)
                                }
                                VStack(alignment: .leading, spacing: 1) {
                                    Text(track.title)
                                        .font(.subheadline)
                                        .fontWeight(isCurrent ? .semibold : .regular)
                                        .foregroundStyle(isCurrent ? Color.accentColor : Color.primary)
                                        .lineLimit(1)
                                    Text(track.displaySubtitle)
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                        .lineLimit(1)
                                }
                                Spacer()
                                Text(track.formattedDuration)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                    .monospacedDigit()
                            }
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                    }
                }
                .listStyle(.inset)
            }
        }
        .frame(width: 340, height: 380)
    }
}
