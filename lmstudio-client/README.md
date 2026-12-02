# LM Studio Client

A Material 3 Android app (`com.novogence.lmstudioclient`) for remotely configuring and managing models on an **LM Studio** server via the native v1 REST API.

## Features
- **API Key Authentication:** Requires a server URL and LM Studio API key (`Authorization: Bearer <API_KEY>`), verified against the server before saving.
- **Model Dropdown with Loaded State:** Lists all available models from `GET /api/v1/models` with metadata (parameters, quantization, size) and automatically selects the currently loaded model.
- **Unload Current Model:** Displays the active loaded model in a Material 3 status card with a one-tap **Unload Current Model** button (`POST /api/v1/models/unload`).
- **Load New Model:** Select any available model from the dropdown and load it (`POST /api/v1/models/load`), with an optional toggle to auto-unload the previously loaded model first to prevent VRAM exhaustion.
- **Default Model Support:** Mark any selected model as your **Default Model** (persisted in Jetpack DataStore) with a one-tap **Load Default** quick action on the dashboard.

## LM Studio Server Setup
1. Open LM Studio (v0.4.0+ for native `/api/v1/*` endpoints).
2. Go to the **Developer** tab → **Server Settings**.
3. Enable **Serve on Local Network** and **Require Authentication**, then generate a token under **Manage Tokens**.
4. Enter your server URL (e.g., `http://192.168.1.100:1234`) and API token in the app.

## Building from Source
```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Build minified release APK
./gradlew assembleRelease
```
