package com.novogence.novoring.actions

import kotlinx.serialization.Serializable

@Serializable
enum class ActionCategory(val displayName: String) {
    SCROLLING("Scrolling"),
    TAP("Tap & Press"),
    APPS_NAV("Apps & Navigation"),
    MEDIA("Media & Camera"),
    SYSTEM("System"),
}

@Serializable
enum class ActionType(
    val displayName: String,
    val description: String,
    val category: ActionCategory,
    val requiresAccessibility: Boolean = false,
) {
    NONE("No Action", "Recognize gesture only", ActionCategory.SYSTEM, requiresAccessibility = false),

    // Scrolling
    SCROLL_DOWN("Scroll Down", "Swipe up to advance feeds or pages", ActionCategory.SCROLLING, requiresAccessibility = true),
    SCROLL_UP("Scroll Up", "Swipe down to scroll back up", ActionCategory.SCROLLING, requiresAccessibility = true),
    SCROLL_LEFT("Scroll Left", "Swipe right to previous page/tab", ActionCategory.SCROLLING, requiresAccessibility = true),
    SCROLL_RIGHT("Scroll Right", "Swipe left to next page/tab", ActionCategory.SCROLLING, requiresAccessibility = true),

    // Tapping
    TAP_CENTER("Tap Center", "Single tap at the center of the screen", ActionCategory.TAP, requiresAccessibility = true),
    DOUBLE_TAP_CENTER("Double Tap Center", "Double tap center of the screen", ActionCategory.TAP, requiresAccessibility = true),
    LONG_PRESS_CENTER("Long Press Center", "Hold screen center for 650 ms", ActionCategory.TAP, requiresAccessibility = true),
    TAP_CUSTOM_POINT("Tap Custom Point", "Tap chosen screen coordinates (X%, Y%)", ActionCategory.TAP, requiresAccessibility = true),

    // Apps & Navigation
    OPEN_APP("Open App", "Launch a chosen installed app", ActionCategory.APPS_NAV, requiresAccessibility = false),
    CLOSE_APP("Close Current App", "Open Recents and swipe away active app", ActionCategory.APPS_NAV, requiresAccessibility = true),
    GO_HOME("Go Home", "Return to the home screen", ActionCategory.APPS_NAV, requiresAccessibility = true),
    GO_BACK("Go Back", "Navigate back", ActionCategory.APPS_NAV, requiresAccessibility = true),
    OPEN_RECENTS("Open Recents", "Show recent apps switcher", ActionCategory.APPS_NAV, requiresAccessibility = true),
    SWITCH_LAST_APP("Switch Last App", "Quick-switch to previous app", ActionCategory.APPS_NAV, requiresAccessibility = true),

    // Media & Camera
    PLAY_PAUSE("Play / Pause", "Toggle media playback", ActionCategory.MEDIA, requiresAccessibility = false),
    NEXT_TRACK("Next Track", "Skip to next track", ActionCategory.MEDIA, requiresAccessibility = false),
    PREV_TRACK("Previous Track", "Return to previous track", ActionCategory.MEDIA, requiresAccessibility = false),
    VOLUME_UP("Volume Up", "Increase media volume", ActionCategory.MEDIA, requiresAccessibility = false),
    VOLUME_DOWN("Volume Down", "Decrease media volume", ActionCategory.MEDIA, requiresAccessibility = false),
    MUTE_TOGGLE("Mute / Unmute", "Toggle audio mute", ActionCategory.MEDIA, requiresAccessibility = false),
    CAMERA_SHUTTER("Camera Shutter", "Send camera shutter key event", ActionCategory.MEDIA, requiresAccessibility = false),

    // System
    OPEN_NOTIFICATIONS("Notifications", "Pull down notification shade", ActionCategory.SYSTEM, requiresAccessibility = true),
    OPEN_QUICK_SETTINGS("Quick Settings", "Open quick settings tiles", ActionCategory.SYSTEM, requiresAccessibility = true),
    TAKE_SCREENSHOT("Take Screenshot", "Capture screen (Android 9+)", ActionCategory.SYSTEM, requiresAccessibility = true),
    LOCK_SCREEN("Lock Screen", "Turn off & lock display (Android 9+)", ActionCategory.SYSTEM, requiresAccessibility = true),
}

@Serializable
data class ActionBinding(
    val type: ActionType = ActionType.NONE,
    val targetPackage: String? = null,
    val targetAppLabel: String? = null,
    val customXPercent: Float = 0.5f,
    val customYPercent: Float = 0.5f,
) {
    fun label(): String = when (type) {
        ActionType.OPEN_APP -> targetAppLabel?.let { "Open $it" } ?: "Open App"
        ActionType.TAP_CUSTOM_POINT -> "Tap (${(customXPercent * 100).toInt()}%, ${(customYPercent * 100).toInt()}%)"
        else -> type.displayName
    }
}

data class ActionExecutionResult(
    val success: Boolean,
    val message: String,
)
