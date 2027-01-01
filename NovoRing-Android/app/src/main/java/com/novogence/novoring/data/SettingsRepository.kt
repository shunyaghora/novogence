package com.novogence.novoring.data

import android.content.Context
import com.novogence.novoring.gesture.TrainedGesture
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Minimal local-only SharedPreferences store for trained gestures, trigger switch, and last ring.
 */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadTrainedGestures(): List<TrainedGesture> {
        val raw = prefs.getString(KEY_TRAINED_GESTURES_V2, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<TrainedGesture>>(raw) }.getOrDefault(emptyList())
    }

    fun saveTrainedGestures(gestures: List<TrainedGesture>) {
        prefs.edit().putString(KEY_TRAINED_GESTURES_V2, json.encodeToString(gestures)).apply()
    }

    fun loadTriggersEnabled(): Boolean = prefs.getBoolean(KEY_TRIGGERS_ENABLED, true)

    fun saveTriggersEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRIGGERS_ENABLED, enabled).apply()
    }

    fun loadRecordingReps(): Int = prefs.getInt(KEY_RECORDING_REPS, DEFAULT_RECORDING_REPS)
        .coerceIn(MIN_RECORDING_REPS, MAX_RECORDING_REPS)

    fun saveRecordingReps(reps: Int) {
        prefs.edit().putInt(KEY_RECORDING_REPS, reps.coerceIn(MIN_RECORDING_REPS, MAX_RECORDING_REPS)).apply()
    }

    fun loadMatchThreshold(): Float = prefs.getFloat(KEY_MATCH_THRESHOLD, DEFAULT_MATCH_THRESHOLD)
        .coerceIn(MIN_MATCH_THRESHOLD, MAX_MATCH_THRESHOLD)

    fun saveMatchThreshold(threshold: Float) {
        prefs.edit().putFloat(KEY_MATCH_THRESHOLD, threshold.coerceIn(MIN_MATCH_THRESHOLD, MAX_MATCH_THRESHOLD)).apply()
    }

    fun loadLastDeviceAddress(): String? = prefs.getString(KEY_LAST_DEVICE_ADDRESS, null)
    fun loadLastDeviceName(): String? = prefs.getString(KEY_LAST_DEVICE_NAME, null)

    fun saveLastDevice(address: String, name: String) {
        prefs.edit()
            .putString(KEY_LAST_DEVICE_ADDRESS, address)
            .putString(KEY_LAST_DEVICE_NAME, name)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "novoring_settings"
        private const val KEY_TRAINED_GESTURES_V2 = "trained_gestures_v2"
        private const val KEY_TRIGGERS_ENABLED = "triggers_enabled"
        private const val KEY_RECORDING_REPS = "recording_reps"
        private const val KEY_MATCH_THRESHOLD = "match_threshold"
        private const val KEY_LAST_DEVICE_ADDRESS = "last_device_address"
        private const val KEY_LAST_DEVICE_NAME = "last_device_name"

        const val MIN_RECORDING_REPS = 1
        const val MAX_RECORDING_REPS = 10
        const val DEFAULT_RECORDING_REPS = 5

        const val MIN_MATCH_THRESHOLD = 0.50f
        const val MAX_MATCH_THRESHOLD = 0.95f
        const val DEFAULT_MATCH_THRESHOLD = 0.80f
    }
}
