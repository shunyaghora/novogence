package com.novogence.lmstudioclient

import com.novogence.lmstudioclient.api.LmStudioApiClient
import com.novogence.lmstudioclient.api.LmStudioModel
import com.novogence.lmstudioclient.api.LoadedModelInstance
import com.novogence.lmstudioclient.api.ServerConfig
import com.novogence.lmstudioclient.ui.LmStudioUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LmStudioClientTest {

    @Test
    fun normalizeBaseUrl_addsHttpAndStripsTrailingSlash() {
        assertEquals("http://192.168.1.50:1234", LmStudioApiClient.normalizeBaseUrl(" 192.168.1.50:1234/ "))
        assertEquals("https://lm.example.com", LmStudioApiClient.normalizeBaseUrl("https://lm.example.com///"))
        assertEquals("", LmStudioApiClient.normalizeBaseUrl("   "))
    }

    @Test
    fun serverConfig_requiresBothUrlAndApiKey() {
        assertFalse(ServerConfig(baseUrl = "http://192.168.1.50:1234", apiKey = "").isConfigured)
        assertFalse(ServerConfig(baseUrl = "", apiKey = "secret-token").isConfigured)
        assertTrue(ServerConfig(baseUrl = "http://192.168.1.50:1234", apiKey = "secret-token").isConfigured)
    }

    @Test
    fun modelMetadataAndLoadedState_areComputedCorrectly() {
        val loaded = LmStudioModel(
            key = "meta/llama-3.1-8b-instruct",
            displayName = "Llama 3.1 8B Instruct",
            quantizationName = "Q4_K_M",
            paramsString = "8B",
            sizeBytes = 5_368_709_120L,
            loadedInstances = listOf(LoadedModelInstance(instanceId = "meta/llama-3.1-8b-instruct", contextLength = 8192))
        )
        val idle = LmStudioModel(
            key = "qwen/qwen2.5-7b-instruct",
            displayName = "Qwen 2.5 7B Instruct"
        )

        assertTrue(loaded.isLoaded)
        assertEquals("meta/llama-3.1-8b-instruct", loaded.primaryInstanceId)
        assertEquals("5.0 GB", loaded.formattedSize)
        assertEquals("8B • Q4_K_M • 5.0 GB", loaded.metadataSummary)

        assertFalse(idle.isLoaded)
        assertNull(idle.primaryInstanceId)

        val state = LmStudioUiState(
            config = ServerConfig(
                baseUrl = "http://192.168.1.50:1234",
                apiKey = "token",
                defaultModelKey = idle.key
            ),
            models = listOf(loaded, idle),
            selectedModelKey = loaded.key
        )

        assertEquals(loaded, state.activeLoadedModel)
        assertEquals(loaded, state.selectedModel)
        assertEquals(idle, state.defaultModel)
    }
}
