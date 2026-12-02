package com.novogence.lmstudioclient.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.novogence.lmstudioclient.api.LmStudioApiClient
import com.novogence.lmstudioclient.api.LmStudioModel
import com.novogence.lmstudioclient.api.ServerConfig
import com.novogence.lmstudioclient.data.ServerPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class ActiveOperation {
    NONE,
    REFRESHING,
    LOADING_MODEL,
    UNLOADING_MODEL,
    TESTING_CONNECTION
}

data class LmStudioUiState(
    val config: ServerConfig = ServerConfig(),
    val isConfigLoaded: Boolean = false,
    val isConnected: Boolean = false,
    val models: List<LmStudioModel> = emptyList(),
    val selectedModelKey: String? = null,
    val activeOperation: ActiveOperation = ActiveOperation.NONE,
    val errorMessage: String? = null,
    val snackbarMessage: String? = null
) {
    val isBusy: Boolean
        get() = activeOperation != ActiveOperation.NONE

    val loadedModels: List<LmStudioModel>
        get() = models.filter { it.isLoaded }

    val activeLoadedModel: LmStudioModel?
        get() = loadedModels.firstOrNull()

    val selectedModel: LmStudioModel?
        get() = models.firstOrNull { it.key == selectedModelKey }

    val defaultModel: LmStudioModel?
        get() = config.defaultModelKey?.let { key -> models.firstOrNull { it.key == key } }
}

class LmStudioViewModel(application: Application) : AndroidViewModel(application) {

    private val preferences = ServerPreferences(application)
    private val apiClient = LmStudioApiClient()

