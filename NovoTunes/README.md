# NovoTunes

**NovoTunes** is a native macOS music player built with Swift and SwiftUI for playing audio files organized in local and remote folders — with full recursive folder browsing and playback.

## Features

- **Folder-First Library**: Browse your music by its actual folder hierarchy in a collapsible sidebar tree, with per-folder track counts and recursive or single-folder playback modes.
- **Local & Remote Sources**:
  - **Local Folders**: Select any folder on your Mac via the native macOS picker or JSON config.
  - **Network Shares (SMB / NFS / AFP)**: Mount remote shares automatically via macOS `NetFS` (or point directly at `/Volumes/...`) with optional macOS Keychain credentials.
  - **Remote SSH / SFTP**: Recursively index remote directories over `ssh` and stream/cache audio tracks locally via `scp` with automatic next-track prefetching and LRU cache eviction.
  - **Remote WebDAV (HTTP / HTTPS)**: Recursively discover folders via WebDAV `PROPFIND` and stream tracks directly over HTTP/HTTPS with Basic Auth support (Nextcloud, OwnCloud, Synology, Apache/Nginx DAV).
- **Recursive Folder Support**: Toggle recursive scanning per configured source, and switch between **Include Subfolders** and **This Folder Only** while browsing.
- **Native macOS Audio & Controls**:
  - Powered by `AVFoundation` supporting `.mp3`, `.m4a`, `.aac`, `.flac`, `.wav`, `.aiff`, `.aif`, `.alac`, `.caf`, and `.m4b`.
  - Async metadata extraction (title, artist, album, track number, duration, embedded artwork, and folder `cover.jpg` / `folder.png` fallback).
  - Queue management (Up Next popover, Play Next, Add to Queue), Shuffle, and Repeat (Off / All / One).
  - Hardware media keys and Control Center Now Playing via `MPNowPlayingInfoCenter` and `MPRemoteCommandCenter`.
- **Transparent JSON Configuration**: Stored at `~/Library/Application Support/NovoTunes/config.json` (or override via `NOVOTUNES_CONFIG` / `--config <path>`). Remote passwords are stored securely in the macOS Keychain — never in plaintext JSON.

## Installation

Download the pre-built macOS app from [`releases/`](releases/):
- **`NovoTunes.dmg`**: Open the disk image and drag `NovoTunes.app` into `Applications`.
- **`NovoTunes.zip`**: Unzip and move `NovoTunes.app` to `Applications`.

> **Note:** Because the app is ad-hoc signed, macOS Gatekeeper may prompt on first launch. Right-click `NovoTunes.app` and choose **Open** (or allow it in *System Settings → Privacy & Security*).

## Building from Source

Requires macOS 14+ and Swift 6 (Xcode Command Line Tools or Xcode):

```bash
# Run unit tests
./scripts/test.sh

# Build signed NovoTunes.app, NovoTunes.zip, and NovoTunes.dmg
./scripts/package.sh
```

## Example `config.json`

```json
{
  "includeSubfoldersByDefault": true,
  "remoteCacheMaxMB": 512,
  "repeatMode": "off",
  "shuffleEnabled": false,
  "sources": [
    {
      "id": "11111111-1111-1111-1111-111111111111",
      "isEnabled": true,
      "location": "/Users/you/Music",
      "name": "Local Music",
      "recursive": true,
      "type": "local"
    },
    {
      "id": "22222222-2222-2222-2222-222222222222",
      "isEnabled": true,
      "location": "smb://nas.local/Music",
      "name": "Home NAS",
      "recursive": true,
      "type": "smb",
      "username": "media"
    },
    {
      "id": "33333333-3333-3333-3333-333333333333",
      "isEnabled": true,
      "location": "sftp://user@server.local/mnt/music",
      "name": "Linux Server",
      "recursive": true,
      "sshPort": 22,
      "type": "sftp"
    },
    {
      "id": "44444444-4444-4444-4444-444444444444",
      "isEnabled": true,
      "location": "https://cloud.example.com/remote.php/dav/files/user/Music/",
      "name": "WebDAV Cloud",
      "recursive": true,
      "type": "webdav",
      "username": "user"
    }
  ],
  "volume": 0.85
}
```
