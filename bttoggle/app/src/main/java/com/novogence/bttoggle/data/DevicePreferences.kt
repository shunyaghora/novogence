package com.novogence.bttoggle.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.novogence.bttoggle.bluetooth.SavedDevice
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "bt_toggle_prefs")

class DevicePreferences(private val context: Context) {

    private object Keys {
        val DEVICE_NAME = stringPreferencesKey("saved_device_name")
        val DEVICE_ADDRESS = stringPreferencesKey("saved_device_address")
    }

    val savedDeviceFlow: Flow<SavedDevice?> = context.dataStore.data.map { prefs ->
        val address = prefs[Keys.DEVICE_ADDRESS]
        val name = prefs[Keys.DEVICE_NAME]
        if (!address.isNullOrBlank()) {
            SavedDevice(
                name = name?.takeIf { it.isNotBlank() } ?: address,
                address = address
            )
        } else {
            null
        }
    }

    suspend fun saveDevice(name: String, address: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DEVICE_NAME] = name
            prefs[Keys.DEVICE_ADDRESS] = address
        }
    }

    suspend fun clearDevice() {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.DEVICE_NAME)
            prefs.remove(Keys.DEVICE_ADDRESS)
        }
    }
}