    private val _uiState = MutableStateFlow(LmStudioUiState())
    val uiState: StateFlow<LmStudioUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val initialConfig = preferences.configFlow.first()
            _uiState.update {
                it.copy(
                    config = initialConfig,
                    isConfigLoaded = true
                )
            }
            if (initialConfig.isConfigured) {
                refreshModels()
            }
        }

        viewModelScope.launch {
            preferences.configFlow.collect { config ->
                _uiState.update { it.copy(config = config, isConfigLoaded = true) }
            }
        }
    }

    fun selectModel(modelKey: String) {
        _uiState.update { it.copy(selectedModelKey = modelKey, errorMessage = null) }
    }

    fun clearSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun setUnloadPreviousOnLoad(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setUnloadPreviousOnLoad(enabled)
        }
    }

    fun saveAndTestServerConfig(
        rawBaseUrl: String,
        rawApiKey: String,
        onSuccess: () -> Unit
    ) {
        val normalizedUrl = LmStudioApiClient.normalizeBaseUrl(rawBaseUrl)
        val trimmedKey = rawApiKey.trim()

        if (normalizedUrl.isBlank()) {
            _uiState.update { it.copy(errorMessage = "Please enter the LM Studio server URL.") }
            return
        }
        if (trimmedKey.isBlank()) {
            _uiState.update { it.copy(errorMessage = "An API key is required.") }
            return
        }

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeOperation = ActiveOperation.TESTING_CONNECTION,
                    errorMessage = null
                )
            }

            val result = apiClient.listModels(normalizedUrl, trimmedKey)
            result.onSuccess { models ->
                preferences.saveServerCredentials(normalizedUrl, trimmedKey)
                val defaultKey = _uiState.value.config.defaultModelKey
                val preferredSelection = pickInitialSelection(models, defaultKey, currentSelection = null)
                _uiState.update {
                    it.copy(
                        isConnected = true,
                        models = models,
                        selectedModelKey = preferredSelection,
                        activeOperation = ActiveOperation.NONE,
                        errorMessage = null,
                        snackbarMessage = "Connected to LM Studio (${models.size} models found)"
                    )
                }
                onSuccess()
            }.onFailure { error ->
                _uiState.update {
                    it.copy(
                        isConnected = false,
                        activeOperation = ActiveOperation.NONE,
                        errorMessage = error.message ?: "Failed to connect to LM Studio server."
                    )
                }
            }
        }
    }

    fun refreshModels(preferLoadedSelection: Boolean = true) {
        val config = _uiState.value.config
        if (!config.isConfigured) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeOperation = ActiveOperation.REFRESHING,
                    errorMessage = null
                )
            }

            apiClient.listModels(config.baseUrl, config.apiKey)
                .onSuccess { models ->
                    val currentSelection = if (preferLoadedSelection) null else _uiState.value.selectedModelKey
                    val nextSelection = pickInitialSelection(
                        models = models,
                        defaultKey = config.defaultModelKey,
                        currentSelection = currentSelection
                    )
                    _uiState.update {
                        it.copy(
                            isConnected = true,
                            models = models,
                            selectedModelKey = nextSelection,
                            activeOperation = ActiveOperation.NONE,
                            errorMessage = null
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            isConnected = false,
                            activeOperation = ActiveOperation.NONE,
                            errorMessage = error.message ?: "Unable to reach LM Studio server."
                        )
                    }
                }
        }
    }

    fun loadSelectedModel() {
        val target = _uiState.value.selectedModel ?: return
        loadModelByKey(target.key, target.displayName)
    }

    fun loadDefaultModel() {
        val defaultModel = _uiState.value.defaultModel ?: return
        _uiState.update { it.copy(selectedModelKey = defaultModel.key) }
        loadModelByKey(defaultModel.key, defaultModel.displayName)
    }

    private fun loadModelByKey(modelKey: String, displayName: String) {
        val state = _uiState.value
        val config = state.config
        if (!config.isConfigured) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeOperation = ActiveOperation.LOADING_MODEL,
                    errorMessage = null
                )
            }

            // Optionally unload other currently loaded models before loading the new one
            if (config.unloadPreviousOnLoad) {
                val otherLoadedInstances = state.loadedModels
                    .filter { it.key != modelKey }
                    .flatMap { it.loadedInstances }

                for (instance in otherLoadedInstances) {
                    val unloadResult = apiClient.unloadModel(
                        baseUrl = config.baseUrl,
                        apiKey = config.apiKey,
                        instanceId = instance.instanceId
                    )
                    if (unloadResult.isFailure) {
                        _uiState.update {
                            it.copy(
                                activeOperation = ActiveOperation.NONE,
                                errorMessage = "Failed to unload previous model: ${unloadResult.exceptionOrNull()?.message}"
                            )
                        }
                        return@launch
                    }
                }
            }

            apiClient.loadModel(config.baseUrl, config.apiKey, modelKey)
                .onSuccess {
                    val refreshed = apiClient.listModels(config.baseUrl, config.apiKey)
                    val updatedModels = refreshed.getOrElse { _uiState.value.models }
                    _uiState.update {
                        it.copy(
                            isConnected = true,
                            models = updatedModels,
                            selectedModelKey = modelKey,
                            activeOperation = ActiveOperation.NONE,
                            errorMessage = null,
                            snackbarMessage = "Loaded $displayName"
                        )
                    }
                }
                .onFailure { error ->
                    _uiState.update {
                        it.copy(
                            activeOperation = ActiveOperation.NONE,
                            errorMessage = error.message ?: "Failed to load $displayName."
                        )
                    }
                }
        }
    }

    fun unloadCurrentModel() {
        val state = _uiState.value
        val config = state.config
        val loadedModel = state.activeLoadedModel ?: return
        if (!config.isConfigured) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    activeOperation = ActiveOperation.UNLOADING_MODEL,
                    errorMessage = null
                )
            }

            var lastError: Throwable? = null
            for (instance in loadedModel.loadedInstances) {
                val result = apiClient.unloadModel(
                    baseUrl = config.baseUrl,
                    apiKey = config.apiKey,
                    instanceId = instance.instanceId
                )
                if (result.isFailure) {
                    lastError = result.exceptionOrNull()
                    break
                }
            }

            if (lastError != null) {
                _uiState.update {
                    it.copy(
                        activeOperation = ActiveOperation.NONE,
                        errorMessage = lastError.message ?: "Failed to unload ${loadedModel.displayName}."
                    )
                }
            } else {
                val refreshed = apiClient.listModels(config.baseUrl, config.apiKey)
                val updatedModels = refreshed.getOrElse { _uiState.value.models }
                _uiState.update {
                    it.copy(
                        isConnected = true,
                        models = updatedModels,
                        activeOperation = ActiveOperation.NONE,
                        errorMessage = null,
                        snackbarMessage = "Unloaded ${loadedModel.displayName}"
                    )
                }
            }
        }
    }

    fun setSelectedAsDefault() {
        val selected = _uiState.value.selectedModel ?: return
        viewModelScope.launch {
            preferences.saveDefaultModel(selected.key)
            _uiState.update {
                it.copy(snackbarMessage = "${selected.displayName} set as default model")
            }
        }
    }

    private fun pickInitialSelection(
        models: List<LmStudioModel>,
        defaultKey: String?,
        currentSelection: String?
    ): String? {
        if (models.isEmpty()) return null
        if (currentSelection != null && models.any { it.key == currentSelection }) {
            return currentSelection
        }
        return models.firstOrNull { it.isLoaded }?.key
            ?: defaultKey?.takeIf { key -> models.any { it.key == key } }
            ?: models.first().key
    }
}
