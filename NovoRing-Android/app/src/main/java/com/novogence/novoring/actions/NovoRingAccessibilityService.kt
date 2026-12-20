package com.novogence.novoring.actions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Local-only AccessibilityService for NovoRing phone control actions.
 * Privacy note: `canRetrieveWindowContent` is false — this service never reads screen text
 * or UI hierarchies; it only dispatches user-configured gestures and global navigation actions.
 */
class NovoRingAccessibilityService : AccessibilityService() {

    @Volatile
    var currentPackage: String? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (!pkg.isNullOrBlank()) {
                currentPackage = pkg
            }
        }
    }

    override fun onInterrupt() {
        // No ongoing speech/feedback to interrupt.
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        _connected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        _connected.value = false
        super.onDestroy()
    }

    private fun screenBounds(): Rect {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds
        } else {
            val dm = resources.displayMetrics
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    suspend fun scroll(direction: ScrollDirection): Boolean {
        val b = screenBounds()
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val cx = b.left + w * 0.5f
        val cy = b.top + h * 0.5f

        val (startX, startY, endX, endY) = when (direction) {
            ScrollDirection.DOWN -> floatArrayOf(cx, b.top + h * 0.72f, cx, b.top + h * 0.28f)
            ScrollDirection.UP -> floatArrayOf(cx, b.top + h * 0.28f, cx, b.top + h * 0.72f)
            ScrollDirection.RIGHT -> floatArrayOf(b.left + w * 0.80f, cy, b.left + w * 0.20f, cy)
            ScrollDirection.LEFT -> floatArrayOf(b.left + w * 0.20f, cy, b.left + w * 0.80f, cy)
        }
        return dispatchStroke(startX, startY, endX, endY, durationMs = 280L)
    }

    suspend fun tapNormalized(xPct: Float, yPct: Float, durationMs: Long = 60L): Boolean {
        val b = screenBounds()
        val x = b.left + b.width() * xPct.coerceIn(0.02f, 0.98f)
        val y = b.top + b.height() * yPct.coerceIn(0.02f, 0.98f)
        return dispatchStroke(x, y, x, y, durationMs)
    }

    suspend fun doubleTapCenter(): Boolean {
        val first = tapNormalized(0.5f, 0.5f, durationMs = 45L)
        if (!first) return false
        delay(95L)
        return tapNormalized(0.5f, 0.5f, durationMs = 45L)
    }

    suspend fun closeCurrentApp(): Boolean {
        val recentsOpened = performGlobalAction(GLOBAL_ACTION_RECENTS)
        if (!recentsOpened) return performGlobalAction(GLOBAL_ACTION_HOME)
        delay(420L)
        val b = screenBounds()
        val cx = b.left + b.width() * 0.5f
        val startY = b.top + b.height() * 0.65f
        val endY = b.top + b.height() * 0.14f
        val swiped = dispatchStroke(cx, startY, cx, endY, durationMs = 220L)
        delay(220L)
        if (!swiped) {
            return performGlobalAction(GLOBAL_ACTION_HOME)
        }
        return true
    }

    suspend fun switchLastApp(): Boolean {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return false
        delay(200L)
        return performGlobalAction(GLOBAL_ACTION_RECENTS)
    }

    fun actionHome(): Boolean = performGlobalAction(GLOBAL_ACTION_HOME)
    fun actionBack(): Boolean = performGlobalAction(GLOBAL_ACTION_BACK)
    fun actionRecents(): Boolean = performGlobalAction(GLOBAL_ACTION_RECENTS)
    fun actionNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    fun actionQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    fun actionScreenshot(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
        } else {
            false
        }

    fun actionLockScreen(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
        } else {
            false
        }

    private suspend fun dispatchStroke(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): Boolean = suspendCancellableCoroutine { cont ->
        val path = Path().apply {
            moveTo(startX, startY)
            if (startX != endX || startY != endY) {
                lineTo(endX, endY)
            }
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs.coerceIn(20L, 2_000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            },
            null,
        )
        if (!dispatched && cont.isActive) {
            cont.resume(false)
        }
    }

    enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

    companion object {
        @Volatile
        var instance: NovoRingAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
    }
}
