package com.novogence.novobot.data.models

import kotlinx.serialization.Serializable
import java.net.URI
import java.util.UUID

@Serializable
enum class ReasoningLevel(val apiValue: String?, val label: String) {
    OFF("none", "Off"),
    LOW("low", "Low"),
    MEDIUM("medium", "Medium"),
    HIGH("high", "High"),
    AUTO(null, "Auto")
}

@Serializable
data class KeyValuePair(
    val id: String = UUID.randomUUID().toString(),
    val key: String = "",
    val value: String = ""
)

@Serializable
data class APIProviderConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val baseURL: String,
    val customHeaders: List<KeyValuePair> = emptyList(),
    val allowSelfSignedTLS: Boolean = false,
    val manualModelIDs: List<String> = emptyList()
) {
    val normalizedBaseURL: String
        get() {
            var trimmed = baseURL.trim()
            while (trimmed.endsWith("/")) {
                trimmed = trimmed.dropLast(1)
            }
            return try {
                val uri = URI(trimmed)
                if (uri.scheme.isNullOrBlank() || uri.host.isNullOrBlank()) {
                    trimmed
                } else if (uri.path.isNullOrEmpty() || uri.path == "/") {
                    "$trimmed/v1"
                } else {
                    trimmed
                }
            } catch (_: Exception) {
                trimmed
            }
        }

    fun endpointURL(path: String): String? {
        val base = normalizedBaseURL
        if (base.isBlank()) return null
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val full = base + cleanPath
        return try {
            val uri = URI(full)
            if (uri.scheme == "http" || uri.scheme == "https") full else null
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        fun defaultLMStudio(): APIProviderConfig = APIProviderConfig(
            name = "LM Studio",
            baseURL = "http://192.168.1.50:1234/v1",
            customHeaders = emptyList(),
            allowSelfSignedTLS = false
        )
    }
}

@Serializable
data class ModelInfo(
    val id: String,
    val ownedBy: String? = null
)

@Serializable
data class GenerationSettings(
    val systemPrompt: String = "You are NovoBot, a helpful, concise, and accurate local-first AI assistant with Android phone automation capabilities.",
    val temperature: Double = 0.7,
    val topP: Double = 0.95,
    val maxTokens: Int? = null,
    val timeoutSeconds: Double = 120.0,
    val maxToolIterations: Int = 40,
    val maxDocumentCharacters: Int = 60_000,
    val enableImageOCR: Boolean = false,
    val enableScannedPDFOCR: Boolean = true,
    val preFetchWebSearchFallback: Boolean = true,
    val reasoningLevel: ReasoningLevel = ReasoningLevel.AUTO
)

@Serializable
data class AppConfig(
    val providers: List<APIProviderConfig> = listOf(APIProviderConfig.defaultLMStudio()),
    val defaultProviderID: String? = null,
    val defaultModelID: String? = null,
    val generation: GenerationSettings = GenerationSettings(),
    val mcpServers: List<MCPServerConfig> = emptyList(),
    val a2aAgents: List<A2AAgentConfig> = emptyList(),
    val phoneUseEnabledByDefault: Boolean = true,
    val phoneUseVisionScreenshots: Boolean = true,
    val manualFocusDialogEnabled: Boolean = false,
    val scrollDistanceFraction: Float = 0.6f,
    val completionSoundUri: String? = null,
    val completionSoundTitle: String? = null,
    val webSearchEnabledByDefault: Boolean = false,
    val doubleTapNewChatEnabled: Boolean = true,
    val useKeystoreForSecrets: Boolean = true,
    val additionalSkillTreeUris: List<String> = emptyList(),
    val defaultEnabledSkillIDs: Set<String> = emptySet(),
    val defaultSourceDir: String = DEFAULT_SOURCE_DIR,
    val defaultDestinationDir: String = DEFAULT_DESTINATION_DIR,
    val defaultDriveFolder: String = DEFAULT_DRIVE_FOLDER
) {
    fun normalized(): AppConfig {
        val safeProviders = providers.ifEmpty { listOf(APIProviderConfig.defaultLMStudio()) }
        val safeDefaultProvider = defaultProviderID?.takeIf { id -> safeProviders.any { it.id == id } }
            ?: safeProviders.first().id
        val safeSourceDir = defaultSourceDir.trim().trimEnd('/').ifEmpty { DEFAULT_SOURCE_DIR }
        val safeDestDir = defaultDestinationDir.trim().trimEnd('/').ifEmpty { DEFAULT_DESTINATION_DIR }
        val safeDriveFolder = defaultDriveFolder.replace('\\', '/').trim().trim('/').trim()
            .ifEmpty { DEFAULT_DRIVE_FOLDER }
        return copy(
            providers = safeProviders,
            defaultProviderID = safeDefaultProvider,
            defaultSourceDir = safeSourceDir,
            defaultDestinationDir = safeDestDir,
            defaultDriveFolder = safeDriveFolder
        )
    }

    companion object {
        const val DEFAULT_SOURCE_DIR = "/storage/emulated/0/Download"
        const val DEFAULT_DESTINATION_DIR = "/storage/emulated/0/Download"
        const val DEFAULT_DRIVE_FOLDER = "NovoBot"
    }
}
