# NovoRing for Android

Simple, local-only smart-ring gesture controller for Android by **NOVOGENCE**. No `INTERNET` permission, no cloud sync, and no health tracking.

## How It Works

1. **Connect** your BLE smart ring in the **Ring** tab — supports both **Yucheng YCBT** (`be940000`, e.g. SmartHealth R99) and **Colmi / QRing** (`6e40fff0` / `6e400001`) rings, plus **Use Phone Accelerometer** for testing without a ring.
2. In the **Gestures** tab, choose **Samples to Record** (`1–10`, default `5`) and tap **Record Gesture**:
   - Watch the live 3-axis accelerometer signal (`X`, `Y`, `Z`) in real time.
   - Repeat your gesture with guided pauses between repetitions.
   - Name your gesture, assign a phone action, and tap **Save Gesture**.
3. Adjust **Match Probability** (`50%–95%`, default `80%`) and perform any saved gesture to trigger its assigned action (toggle triggering anytime with the **Triggers** switch).

## Supported Phone Actions

- **Scrolling:** Scroll Down, Scroll Up, Scroll Left, Scroll Right
- **Tap & Press:** Tap Center, Double Tap Center, Long Press Center, Tap Custom Point `(X%, Y%)`
- **Apps & Navigation:** Open App, Close Current App, Go Home, Go Back, Open Recents, Switch Last App
- **Media & Camera:** Play / Pause, Next Track, Previous Track, Volume Up, Volume Down, Mute / Unmute, Camera Shutter
- **System:** Notifications, Quick Settings, Take Screenshot (Android 9+), Lock Screen (Android 9+)

## Build & Test

```bash
./gradlew testDebugUnitTest assembleRelease assembleDebug
```

- Min SDK: 26 (Android 8.0) · Target / Compile SDK: 35 · Kotlin 2.0.21 · Jetpack Compose + Material 3

## License

Licensed under **Creative Commons Attribution 4.0 International (CC BY 4.0)**. See [LICENSE](LICENSE).
