# NovoRing for Android

Smart-ring Bluetooth Low Energy (BLE) accelerometer receiver and finger-gesture controller for Android by **NOVOGENCE**. Strictly local-only: **no `INTERNET` permission**, no cloud sync, and no health/vitals tracking.

**Hardware / Firmware Note:** Stock Colmi R02/R06/R10 firmware throttles `0xA1` raw accelerometer notifications to roughly **1 Hz**, which is too slow for responsive taps/flicks. NovoRing displays a warning banner when measured stream rate is below 12 Hz. For responsive ring gestures, use higher-rate firmware (such as community ~50 Hz builds) or test end-to-end with the built-in **Phone IMU Simulator**.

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

## Gesture Training

1. Navigate to the **Gestures** tab.
2. Tap **Start Raw Data Mode** to begin receiving accelerometer data (from your connected BLE ring, or Phone IMU when no ring is paired).
3. Record a Gesture:
   - Tap **Start Recording**.
   - Perform your gesture (e.g., point up, tilt left, twist clockwise).
   - Tap **Stop Recording** (aim for 20–30+ samples).
   - Name and save your gesture.
4. Add Actions (optional):
   - Tap a saved gesture to expand details.
   - Select **Add Action** to configure triggers.
   - Actions trigger when the gesture is detected with **80%+ confidence**.
   - Toggle actions on/off using the **Action Triggers** switch.

## Build & Test

```bash
./gradlew testDebugUnitTest assembleDebug
```

- Min SDK: 26 (Android 8.0) · Target / Compile SDK: 35 · Kotlin 2.0.21 · Jetpack Compose + Material 3

## Attribution & License

BLE transport patterns, `SubscriptionSetupGate`, `AdvertisementMatcher`, and Colmi/56ff UUID & framing definitions are adapted from:

Licensed under **Creative Commons Attribution 4.0 International (CC BY 4.0)**. See [LICENSE](LICENSE).
