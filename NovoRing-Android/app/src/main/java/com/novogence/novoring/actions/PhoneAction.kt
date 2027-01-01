package com.novogence.novoring.actions

import com.novogence.novoring.gesture.RingGesture
import kotlinx.serialization.Serializable

@Serializable
enum class ActionCategory(val displayName: String) {
    SCROLLING("Scrolling"),
    TAP("Tap & Press"),
    APPS_NAV("Apps & Navigation"),
    MEDIA("Media & Camera"),
    SYSTEM("System"),
    CONTROL("NovoRing Control"),
}

@Serializable
enum class ActionType(
    val displayName: String,
    val description: String,
    val category: ActionCategory,
    val requiresAccessibility: Boolean = false,
) {
    NONE("Unassigned", "Do nothing", ActionCategory.CONTROL, requiresAccessibility = false),

    // Scrolling
    SCROLL_DOWN("Scroll Down", "Swipe up to advance feeds, reels, or pages", ActionCategory.SCROLLING, requiresAccessibility = true),
    SCROLL_UP("Scroll Up", "Swipe down to scroll back up", ActionCategory.SCROLLING, requiresAccessibility = true),
    SCROLL_LEFT("Scroll Left", "Swipe right to go to previous page/tab", ActionCategory.SCROLLING, requiresAccessibility = true),
    SCROLL_RIGHT("Scroll Right", "Swipe left to go to next page/tab", ActionCategory.SCROLLING, requiresAccessibility = true),

    // Tapping
    TAP_CENTER("Tap Center", "Single tap at the center of the screen", ActionCategory.TAP, requiresAccessibility = true),
    DOUBLE_TAP_CENTER("Double Tap Center", "Double tap center (e.g., like video / zoom)", ActionCategory.TAP, requiresAccessibility = true),
    LONG_PRESS_CENTER("Long Press Center", "Hold screen center for 650 ms", ActionCategory.TAP, requiresAccessibility = true),
    TAP_CUSTOM_POINT("Tap Custom Point", "Tap saved screen coordinates (X%, Y%)", ActionCategory.TAP, requiresAccessibility = true),

    // Apps & Navigation
    OPEN_APP("Open App", "Launch a chosen installed app", ActionCategory.APPS_NAV, requiresAccessibility = false),
    CLOSE_APP("Close Current App", "Open Recents and swipe away active app", ActionCategory.APPS_NAV, requiresAccessibility = true),
    GO_HOME("Go Home", "Return to the home screen", ActionCategory.APPS_NAV, requiresAccessibility = true),
    GO_BACK("Go Back", "Navigate back", ActionCategory.APPS_NAV, requiresAccessibility = true),
    OPEN_RECENTS("Open Recents", "Show recent apps switcher", ActionCategory.APPS_NAV, requiresAccessibility = true),
    SWITCH_LAST_APP("Switch Last App", "Quick-switch to previous app", ActionCategory.APPS_NAV, requiresAccessibility = true),

    // Media & Camera
    PLAY_PAUSE("Play / Pause", "Toggle media playback", ActionCategory.MEDIA, requiresAccessibility = false),
    NEXT_TRACK("Next Track", "Skip to next song or episode", ActionCategory.MEDIA, requiresAccessibility = false),
    PREV_TRACK("Previous Track", "Return to previous track", ActionCategory.MEDIA, requiresAccessibility = false),
    VOLUME_UP("Volume Up", "Increase media volume", ActionCategory.MEDIA, requiresAccessibility = false),
    VOLUME_DOWN("Volume Down", "Decrease media volume", ActionCategory.MEDIA, requiresAccessibility = false),
    MUTE_TOGGLE("Mute / Unmute", "Toggle media audio mute", ActionCategory.MEDIA, requiresAccessibility = false),
    CAMERA_SHUTTER("Camera Shutter", "Send camera/media shutter key event", ActionCategory.MEDIA, requiresAccessibility = false),

    // System
    OPEN_NOTIFICATIONS("Notifications", "Pull down notification shade", ActionCategory.SYSTEM, requiresAccessibility = true),
    OPEN_QUICK_SETTINGS("Quick Settings", "Open quick settings tiles", ActionCategory.SYSTEM, requiresAccessibility = true),
    TAKE_SCREENSHOT("Take Screenshot", "Capture screen (Android 9+)", ActionCategory.SYSTEM, requiresAccessibility = true),
    LOCK_SCREEN("Lock Screen", "Turn off & lock display (Android 9+)", ActionCategory.SYSTEM, requiresAccessibility = true),

    // Meta
    TOGGLE_GESTURE_PAUSE("Pause / Resume Gestures", "Temporarily arm or disarm action triggering", ActionCategory.CONTROL, requiresAccessibility = false),
}

@Serializable
data class ActionBinding(
    val type: ActionType,
    val targetPackage: String? = null,
    val targetAppLabel: String? = null,
    val customXPercent: Float = 0.5f,
    val customYPercent: Float = 0.5f,
) {
    fun label(): String = when (type) {
        ActionType.OPEN_APP -> targetAppLabel?.let { "Open $it" } ?: "Open App (pick app)"
        ActionType.TAP_CUSTOM_POINT -> "Tap (${(customXPercent * 100).toInt()}%, ${(customYPercent * 100).toInt()}%)"
        else -> type.displayName
    }
}

data class ActionExecutionResult(
    val success: Boolean,
    val message: String,
)

data class ActionLogEntry(
    val id: Long,
    val timestampMs: Long,
    val gesture: RingGesture? = null,
    val gestureName: String = gesture?.displayName ?: "Custom Gesture",
    val peakG: Float = 0f,
    val confidence: Float? = null,
    val actionLabel: String,
    val success: Boolean,
    val detail: String,
)

object DefaultMappings {
    fun defaults(): Map<RingGesture, ActionBinding> = mapOf(
        RingGesture.SINGLE_TAP to ActionBinding(ActionType.TAP_CENTER),
        RingGesture.DOUBLE_TAP to ActionBinding(ActionType.PLAY_PAUSE),
        RingGesture.TRIPLE_TAP to ActionBinding(ActionType.TOGGLE_GESTURE_PAUSE),
        RingGesture.FLICK_UP to ActionBinding(ActionType.SCROLL_DOWN),
        RingGesture.FLICK_DOWN to ActionBinding(ActionType.SCROLL_UP),
        RingGesture.FLICK_LEFT to ActionBinding(ActionType.PREV_TRACK),
        RingGesture.FLICK_RIGHT to ActionBinding(ActionType.NEXT_TRACK),
        RingGesture.TWIST_CW to ActionBinding(ActionType.VOLUME_UP),
        RingGesture.TWIST_CCW to ActionBinding(ActionType.VOLUME_DOWN),
        RingGesture.SHAKE to ActionBinding(ActionType.GO_HOME),
        RingGesture.RING_SHUTTER to ActionBinding(ActionType.CAMERA_SHUTTER),
    )
}
