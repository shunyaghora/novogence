# NovoRing for Android

Smart-ring Bluetooth Low Energy (BLE) accelerometer receiver and finger-gesture controller for Android by **NOVOGENCE**. Strictly local-only: **no `INTERNET` permission**, no cloud sync, and no health/vitals tracking.

## Analysis of PulseLoopAndroid

NovoRing was created after analyzing [`foureight84/PulseLoopAndroid`](https://github.com/foureight84/PulseLoopAndroid) (Android port of [`saksham2001/PulseLoopiOS`](https://github.com/saksham2001/PulseLoopiOS)):

- **What was present in `PulseLoopAndroid`:** A clean, battle-tested BLE transport layer (`RingBLEClient.kt`, `WearableDriver.kt`, `SubscriptionSetupGate.kt`, `AdvertisementMatcher`, `ColmiProtocol.kt`, `RingProtocol.kt`) handling six health-focused ring families (Jring/56ff, Colmi/QRing, CRP/Moyoung, YCBT, LuckRing, RWfit).
- **Critical finding:** `PulseLoopAndroid` does **not** include raw accelerometer streaming, IMU decoding, or gesture recognition in any of its six drivers (only an unused `RingCommandID.CAMERA_MODE(0x07u)` enum entry exists in `RingProtocol.kt`).
- **What NovoRing kept (trimmed strictly to BLE motion/gesture transport):**
  - Serialized FIFO GATT operation queue with retry, ACK timeout, and wedged-slot reconnect recovery
  - `requestConnectionPriority(HIGH)` + `requestMtu(512)` → `onMtuChanged` → `discoverServices()` serialization with fallback and settle delay
  - `AdvertisementMatcher` (restoring Android `ScanRecord`'s stripped little-endian company-ID prefix)
  - Characteristic write-type selection from properties (`WRITE_TYPE_DEFAULT` vs `WRITE_TYPE_NO_RESPONSE`)
  - Clean `disconnect → 500 ms → refresh() → close()` teardown + `BluetoothAdapter.ACTION_STATE_CHANGED` handling
  - Colmi/Yawell Nordic-UART UUIDs & 16-byte checksum framing (no keepalive `0x3A` on Colmi)
  - Jring/56ff UUIDs, 20-byte framing, `0x48` app ID, `0x4B` bind handshake, and Jring-only 15 s `0x3A` keepalive
- **What NovoRing added:**
  - Colmi `0xA1` raw accelerometer streaming (`0xA1 0x04` enable, `0xA1 0x02` disable, `0xA1 0x03` poll/decode) supporting both 12-bit signed nibble-packed Y/Z/X (STK8321, ±4g default) and 16-bit LE X/Y/Z formats
  - Jring/56ff `0x07` Camera/Shutter trigger decoding + toggle
  - Configurable Generic BLE Accelerometer driver (custom Service/Notify/Write UUIDs, LE16 or INT8 XYZ, payload offset)
  - API 33+ `onCharacteristicChanged`/`writeCharacteristic`/`writeDescriptor` overloads alongside legacy API 26–32 support
  - Pure-Kotlin `SignalProcessor` (adaptive gravity low-pass filter, axis remapping, left-hand mirror, DC bias calibration, Hz estimator) and `GestureDetectorEngine` (Single/Double/Triple Tap, Flick Up/Down/Left/Right, Twist CW/CCW, Shake)
  - `NovoRingAccessibilityService` (`canRetrieveWindowContent="false"` — never reads screen contents) + `AudioManager` media controls + `PackageManager` app launcher
  - `RingForegroundService` (`connectedDevice`) with Arm/Pause and Disconnect notification controls
  - Live **Raw BLE Packet Console**, **Accelerometer Waveform Chart**, **Phone IMU Simulator** (50 Hz phone accelerometer fallback for testing without patched ring firmware), and **Quick Test Triggers**

> **Hardware / Firmware Note:** Stock Colmi R02/R06/R10 firmware throttles `0xA1` raw accelerometer notifications to roughly **1 Hz**, which is too slow for responsive taps/flicks. NovoRing displays a warning banner when measured stream rate is below 12 Hz. For responsive ring gestures, use higher-rate firmware (such as community ~50 Hz builds) or test end-to-end with the built-in **Phone IMU Simulator**.

## Supported Phone Actions

- **Scrolling:** Scroll Down, Scroll Up, Scroll Left, Scroll Right
- **Tap & Press:** Tap Center, Double Tap Center, Long Press Center, Tap Custom Point `(X%, Y%)`
- **Apps & Navigation:** Open App (searchable launcher picker), Close Current App (Recents + swipe away with Home fallback), Go Home, Go Back, Open Recents, Switch Last App
- **Media & Camera:** Play / Pause, Next Track, Previous Track, Volume Up, Volume Down, Mute / Unmute, Camera Shutter
- **System & Control:** Notifications, Quick Settings, Take Screenshot (Android 9+), Lock Screen (Android 9+), Pause / Resume Gestures

## Default Gesture Mappings

| Gesture | Default Action |
|---|---|
| Single Tap | Tap Center |
| Double Tap | Play / Pause |
| Triple Tap | Pause / Resume Gestures |
| Flick Up | Scroll Down |
| Flick Down | Scroll Up |
| Flick Left | Previous Track |
| Flick Right | Next Track |
| Twist Clockwise | Volume Up |
| Twist Counter-Clockwise | Volume Down |
| Shake | Go Home |
| Ring Shutter Event (`0x07`) | Camera Shutter |

## Build & Test

```bash
./gradlew testDebugUnitTest assembleDebug
```

- Min SDK: 26 (Android 8.0) · Target / Compile SDK: 35 · Kotlin 2.0.21 · Jetpack Compose + Material 3

## Attribution & License

BLE transport patterns, `SubscriptionSetupGate`, `AdvertisementMatcher`, and Colmi/56ff UUID & framing definitions are adapted from:

> PulseLoop Android — <https://github.com/foureight84/PulseLoopAndroid>, ported from
> PulseLoop by Saksham Bhutani — <https://github.com/saksham2001/PulseLoopiOS>

Licensed under **Creative Commons Attribution 4.0 International (CC BY 4.0)**. See [LICENSE](LICENSE).
