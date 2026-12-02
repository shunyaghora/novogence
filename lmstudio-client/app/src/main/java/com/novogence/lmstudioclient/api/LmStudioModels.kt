package com.novogence.lmstudioclient.api

import java.util.Locale

data class LoadedModelInstance(
    val instanceId: String,
    val contextLength: Int? = null,
    val flashAttention: Boolean? = null
)

data class LmStudioModel(
    val key: String,
    val displayName: String,
    val type: String = "llm",
    val publisher: String = "",
    val architecture: String = "",
    val quantizationName: String? = null,
    val paramsString: String? = null,
    val sizeBytes: Long = 0L,
    val loadedInstances: List<LoadedModelInstance> = emptyList()
) {
    val isLoaded: Boolean
        get() = loadedInstances.isNotEmpty()

    val primaryInstanceId: String?
        get() = loadedInstances.firstOrNull()?.instanceId

    val formattedSize: String
        get() {
            if (sizeBytes <= 0L) return ""
            val gb = sizeBytes / (1024.0 * 1024.0 * 1024.0)
            return if (gb >= 1.0) {
                String.format(Locale.US, "%.1f GB", gb)
            } else {
                val mb = sizeBytes / (1024.0 * 1024.0)
                String.format(Locale.US, "%.0f MB", mb)
            }
        }

    val metadataSummary: String
        get() = listOfNotNull(
            paramsString?.takeIf { it.isNotBlank() },
            quantizationName?.takeIf { it.isNotBlank() },
            formattedSize.takeIf { it.isNotBlank() }
        ).joinToString(" • ")
}

data class ServerConfig(
    val baseUrl: String = "",
    val apiKey: String = "",
    val defaultModelKey: String? = null,
    val unloadPreviousOnLoad: Boolean = true
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && apiKey.isNotBlank()
}
