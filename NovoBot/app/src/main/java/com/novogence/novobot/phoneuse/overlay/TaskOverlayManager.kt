package com.novogence.novobot.phoneuse.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import com.novogence.novobot.phoneuse.service.OverlayHooks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * Unobtrusive top-centered floating HUD pill shown during automated phone-use tasks.
 * Uses TYPE_ACCESSIBILITY_OVERLAY so it requires no extra overlay permission when Accessibility is active,
 * hides automatically during screenshots, and offers instant Pause/Resume and Stop controls.
 */
class TaskOverlayManager(private val service: NovoBotAccessibilityService) : OverlayHooks {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hudView: View? = null
    private var statusDot: View? = null
    private var statusText: TextView? = null
    private var pauseButton: TextView? = null
    private var isShowing = false

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    @Volatile
    var onStopRequested: (() -> Unit)? = null

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), service.resources.displayMetrics).toInt()

    fun show(status: String = "NovoBot active") {
        mainHandler.post {
            if (!service.isConnectionLive()) return@post
            if (hudView == null) {
                hudView = buildHudView()
            }
            statusText?.text = status
            updatePauseAppearance()
            if (!isShowing) {
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(42)
                }
                try {
                    service.idleWaiter.ownWindowsChanged()
                    wm.addView(hudView, params)
                    isShowing = true
                } catch (_: Exception) {
                    isShowing = false
                }
            }
        }
    }

    fun updateStatus(status: String) {
        mainHandler.post {
            statusText?.text = status
            if (!isShowing) show(status)
        }
    }

    fun setPaused(paused: Boolean) {
        _paused.value = paused
        mainHandler.post { updatePauseAppearance() }
    }

    fun hide() {
        _paused.value = false
        mainHandler.post {
            val v = hudView ?: return@post
            if (isShowing) {
                try {
                    service.idleWaiter.ownWindowsChanged()
                    wm.removeView(v)
                } catch (_: Exception) {
                    // Ignore already removed view
                }
                isShowing = false
            }
        }
    }

    fun destroy() {
        hide()
        mainHandler.post {
            hudView = null
            statusDot = null
            statusText = null
            pauseButton = null
        }
    }

    private fun updatePauseAppearance() {
        val isPaused = _paused.value
        pauseButton?.text = if (isPaused) "Resume" else "Pause"
        (statusDot?.background as? GradientDrawable)?.setColor(
            if (isPaused) Color.parseColor("#F59E0B") else Color.parseColor("#10B981")
        )
    }

    private fun buildHudView(): View {
        val container = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#E6111827"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            elevation = dp(6).toFloat()
        }

        val dot = View(service).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#10B981"))
            }
        }
        statusDot = dot
        container.addView(dot)

        val label = TextView(service).apply {
            text = "NovoBot active"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            maxWidth = dp(180)
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10)
            }
        }
        statusText = label
        container.addView(label)

        val pauseBtn = TextView(service).apply {
            text = "Pause"
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#334155"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(6)
            }
            setOnClickListener {
                setPaused(!_paused.value)
            }
        }
        pauseButton = pauseBtn
        container.addView(pauseBtn)

        val stopBtn = TextView(service).apply {
            text = "Stop"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(dp(9), dp(4), dp(9), dp(4))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#DC2626"))
            }
            setOnClickListener {
                _paused.value = false
                onStopRequested?.invoke()
                hide()
            }
        }
        container.addView(stopBtn)

        return container
    }

    override suspend fun <T> passThrough(starts: List<Pair<Int, Int>>, block: suspend () -> T): T {
        return block()
    }

    override suspend fun <T> hiddenForCapture(block: suspend () -> T): T {
        val wasShowing = isShowing
        if (wasShowing) {
            withContext(Dispatchers.Main) { hudView?.visibility = View.INVISIBLE }
            delay(50)
        }
        return try {
            block()
        } finally {
            if (wasShowing) {
                withContext(Dispatchers.Main) { hudView?.visibility = View.VISIBLE }
            }
        }
    }

    override fun showTouch(x: Int, y: Int, x2: Int?, y2: Int?, long: Boolean) {
        // Keep HUD minimal and non-blocking; no intrusive touch overlay needed.
    }
}
