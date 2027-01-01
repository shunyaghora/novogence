package com.novogence.novoring.actions

import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.KeyEvent
import android.content.Intent

/**
 * Executes phone control [ActionBinding]s and provides subtle haptic cues for recording & triggers.
 */
class PhoneActionExecutor(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    suspend fun execute(binding: ActionBinding): ActionExecutionResult {
        val result = when (binding.type) {
            ActionType.NONE -> ActionExecutionResult(true, "No action assigned")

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
            ActionType.CLOSE_APP -> withAccessibility("Close App") { it.closeCurrentApp() }
            ActionType.GO_HOME -> withAccessibilitySync("Home") { it.actionHome() }
            ActionType.GO_BACK -> withAccessibilitySync("Back") { it.actionBack() }
            ActionType.OPEN_RECENTS -> withAccessibilitySync("Recents") { it.actionRecents() }
            ActionType.SWITCH_LAST_APP -> withAccessibility("Switch Last App") { it.switchLastApp() }

            ActionType.PLAY_PAUSE -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "Play / Pause")
            ActionType.NEXT_TRACK -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_NEXT, "Next Track")
            ActionType.PREV_TRACK -> sendMediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "Previous Track")
            ActionType.VOLUME_UP -> adjustVolume(AudioManager.ADJUST_RAISE, "Volume Up")
            ActionType.VOLUME_DOWN -> adjustVolume(AudioManager.ADJUST_LOWER, "Volume Down")
            ActionType.MUTE_TOGGLE -> adjustVolume(AudioManager.ADJUST_TOGGLE_MUTE, "Mute Toggle")
            ActionType.CAMERA_SHUTTER -> sendMediaKey(KeyEvent.KEYCODE_CAMERA, "Camera Shutter")

            ActionType.OPEN_NOTIFICATIONS -> withAccessibilitySync("Notifications") { it.actionNotifications() }
            ActionType.OPEN_QUICK_SETTINGS -> withAccessibilitySync("Quick Settings") { it.actionQuickSettings() }
            ActionType.TAKE_SCREENSHOT -> withAccessibilitySync("Screenshot") { it.actionScreenshot() }
            ActionType.LOCK_SCREEN -> withAccessibilitySync("Lock Screen") { it.actionLockScreen() }
        }

        if (binding.type != ActionType.NONE) {
            vibrate(if (result.success) HapticCue.TICK else HapticCue.ERROR)
        }
        return result
    }

    enum class HapticCue { TICK, DOUBLE, ERROR }

    fun vibrate(cue: HapticCue) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            val effect = when (cue) {
                HapticCue.TICK -> VibrationEffect.createOneShot(28L, 140)
                HapticCue.DOUBLE -> VibrationEffect.createWaveform(longArrayOf(0L, 35L, 65L, 35L), -1)
                HapticCue.ERROR -> VibrationEffect.createWaveform(longArrayOf(0L, 80L, 45L, 80L), -1)
            }
            vibrator.vibrate(effect)
        } catch (_: Exception) {
        }
    }

    private suspend fun withAccessibility(
        label: String,
        block: suspend (NovoRingAccessibilityService) -> Boolean,
    ): ActionExecutionResult {
        val svc = NovoRingAccessibilityService.instance
            ?: return ActionExecutionResult(false, "Enable Accessibility Service in Ring tab")
        return try {
            val ok = block(svc)
            if (ok) ActionExecutionResult(true, "$label executed")
            else ActionExecutionResult(false, "$label cancelled")
        } catch (e: Exception) {
            ActionExecutionResult(false, "$label failed: ${e.message}")
        }
    }

    private fun withAccessibilitySync(
        label: String,
        block: (NovoRingAccessibilityService) -> Boolean,
    ): ActionExecutionResult {
        val svc = NovoRingAccessibilityService.instance
            ?: return ActionExecutionResult(false, "Enable Accessibility Service in Ring tab")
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
            return ActionExecutionResult(false, "Pick an app first")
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

    private fun sendMediaKey(keyCode: Int, label: String): ActionExecutionResult = try {
        val now = SystemClock.uptimeMillis()
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
        audioManager.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        ActionExecutionResult(true, "$label sent")
    } catch (e: Exception) {
        ActionExecutionResult(false, "$label failed: ${e.message}")
    }

    private fun adjustVolume(direction: Int, label: String): ActionExecutionResult = try {
        audioManager.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
        ActionExecutionResult(true, label)
    } catch (e: Exception) {
        ActionExecutionResult(false, "$label failed: ${e.message}")
    }
}
