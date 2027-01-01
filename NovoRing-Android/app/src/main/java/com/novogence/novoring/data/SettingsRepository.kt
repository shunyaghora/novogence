package com.novogence.novoring.data

import android.content.Context
import com.novogence.novoring.actions.ActionBinding
import com.novogence.novoring.actions.DefaultMappings
import com.novogence.novoring.ble.RingBleConfig
import com.novogence.novoring.gesture.GestureConfig
import com.novogence.novoring.gesture.RingGesture
import com.novogence.novoring.gesture.TrainedGesture
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Local-only SharedPreferences store for NovoRing configuration.
 */
class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadBleConfig(): RingBleConfig {
        val raw = prefs.getString(KEY_BLE_CONFIG, null) ?: return RingBleConfig()
        return runCatching { json.decodeFromString<RingBleConfig>(raw) }.getOrDefault(RingBleConfig())
    }

    fun saveBleConfig(config: RingBleConfig) {
        prefs.edit().putString(KEY_BLE_CONFIG, json.encodeToString(config)).apply()
    }

    fun loadGestureConfig(): GestureConfig {
        val raw = prefs.getString(KEY_GESTURE_CONFIG, null) ?: return GestureConfig()
        return runCatching { json.decodeFromString<GestureConfig>(raw) }.getOrDefault(GestureConfig())
    }

    fun saveGestureConfig(config: GestureConfig) {
        prefs.edit().putString(KEY_GESTURE_CONFIG, json.encodeToString(config)).apply()
    }

    fun loadMappings(): Map<RingGesture, ActionBinding> {
        val defaults = DefaultMappings.defaults()
        val raw = prefs.getString(KEY_MAPPINGS, null) ?: return defaults
        val decoded = runCatching { json.decodeFromString<Map<RingGesture, ActionBinding>>(raw) }
            .getOrNull() ?: return defaults
        return defaults + decoded
    }

    fun saveMappings(mappings: Map<RingGesture, ActionBinding>) {
        prefs.edit().putString(KEY_MAPPINGS, json.encodeToString(mappings)).apply()
    }

    fun loadTrainedGestures(): List<TrainedGesture> {
        val raw = prefs.getString(KEY_TRAINED_GESTURES, null) ?: return emptyList()
        return runCatching { json.decodeFromString<List<TrainedGesture>>(raw) }.getOrDefault(emptyList())
    }

    fun saveTrainedGestures(gestures: List<TrainedGesture>) {
        prefs.edit().putString(KEY_TRAINED_GESTURES, json.encodeToString(gestures)).apply()
    }

    fun loadTrainedActionTriggersEnabled(): Boolean =
        prefs.getBoolean(KEY_TRAINED_ACTION_TRIGGERS, true)

    fun saveTrainedActionTriggersEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_TRAINED_ACTION_TRIGGERS, enabled).apply()
    }

    fun loadHapticsEnabled(): Boolean = prefs.getBoolean(KEY_HAPTICS, true)
    fun saveHapticsEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HAPTICS, enabled).apply()
    }

    fun loadForegroundServiceEnabled(): Boolean = prefs.getBoolean(KEY_FOREGROUND_SERVICE, true)
    fun saveForegroundServiceEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FOREGROUND_SERVICE, enabled).apply()
    }

    fun loadArmed(): Boolean = prefs.getBoolean(KEY_ARMED, true)
    fun saveArmed(armed: Boolean) {
        prefs.edit().putBoolean(KEY_ARMED, armed).apply()
    }

    companion object {
        private const val PREFS_NAME = "novoring_settings"
        private const val KEY_BLE_CONFIG = "ble_config"
        private const val KEY_GESTURE_CONFIG = "gesture_config"
        private const val KEY_MAPPINGS = "gesture_mappings"
        private const val KEY_TRAINED_GESTURES = "trained_gestures"
        private const val KEY_TRAINED_ACTION_TRIGGERS = "trained_action_triggers_enabled"
        private const val KEY_HAPTICS = "haptics_enabled"
        private const val KEY_FOREGROUND_SERVICE = "foreground_service_enabled"
        private const val KEY_ARMED = "gestures_armed"
    }
}
