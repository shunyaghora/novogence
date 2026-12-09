# NovoTunes for Android

**NovoTunes** is a native Android music player (Kotlin + Jetpack Compose + Material 3 + Media3 ExoPlayer) built with full feature parity to **NovoTunes for macOS** for browsing and playing music files organized in local and remote folders — with full recursive folder support.

## Features

- **Folder-First Library**: Browse your music by its actual folder hierarchy in a collapsible navigation drawer tree, with per-folder track counts and recursive (**Include Subfolders**) or single-folder playback modes.
- **Local & Remote Sources**:
  - **Local Folders**: Select any folder on your device or SD card via Android's native Storage Access Framework (SAF) folder picker (persisted read permissions, zero broad storage permissions required), or enter a direct filesystem path.
  - **Network Shares (SMB2 / SMB3)**: Browse and play music directly from NAS or shared folders (`smb://host/share[/subpath]`) with optional guest or username/password/domain auth and automatic next-track prefetching.
  - **Remote SSH / SFTP**: Recursively index and cache remote directories (`sftp://user@host[:port]/path` or `user@host:/path`) with password or OpenSSH/PEM private key authentication and LRU cache eviction.
  - **Remote WebDAV (HTTP / HTTPS)**: Recursively discover folders via WebDAV `PROPFIND` and stream tracks directly over HTTP/HTTPS with Basic Auth support (Nextcloud, OwnCloud, Synology, Apache/Nginx DAV).
- **Native Android Audio & Background Controls**:
  - Powered by **AndroidX Media3 ExoPlayer** supporting `.mp3`, `.m4a`, `.aac`, `.flac`, `.wav`, `.ogg`, `.opus`, `.aiff`, `.aif`, `.alac`, `.caf`, and `.m4b`.
  - Background playback foreground service (`MediaSessionService`) with lockscreen & notification media controls, album artwork, Bluetooth/headset media buttons, audio focus handling, and auto-pause on headphone disconnect.
  - Async metadata extraction (title, artist, album, track number, duration, embedded artwork, and folder `cover.jpg` / `folder.png` fallback).
  - Queue management (Up Next sheet, Play Next, Add to Queue), Shuffle, Repeat (Off / All / One), interactive scrubber, and volume/mute controls.
- **Transparent JSON Configuration & Encrypted Credentials**:
  - Configuration stored in `config.json` (inspectable & copyable from Settings).
  - Remote passwords and SSH private keys are encrypted with **Android Keystore AES-256-GCM** — never written to plaintext JSON.

## Install Prebuilt APK

Download and sideload the standalone APK from [`releases/NovoTunes-v1.0.0.apk`](releases/NovoTunes-v1.0.0.apk) on Android 8.0 (API 26) or newer.

## Build from Source

Requires JDK 17 and Android SDK (compileSdk 35):

```bash
./gradlew testDebugUnitTest
./gradlew assembleRelease
```

## Quick Start

1. Open **NovoTunes** and tap **Add Local Folder** to pick your device's `Music` folder (or any folder with subfolders).
2. Or tap **Add Remote Folder** to add an **SMB**, **SSH / SFTP**, or **WebDAV** music share.
3. Open the folder drawer (top-left menu icon) to navigate your recursive folder hierarchy, toggle **Subfolders** to include or exclude nested tracks, and tap any track to start playing.
