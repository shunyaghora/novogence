# Preserve stack trace line numbers and source file names for crash reporting
-keepattributes SourceFile,LineNumberTable

# Keep Android Bluetooth framework classes invoked reflectively for A2DP/Headset control
-keep class android.bluetooth.BluetoothA2dp { *; }
-keep class android.bluetooth.BluetoothHeadset { *; }
-keep class android.bluetooth.BluetoothDevice { *; }

# Keep DataStore preferences keys and models
-keep class com.novogence.bttoggle.bluetooth.** { *; }
