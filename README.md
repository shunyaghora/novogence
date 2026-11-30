# BT Toggle

A lightweight Android app (`com.novogence.bttoggle`) for one-tap connecting and disconnecting a preselected Bluetooth device (Bluetooth speakers, headphones, BLE devices, or Classic Bluetooth devices).

## Features
- **Large Round Toggle Button:** Clearly displays connection state with animated color transitions — **Green** when connected, **Red** when disconnected, and **Amber** while connecting.
- **Auto-Enable Bluetooth:** Automatically prompts to turn on Bluetooth before connecting if the Bluetooth service is off, then connects immediately once enabled.
- **Paired Device Picker:** Lists all previously paired Bluetooth devices on the phone (with Audio/BLE/Classic labels and live connected badges) and persists the selected target device using Jetpack DataStore.
- **Live State Sync:** Monitors Bluetooth adapter state, A2DP/Headset audio profile states, and ACL link events so the button stays in sync with external changes.

## Requirements
- Android 8.0 (API 26) or higher
- Physical Android device with Bluetooth hardware

## Building from Source

```bash
# Run unit tests
./gradlew testDebugUnitTest

# Build debug APK
./gradlew assembleDebug

# Build minified release APK (R8 + resource shrinking)
./gradlew assembleRelease
```

### Release Signing (Optional)
Create a `keystore.properties` file in the project root (ignored by Git):

```properties
storeFile=path/to/release.jks
storePassword=your_store_password
keyAlias=your_key_alias
keyPassword=your_key_password
```

### Installing via ADB
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Project Structure
```text
app/src/main/
├── AndroidManifest.xml
├── res/
│   ├── drawable-nodpi/ic_launcher_art.png
│   ├── mipmap-*/ic_launcher*.png
│   └── mipmap-anydpi-v26/ic_launcher*.xml
└── java/com/novogence/bttoggle/
    ├── MainActivity.kt
    ├── bluetooth/
    │   ├── BluetoothController.kt
    │   └── BluetoothModels.kt
    ├── data/
    │   └── DevicePreferences.kt
    └── ui/
        ├── BluetoothViewModel.kt
        ├── screens/
        │   ├── MainToggleScreen.kt
        │   └── DeviceSelectionScreen.kt
        └── theme/
            └── Theme.kt
```
