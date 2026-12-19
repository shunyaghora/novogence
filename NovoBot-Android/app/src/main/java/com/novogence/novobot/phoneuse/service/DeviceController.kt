package com.novogence.novobot.phoneuse.service

import com.novogence.novobot.phoneuse.screen.Bounds
import com.novogence.novobot.phoneuse.screen.ScreenSnapshot
import com.novogence.novobot.phoneuse.screen.UiNode

enum class GlobalAction { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS }

enum class SettleKind { ACTION, APP, LINK }

data class AppInfo(val packageName: String, val label: String)

data class ScreenMark(val index: Int, val bounds: Bounds)

class ServiceUnavailableException :
    IllegalStateException("NovoBot Accessibility Service is not enabled. Enable it in Android Accessibility Settings to use automated phone control.")

interface OverlayHooks {
    suspend fun <T> passThrough(starts: List<Pair<Int, Int>>, block: suspend () -> T): T
    suspend fun <T> hiddenForCapture(block: suspend () -> T): T
    fun showTouch(x: Int, y: Int, x2: Int? = null, y2: Int? = null, long: Boolean = false)
}

interface DeviceController {
    suspend fun snapshot(): ScreenSnapshot
    suspend fun screenshot(): ByteArray?
    suspend fun markedScreenshot(marks: List<ScreenMark>): ByteArray?
    suspend fun croppedScreenshot(region: Bounds): ByteArray? = null
    suspend fun canCaptureScreen(): Boolean
    suspend fun tap(x: Int, y: Int): Boolean
    suspend fun longPress(x: Int, y: Int): Boolean
    suspend fun click(node: UiNode, long: Boolean = false): Boolean
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 300): Boolean
    suspend fun pinch(x: Int, y: Int, zoomIn: Boolean, durationMs: Long = 350): Boolean
    fun planRotate(x: Int, y: Int, degrees: Int, spreadPx: Int? = null): TwoFingerGesture.Rotation?
    fun planTwoFingerSwipe(x1: Int, y1: Int, x2: Int, y2: Int): TwoFingerGesture.Swipe?
    suspend fun executeTwoFinger(plan: TwoFingerGesture, durationMs: Long = 350): Boolean
    suspend fun setText(node: UiNode, text: String): Boolean
    suspend fun imeEnter(node: UiNode): Boolean
    suspend fun scroll(node: UiNode?, direction: String): Boolean
    suspend fun scrollGesture(node: UiNode?, direction: String, durationMs: Long = 450L): Boolean = scroll(node, direction)
    suspend fun globalAction(action: GlobalAction): Boolean
    suspend fun launchApp(packageName: String, fresh: Boolean = false): Boolean
    suspend fun openUri(uri: String): Boolean
    suspend fun installedApps(): List<AppInfo>
    suspend fun waitForIdle(timeoutMs: Long = 1000)
    suspend fun settleAfterAction(baseline: String? = null, kind: SettleKind = SettleKind.ACTION): String
}
