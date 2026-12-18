package com.novogence.novobot.phoneuse.service

/**
 * Security policy governing what URIs and intents open_uri may launch.
 * Refuses access to NovoBot's own private files, FileProvider URIs, and internal components.
 */
object OpenUriPolicy {
    fun refusal(uri: String, ownPackage: String): String? {
        val lower = uri.lowercase()
        val pkg = ownPackage.lowercase()
        if ("content://$pkg" in lower) return "This app's own files cannot be opened."
        if (!lower.startsWith("intent:")) return null
        val extras = lower.substringAfter("#intent;", "").split(';')
        for (part in extras) {
            val target = when {
                part.startsWith("component=") -> part.removePrefix("component=").substringBefore('/')
                part.startsWith("package=") -> part.removePrefix("package=")
                else -> continue
            }
            if (target == pkg) return "This app's own screens cannot be opened."
        }
        return null
    }

    fun launchFlags(action: String?): Int =
        if (action?.startsWith("android.settings.") == true) NEW_TASK or CLEAR_TASK else NEW_TASK

    const val NEW_TASK = 0x10000000
    const val CLEAR_TASK = 0x00008000
}
