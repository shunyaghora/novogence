package com.novogence.novobot.phoneuse.service

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.novogence.novobot.phoneuse.overlay.TaskOverlayManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Accessibility service enabling NovoBot to observe on-screen UI hierarchies and perform
 * user-authorized automated phone actions. Strictly local-only: no debug broadcast receivers
 * and no external file logging.
 */
class NovoBotAccessibilityService : AccessibilityService() {

    val idleWaiter = IdleWaiter { SystemClock.uptimeMillis() }
    val controller = AccessibilityDeviceController()

    var overlay: TaskOverlayManager? = null
        private set

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        _connected.value = true
        overlay?.destroy()
        val manager = TaskOverlayManager(this)
        overlay = manager
        controller.overlay = manager
        refreshIgnoredWindows()
    }

    fun isConnectionLive(): Boolean = try {
        serviceInfo != null && windows != null
    } catch (_: RuntimeException) {
        false
    }

    /**
     * Verifies Accessibility windows are live and refreshes ignored overlay/system windows
     * so automation recovers cleanly after OEM memory pressure or permission dialogs.
     */
    fun verifyWindowState(): Boolean {
        return try {
            if (serviceInfo == null) return false
            refreshIgnoredWindows()
            windows != null
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val type = e.eventType
        if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            refreshIgnoredWindows()
        }
        idleWaiter.onEvent(e.packageName, type, e.windowId, e.className)
    }

    private fun refreshIgnoredWindows() {
        val ws = try {
            windows ?: return
        } catch (_: RuntimeException) {
            return
        }
        val m = resources.displayMetrics
        val screenArea = m.widthPixels.toLong() * m.heightPixels
        val r = Rect()
        val ignored = HashSet<Int>()
        for (w in ws) {
            val noise = when (w.type) {
                AccessibilityWindowInfo.TYPE_INPUT_METHOD,
                AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY,
                AccessibilityWindowInfo.TYPE_MAGNIFICATION_OVERLAY,
                AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER,
                -> true
                AccessibilityWindowInfo.TYPE_SYSTEM -> {
                    w.getBoundsInScreen(r)
                    r.width().toLong() * r.height() * SMALL_SYSTEM_WINDOW < screenArea
                }
                else -> false
            }
            if (noise) ignored.add(w.id)
        }
        idleWaiter.ignoredWindows = ignored
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        clear()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clear()
        super.onDestroy()
    }

    @Volatile
    private var onDisconnectedCallback: (() -> Unit)? = null

    fun setOnDisconnectedListener(listener: (() -> Unit)?) {
        onDisconnectedCallback = listener
    }

    private fun clear() {
        onDisconnectedCallback?.invoke()
        onDisconnectedCallback = null
        overlay?.destroy()
        overlay = null
        controller.overlay = null
        if (instance === this) {
            instance = null
            _connected.value = false
        }
    }

    companion object {
        private const val SMALL_SYSTEM_WINDOW = 4

        @Volatile
        var instance: NovoBotAccessibilityService? = null
            private set

        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
    }
}
