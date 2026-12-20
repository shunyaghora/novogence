package com.novogence.novoring.actions

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent

/**
 * Executes phone control [ActionBinding]s using:
 * - [AudioManager] for media playback, volume, mute, and shutter key events
 * - [PackageManager] for launching chosen apps
 * - [NovoRingAccessibilityService] for scrolling, tapping, back/home/recents, and closing apps
 */
class PhoneActionExecutor(
    private val context: Context,
    private val onTogglePause: () -> Boolean,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    suspend fun execute(binding: ActionBinding, hapticsEnabled: Boolean): ActionExecutionResult {
        val result = when (binding.type) {
            ActionType.NONE -> ActionExecutionResult(true, "Unassigned")

            ActionType.SCROLL_DOWN -> withAccessibility("Scroll Down") {
                it.scroll(NovoRingAccessibilityService.ScrollDirection.DOWN)
            }
            ActionType.SCROLL_UP -> withAccessibility("Scroll Up") {
                it.scroll(NovoRingAccessibilityService.ScrollDirection.UP)
            }
            ActionType.SCROLL_LEFT -> withAccessibility("Scroll Left") {
                it.scroll(NovoRingAccessibilityService.ScrollDirection.LEFT)
            }
            ActionType.SCROLL_RIGHT -> withAccessibility("Scroll Right") {
                it.scroll(NovoRingAccessibilityService.ScrollDirection.RIGHT)
            }

            ActionType.TAP_CENTER -> withAccessibility("Tap Center") {
                it.tapNormalized(0.5f, 0.5f)
            }
            ActionType.DOUBLE_TAP_CENTER -> withAccessibility("Double Tap Center") {
                it.doubleTapCenter()
            }
            ActionType.LONG_PRESS_CENTER -> withAccessibility("Long Press Center") {
                it.tapNormalized(0.5f, 0.5f, durationMs = 650L)
            }
            ActionType.TAP_CUSTOM_POINT -> withAccessibility("Tap Custom Point") {
                it.tapNormalized(binding.customXPercent, binding.customYPercent)
            }

            ActionType.OPEN_APP -> launchApp(binding.targetPackage, binding.targetAppLabel)
            ActionType.CLOSE_APP -> withAccessibility("Close App") {
                it.closeCurrentApp()
            }
            ActionType.GO_HOME -> withAccessibilitySync("Home") { it.actionHome() }
            ActionType.GO_BACK -> withAccessibilitySync("Back") { it.actionBack() }
            ActionType.OPEN_RECENTS -> withAccessibilitySync("Recents") { it.actionRecents() }
            ActionType.SWITCH_LAST_APP -> withAccessibility("Switch Last App") {
                it.switchLastApp()
            }

            ActionType.PLAY_PAUSE -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Play / Pause")
            ActionType.NEXT_TRACK -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "Next Track")
            ActionType.PREV_TRACK -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous Track")
            ActionType.VOLUME_UP -> adjustVolume(AudioManager.ADJUST_RAISE, "Volume Up")
            ActionType.VOLUME_DOWN -> adjustVolume(AudioManager.ADJUST_LOWER, "Volume Down")
            ActionType.MUTE_TOGGLE -> adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, "Mute Toggle")
            ActionType.CAMERA_SHUTTER -> sendMediaKey(KeyEvent.KEYCODE_CAMERA, "Camera Shutter key sent")

            ActionType.OPEN_NOTIFICATIONS -> withAccessibilitySync("Notifications") {
                it.actionNotifications()
            }
            ActionType.OPEN_QUICK_SETTINGS -> withAccessibilitySync("Quick Settings") {
                it.actionQuickSettings()
            }
            ActionType.TAKE_SCREENSHOT -> withAccessibilitySync("Screenshot") {
                it.actionScreenshot()
            }
            ActionType.LOCK_SCREEN -> withAccessibilitySync("Lock Screen") {
                it.actionLockScreen()
            }

            ActionType.TOGGLE_GESTURE_PAUSE -> {
                val nowArmed = onTogglePause()
                ActionExecutionResult(true, if (nowArmed) "Gestures armed" else "Gestures paused")
            }
        }

        if (hapticsEnabled && binding.type != ActionType.NONE) {
            vibrate(
                if (binding.type == ActionType.TOGGLE_GESTURE_PAUSE) HapticKind.DOUBLE
                else if (result.success) HapticKind.TICK
                else HapticKind.ERROR
            )
        }
        return result
    }

    private suspend fun withAccessibility(
        label: String,
        block: suspend (NovoRingAccessibilityService) -> Boolean,
    ): ActionExecutionResult {
        val svc = NovoRingAccessibilityService.instance
            ?: return ActionExecutionResult(false, "Enable NovoRing Accessibility Service first")
        return try {
            val ok = block(svc)
            if (ok) ActionExecutionResult(true, "$label executed")
            else ActionExecutionResult(false, "$label cancelled by system")
        } catch (e: Exception) {
            ActionExecutionResult(false, "$label failed: ${e.message}")
        }
    }

    private fun withAccessibilitySync(
        label: String,
        block: (NovoRingAccessibilityService) -> Boolean,
    ): ActionExecutionResult {
        val svc = NovoRingAccessibilityService.instance
            ?: return ActionExecutionResult(false, "Enable NovoRing Accessibility Service first")
        return try {
            val ok = block(svc)
            if (ok) ActionExecutionResult(true, "$label executed")
            else ActionExecutionResult(false, "$label unavailable on this Android version")
        } catch (e: Exception) {
            ActionExecutionResult(false, "$label failed: ${e.message}")
        }
    }

    private fun launchApp(packageName: String?, label: String?): ActionExecutionResult {
        if (packageName.isNullOrBlank()) {
            return ActionExecutionResult(false, "Pick an app in Gestures tab first")
        }
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return ActionExecutionResult(false, "App not installed: ${label ?: packageName}")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return try {
            context.startActivity(intent)
            ActionExecutionResult(true, "Opened ${label ?: packageName}")
        } catch (e: Exception) {
            ActionExecutionResult(false, "Launch failed: ${e.message}")
        }
    }

    private fun sendMediaKey(keyCode: Int, label: String): ActionExecutionResult {
        return try {
            val now = SystemClock.uptimeMillis()
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
            ActionExecutionResult(true, "$label dispatched")
        } catch (e: Exception) {
            ActionExecutionResult(false, "$label failed: ${e.message}")
        }
    }

    private fun adjustVolume(direction: Int, label: String): ActionExecutionResult {
        return try {
            audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            ActionExecutionResult(true, label)
        } catch (e: Exception) {
            ActionExecutionResult(false, "$label failed: ${e.message}")
        }
    }

    private enum class HapticKind { TICK, DOUBLE, ERROR }

    private fun vibrate(kind: HapticKind) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            val effect = when (kind) {
                HapticKind.TICK -> VibrationEffect.createOneShot(28L, 140)
                HapticKind.DOUBLE -> VibrationEffect.createWaveform(longArrayOf(0L, 35L, 65L, 35L), -1)
                HapticKind.ERROR -> VibrationEffect.createWaveform(longArrayOf(0L, 90L, 45L, 90L), -1)
            }
            vibrator.vibrate(effect)
        } catch (_: Exception) {
        }
    }
}
