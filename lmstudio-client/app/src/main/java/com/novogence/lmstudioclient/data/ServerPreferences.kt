package com.novogence.lmstudioclient.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.novogence.lmstudioclient.api.ServerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "lm_studio_client_prefs"
)

class ServerPreferences(private val context: Context) {

    private object Keys {
        val BASE_URL = stringPreferencesKey("server_base_url")
        val API_KEY = stringPreferencesKey("server_api_key")
        val DEFAULT_MODEL_KEY = stringPreferencesKey("default_model_key")
        val UNLOAD_PREVIOUS_ON_LOAD = booleanPreferencesKey("unload_previous_on_load")
    }

    val configFlow: Flow<ServerConfig> = context.dataStore.data.map { prefs ->
        ServerConfig(
            baseUrl = prefs[Keys.BASE_URL].orEmpty(),
            apiKey = prefs[Keys.API_KEY].orEmpty(),
            defaultModelKey = prefs[Keys.DEFAULT_MODEL_KEY]?.takeIf { it.isNotBlank() },
            unloadPreviousOnLoad = prefs[Keys.UNLOAD_PREVIOUS_ON_LOAD] ?: true
        )
    }

    suspend fun saveServerCredentials(baseUrl: String, apiKey: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.BASE_URL] = baseUrl
            prefs[Keys.API_KEY] = apiKey
        }
    }

    suspend fun saveDefaultModel(modelKey: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DEFAULT_MODEL_KEY] = modelKey
        }
    }

    suspend fun setUnloadPreviousOnLoad(enabled: Boolean) {
        context.dataStore.edit { prefs ->
            prefs[Keys.UNLOAD_PREVIOUS_ON_LOAD] = enabled
        }
    }
}
