package com.novogence.novobot.phoneuse.overlay

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.novogence.novobot.MainActivity
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import com.novogence.novobot.phoneuse.service.OverlayHooks
import com.novogence.novobot.ui.components.LinkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Floating UI overlays managed by the Accessibility Service (`TYPE_ACCESSIBILITY_OVERLAY`):
 * 1. An unobtrusive top-centered status HUD pill with Pause/Resume and Stop controls.
 * 2. A true modal approval/denial dialog displayed over whichever app is currently in focus.
 *
 * Uses TYPE_ACCESSIBILITY_OVERLAY so it renders reliably over any app without requiring
 * extra overlay permissions or background activity launches.
 */
class TaskOverlayManager(private val service: NovoBotAccessibilityService) : OverlayHooks {

    private val wm = service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val powerManager = service.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    private var hudView: View? = null
    private var statusDot: View? = null
    private var statusText: TextView? = null
    private var pauseButton: TextView? = null
    private var isShowing = false

    private var approvalView: View? = null
    private var isApprovalShowing = false

    private var loginHandoffView: View? = null
    private var isLoginHandoffShowing = false
    private var loginHandoffCountdownRunnable: Runnable? = null

    private val _paused = MutableStateFlow(false)
    val paused: StateFlow<Boolean> = _paused.asStateFlow()

    @Volatile
    var onStopRequested: (() -> Unit)? = null

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), service.resources.displayMetrics).toInt()

    private fun isDarkMode(): Boolean {
        val uiMode = service.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return uiMode == Configuration.UI_MODE_NIGHT_YES
    }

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
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = dp(42)
                }
                try {
                    service.idleWaiter.ownWindowsChanged()
                    wm.addView(hudView, params)
                    isShowing = true
                    acquireWakeLock()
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
        releaseWakeLock()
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

    private fun acquireWakeLock() {
        try {
            val wl = wakeLock ?: powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "NovoBot:PhoneUseAutomation"
            ).apply {
                setReferenceCounted(false)
            }.also { wakeLock = it }
            if (!wl.isHeld) {
                wl.acquire(MAX_WAKE_LOCK_MS)
            }
        } catch (_: Exception) {
            // Keep running even if wake lock cannot be acquired
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
            // Ignore release errors
        }
    }

    /**
     * Shows a blocking, centered modal approval/denial dialog over the currently focused app.
     * Calls [onDisplayFailed] if the accessibility window cannot be attached so the caller can
     * fall back to an in-app modal dialog.
     */
    fun showApprovalModal(
        title: String,
        subtitle: String,
        riskSummary: String?,
        argumentsJSON: String,
        onResult: (Boolean) -> Unit,
        onDisplayFailed: () -> Unit = {}
    ) {
        val responded = AtomicBoolean(false)
        fun complete(approved: Boolean) {
            if (responded.compareAndSet(false, true)) {
                hideApprovalModal()
                onResult(approved)
            }
        }

        mainHandler.post {
            if (!service.isConnectionLive()) {
                onDisplayFailed()
                return@post
            }
            removeApprovalViewImmediate()

            var backdropRef: View? = null
            var cardParamsRef: WindowManager.LayoutParams? = null
            fun switchToNonBlockingBottomCard() {
                mainHandler.post {
                    val v = approvalView ?: return@post
                    val lp = cardParamsRef ?: (v.layoutParams as? WindowManager.LayoutParams) ?: return@post
                    backdropRef?.setBackgroundColor(Color.TRANSPARENT)
                    lp.height = WindowManager.LayoutParams.WRAP_CONTENT
                    lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    lp.flags = (lp.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) and
                        WindowManager.LayoutParams.FLAG_DIM_BEHIND.inv()
                    runCatching { wm.updateViewLayout(v, lp) }
                }
            }

            val modal = buildApprovalModalView(
                title = title,
                subtitle = subtitle,
                riskSummary = riskSummary,
                argumentsJSON = argumentsJSON,
                onApprove = { complete(true) },
                onDecline = { complete(false) },
                onLinkOpened = { switchToNonBlockingBottomCard() }
            )
            backdropRef = modal
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.CENTER
                dimAmount = 0.55f
            }
            cardParamsRef = params
            try {
                service.idleWaiter.ownWindowsChanged()
                wm.addView(modal, params)
                approvalView = modal
                isApprovalShowing = true
            } catch (_: Exception) {
                approvalView = null
                isApprovalShowing = false
                onDisplayFailed()
            }
        }
    }

    fun hideApprovalModal() {
        mainHandler.post {
            removeApprovalViewImmediate()
        }
    }

    private fun removeApprovalViewImmediate() {
        val v = approvalView ?: return
        if (isApprovalShowing) {
            try {
                service.idleWaiter.ownWindowsChanged()
                wm.removeView(v)
            } catch (_: Exception) {
                // Ignore already removed view
            }
        }
        approvalView = null
        isApprovalShowing = false
    }

    fun showLoginHandoffPrompt(
        message: String = "Please complete login in the app, then tap Resume.",
        title: String = "Login Required — Automation Paused",
        actionUrls: List<String> = emptyList(),
        autoResumeAfterSeconds: Int? = null,
        onAutoResume: (() -> Unit)? = null,
        onResume: () -> Unit,
        onStop: () -> Unit
    ) {
        val responded = AtomicBoolean(false)
        fun cancelCountdown() {
            loginHandoffCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
            loginHandoffCountdownRunnable = null
        }
        fun complete(resume: Boolean, isAutoResume: Boolean = false) {
            if (responded.compareAndSet(false, true)) {
                cancelCountdown()
                hideLoginHandoffPrompt()
                if (resume) {
                    show(if (isAutoResume) "Auto-resuming..." else "Resuming...")
                    if (isAutoResume && onAutoResume != null) {
                        onAutoResume()
                    } else {
                        onResume()
                    }
                } else {
                    hide()
                    onStop()
                }
            }
        }

        mainHandler.post {
            if (!service.isConnectionLive()) {
                onResume()
                return@post
            }
            // Hide the small status HUD so the Login Handoff card takes its place cleanly.
            hudView?.let { v ->
                if (isShowing) {
                    try {
                        wm.removeView(v)
                    } catch (_: Exception) {
                        // Ignore
                    }
                    isShowing = false
                }
            }
            removeLoginHandoffImmediate()

            val effectiveAutoResume = autoResumeAfterSeconds?.takeIf { it > 0 }
            val displayMessage = if (effectiveAutoResume != null) {
                "$message\nAuto-resuming in ${effectiveAutoResume}s if no response."
            } else {
                message
            }
            val (banner, resumeBtn) = buildLoginHandoffView(
                title = title,
                message = displayMessage,
                actionUrls = actionUrls,
                resumeLabel = if (effectiveAutoResume != null) "Resume (${effectiveAutoResume}s)" else "Resume",
                onResume = { complete(resume = true, isAutoResume = false) },
                onStop = { complete(resume = false, isAutoResume = false) }
            )
            val params = WindowManager.LayoutParams(
                minOf(service.resources.displayMetrics.widthPixels - dp(28), dp(420)),
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                // Keep FLAG_NOT_FOCUSABLE so the user can tap fields & type into the login screen underneath!
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                y = dp(36)
            }
            try {
                service.idleWaiter.ownWindowsChanged()
                wm.addView(banner, params)
                loginHandoffView = banner
                isLoginHandoffShowing = true
                acquireWakeLock()

                effectiveAutoResume?.let { startSeconds ->
                    val tick = object : Runnable {
                        var remaining = startSeconds
                        override fun run() {
                            if (responded.get() || !isLoginHandoffShowing) return
                            remaining -= 1
                            if (remaining <= 0) {
                                complete(resume = true, isAutoResume = true)
                            } else {
                                resumeBtn.text = "Resume (${remaining}s)"
                                mainHandler.postDelayed(this, 1000L)
                            }
                        }
                    }
                    loginHandoffCountdownRunnable = tick
                    mainHandler.postDelayed(tick, 1000L)
                }
            } catch (_: Exception) {
                cancelCountdown()
                loginHandoffView = null
                isLoginHandoffShowing = false
                onResume()
            }
        }
    }

    fun hideLoginHandoffPrompt() {
        mainHandler.post {
            removeLoginHandoffImmediate()
        }
    }

    private fun removeLoginHandoffImmediate() {
        loginHandoffCountdownRunnable?.let { mainHandler.removeCallbacks(it) }
        loginHandoffCountdownRunnable = null
        val v = loginHandoffView ?: return
        if (isLoginHandoffShowing) {
            try {
                service.idleWaiter.ownWindowsChanged()
                wm.removeView(v)
            } catch (_: Exception) {
                // Ignore
            }
        }
        loginHandoffView = null
        isLoginHandoffShowing = false
    }

    fun destroy() {
        hideLoginHandoffPrompt()
        hideApprovalModal()
        hide()
        mainHandler.post {
            hudView = null
            statusDot = null
            statusText = null
            pauseButton = null
        }
    }

    /**
     * Switches focus back to NovoBot once an automated phone-use task completes.
     * Invoking from the active AccessibilityService bypasses background activity launch limits.
     */
    fun bringNovoBotToFront() {
        mainHandler.post {
            val intent = Intent(service, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                )
            }
            runCatching { service.startActivity(intent) }
        }
    }

    private fun updatePauseAppearance() {
        val isPaused = _paused.value
        pauseButton?.text = if (isPaused) "Resume" else "Pause"
        (statusDot?.background as? GradientDrawable)?.setColor(
            if (isPaused) Color.parseColor("#F59E0B") else Color.parseColor("#10B981")
        )
    }

    private fun applyClickableLinks(
        textView: TextView,
        rawText: String,
        linkColor: Int,
        onLinkOpened: (() -> Unit)? = null
    ) {
        val matches = LinkUtils.findHttpUrlMatches(rawText)
        if (matches.isEmpty()) {
            textView.text = rawText
            return
        }
        val spannable = SpannableString(rawText)
        for (match in matches) {
            if (match.start in 0..rawText.length && match.endExclusive in match.start..rawText.length) {
                spannable.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            if (LinkUtils.openHttpUrl(service, match.url)) {
                                onLinkOpened?.invoke()
                            }
                        }

                        override fun updateDrawState(ds: TextPaint) {
                            ds.color = linkColor
                            ds.isUnderlineText = true
                        }
                    },
                    match.start,
                    match.endExclusive,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }
        textView.text = spannable
        textView.movementMethod = LinkMovementMethod.getInstance()
        textView.highlightColor = Color.TRANSPARENT
    }

    private fun buildApprovalModalView(
        title: String,
        subtitle: String,
        riskSummary: String?,
        argumentsJSON: String,
        onApprove: () -> Unit,
        onDecline: () -> Unit,
        onLinkOpened: (() -> Unit)? = null
    ): View {
        val dark = isDarkMode()
        val cardBg = if (dark) Color.parseColor("#FF18181B") else Color.parseColor("#FFFFFFFF")
        val cardStroke = if (dark) Color.parseColor("#33FFFFFF") else Color.parseColor("#1F000000")
        val textPrimary = if (dark) Color.parseColor("#FFF8FAFC") else Color.parseColor("#FF0F172A")
        val textSecondary = if (dark) Color.parseColor("#FFCBD5E1") else Color.parseColor("#FF475569")
        val codeBg = if (dark) Color.parseColor("#FF0F172A") else Color.parseColor("#FFF1F5F9")
        val riskBg = if (dark) Color.parseColor("#33F59E0B") else Color.parseColor("#1FF59E0B")
        val riskText = if (dark) Color.parseColor("#FFFCD34D") else Color.parseColor("#FFB45309")
        val declineBg = if (dark) Color.parseColor("#FF27272A") else Color.parseColor("#FFF1F5F9")
        val declineText = if (dark) Color.parseColor("#FFE2E8F0") else Color.parseColor("#FF334155")

        val backdrop = FrameLayout(service).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            isClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(20), dp(20), dp(20), dp(18))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(cardBg)
                setStroke(dp(1), cardStroke)
            }
            elevation = dp(12).toFloat()
        }

        // Header badge + title
        val headerRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(12)
            }
        }

        val badge = TextView(service).apply {
            text = "!"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FFD97706"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                marginEnd = dp(12)
            }
        }
        headerRow.addView(badge)

        val titleCol = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(service).apply {
            text = title
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.DEFAULT_BOLD
        })
        titleCol.addView(TextView(service).apply {
            text = subtitle
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        })
        headerRow.addView(titleCol)
        card.addView(headerRow)

        // Risk summary banner
        val linkColor = if (dark) Color.parseColor("#FF60A5FA") else Color.parseColor("#FF2563EB")
        val detectedUrls = LinkUtils.extractHttpUrls(
            listOfNotNull(subtitle, riskSummary, argumentsJSON).joinToString("\n")
        )
        if (!riskSummary.isNullOrBlank()) {
            val riskBox = TextView(service).apply {
                setTextColor(riskText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(riskBg)
                    setStroke(dp(1), Color.parseColor("#66F59E0B"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(12)
                }
                applyClickableLinks(this, riskSummary, linkColor, onLinkOpened)
            }
            card.addView(riskBox)
        }

        // Prominent visible & clickable OAuth / HTTP links ABOVE the scrollable payload so long JSON
        // never pushes the link or action buttons off-screen.
        if (detectedUrls.isNotEmpty()) {
            detectedUrls.take(3).forEach { url ->
                val isAuth = LinkUtils.isOAuthOrAuthUrl(url)
                val urlCard = LinearLayout(service).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(10).toFloat()
                        setColor(if (dark) Color.parseColor("#260284C7") else Color.parseColor("#140284C7"))
                        setStroke(dp(1), Color.parseColor("#660284C7"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(10)
                    }
                }
                urlCard.addView(TextView(service).apply {
                    text = url
                    setTextColor(linkColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Typeface.MONOSPACE
                    paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                    maxLines = 3
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(8)
                    }
                    setOnClickListener {
                        if (LinkUtils.openHttpUrl(service, url)) {
                            onLinkOpened?.invoke()
                        }
                    }
                })
                urlCard.addView(TextView(service).apply {
                    text = if (isAuth) "Open OAuth Authentication Link" else "Open Link in Browser"
                    gravity = Gravity.CENTER
                    setTextColor(Color.WHITE)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(dp(14), dp(9), dp(14), dp(9))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(9).toFloat()
                        setColor(Color.parseColor("#FF0284C7"))
                    }
                    setOnClickListener {
                        if (LinkUtils.openHttpUrl(service, url)) {
                            onLinkOpened?.invoke()
                        }
                    }
                })
                card.addView(urlCard)
            }
        }

        // Arguments JSON (scrollable, strictly capped height so buttons stay visible)
        val argsLabel = TextView(service).apply {
            text = "Action Details"
            setTextColor(textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
        }
        card.addView(argsLabel)

        val maxScrollHeight = minOf(dp(180), (service.resources.displayMetrics.heightPixels * 0.25f).toInt())
        val scrollContainer = object : ScrollView(service) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                super.onMeasure(
                    widthMeasureSpec,
                    View.MeasureSpec.makeMeasureSpec(maxScrollHeight, View.MeasureSpec.AT_MOST)
                )
            }
        }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(codeBg)
            }
            setPadding(dp(10), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(16)
            }
        }
        val argsText = argumentsJSON.ifBlank { "{}" }
        val argsView = TextView(service).apply {
            setTextColor(textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.MONOSPACE
            maxLines = if (detectedUrls.isNotEmpty()) Int.MAX_VALUE else 8
            ellipsize = if (detectedUrls.isNotEmpty()) null else TextUtils.TruncateAt.END
            applyClickableLinks(this, argsText, linkColor, onLinkOpened)
        }
        scrollContainer.addView(argsView)
        card.addView(scrollContainer)

        // Action buttons
        val buttonRow = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        val declineBtn = TextView(service).apply {
            text = "Decline"
            gravity = Gravity.CENTER
            setTextColor(declineText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(declineBg)
                setStroke(dp(1), cardStroke)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(10)
            }
            setOnClickListener { onDecline() }
        }
        buttonRow.addView(declineBtn)

        val approveBtn = TextView(service).apply {
            text = "Approve & Run"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#FF2563EB"))
            }
            setOnClickListener { onApprove() }
        }
        buttonRow.addView(approveBtn)
        card.addView(buttonRow)

        val maxCardWidth = minOf(service.resources.displayMetrics.widthPixels - dp(32), dp(420))
        val cardParams = FrameLayout.LayoutParams(
            maxCardWidth,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        ).apply {
            bottomMargin = dp(24)
        }
        backdrop.addView(card, cardParams)
        return backdrop
    }

    private fun buildLoginHandoffView(
        title: String = "Login Required — Automation Paused",
        message: String,
        actionUrls: List<String> = emptyList(),
        resumeLabel: String = "Resume",
        onResume: () -> Unit,
        onStop: () -> Unit
    ): Pair<View, TextView> {
        val card = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor("#E6111827"))
                setStroke(dp(1), Color.parseColor("#99F59E0B"))
            }
            elevation = dp(10).toFloat()
        }

        val header = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(4)
            }
        }

        val dot = View(service).apply {
            layoutParams = LinearLayout.LayoutParams(dp(9), dp(9)).apply {
                marginEnd = dp(8)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#FFF59E0B"))
            }
        }
        header.addView(dot)

        header.addView(TextView(service).apply {
            text = title
            setTextColor(Color.parseColor("#FFFCD34D"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        card.addView(header)

        val handoffUrls = (actionUrls + LinkUtils.extractHttpUrls(message).filterNot { LinkUtils.isDocumentationUrl(it) }).distinct()
        card.addView(TextView(service).apply {
            setTextColor(Color.parseColor("#FFE2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = if (handoffUrls.isNotEmpty()) 4 else 5
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
            applyClickableLinks(this, message, Color.parseColor("#FF60A5FA"))
        })

        handoffUrls.take(2).forEach { url ->
            val isAuth = LinkUtils.isOAuthOrAuthUrl(url)
            card.addView(TextView(service).apply {
                text = url
                setTextColor(Color.parseColor("#FF60A5FA"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = Typeface.MONOSPACE
                paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(6)
                }
                setOnClickListener { LinkUtils.openHttpUrl(service, url) }
            })
            card.addView(TextView(service).apply {
                text = if (isAuth) "Open OAuth Authentication Link" else "Open Link"
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(Color.parseColor("#FF0284C7"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener { LinkUtils.openHttpUrl(service, url) }
            })
        }

        val buttons = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        buttons.addView(TextView(service).apply {
            text = "Stop"
            setTextColor(Color.parseColor("#FFFCA5A5"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(7), dp(14), dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#4DDC2626"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { onStop() }
        })

        val resumeBtn = TextView(service).apply {
            text = resumeLabel
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(16), dp(7), dp(16), dp(7))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.parseColor("#FF16A34A"))
            }
            setOnClickListener { onResume() }
        }
        buttons.addView(resumeBtn)

        card.addView(buttons)
        return card to resumeBtn
    }

    private fun buildHudView(): View {
        val container = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(10), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.parseColor("#73111827"))
                setStroke(dp(1), Color.parseColor("#29FFFFFF"))
            }
            elevation = dp(4).toFloat()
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
            isSingleLine = true
            maxLines = 1
            gravity = Gravity.CENTER
            minWidth = dp(54)
            setPadding(dp(8), 0, dp(8), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#4D334155"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(26)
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
            isSingleLine = true
            maxLines = 1
            gravity = Gravity.CENTER
            minWidth = dp(54)
            maxWidth = dp(54)
            minHeight = dp(26)
            maxHeight = dp(26)
            setPadding(dp(8), 0, dp(8), 0)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.parseColor("#B3DC2626"))
            }
            layoutParams = LinearLayout.LayoutParams(
                dp(54),
                dp(26)
            )
            setOnClickListener {
                _paused.value = false
                onStopRequested?.invoke()
                hideApprovalModal()
                hide()
            }
        }
        container.addView(stopBtn)

        return container
    }

    /**
     * Temporarily hides the floating HUD before dispatching a gesture:
     * Makes the floating HUD non-touchable and invisible AND waits for the window frame commit
     * (not just a fixed delay) before dispatching a gesture, so taps near the top of the screen
     * (e.g. static search bars) never get swallowed by the overlay.
     */
    override suspend fun <T> passThrough(starts: List<Pair<Int, Int>>, block: suspend () -> T): T {
        val view = hudView
        val wasShowing = isShowing && view != null
        if (!wasShowing) return block()
        val targetView = view!!
        var entered = false
        return try {
            withContext(Dispatchers.Main) {
                val lp = targetView.layoutParams as? WindowManager.LayoutParams
                if (lp != null) {
                    lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    runCatching { wm.updateViewLayout(targetView, lp) }
                }
                targetView.visibility = View.INVISIBLE
                entered = true
            }
            awaitFramesCommitted(listOf(targetView))
            delay(PASS_THROUGH_APPLY_MS)
            block()
        } finally {
            if (entered) {
                withContext(Dispatchers.Main) {
                    if (isShowing) {
                        val lp = targetView.layoutParams as? WindowManager.LayoutParams
                        if (lp != null) {
                            lp.flags = lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
                            runCatching { wm.updateViewLayout(targetView, lp) }
                        }
                        targetView.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    override suspend fun <T> hiddenForCapture(block: suspend () -> T): T {
        val wasShowing = isShowing
        val wasApproval = isApprovalShowing
        val views = mutableListOf<View>()
        if (wasShowing || wasApproval) {
            withContext(Dispatchers.Main) {
                if (wasShowing) hudView?.let { it.visibility = View.INVISIBLE; views.add(it) }
                if (wasApproval) approvalView?.let { it.visibility = View.INVISIBLE; views.add(it) }
            }
            awaitFramesCommitted(views)
            delay(PASS_THROUGH_APPLY_MS)
        }
        return try {
            block()
        } finally {
            if (wasShowing || wasApproval) {
                withContext(Dispatchers.Main) {
                    if (wasShowing && isShowing) hudView?.visibility = View.VISIBLE
                    if (wasApproval && isApprovalShowing) approvalView?.visibility = View.VISIBLE
                }
            }
        }
    }

    private suspend fun awaitFramesCommitted(views: List<View>) {
        if (views.isEmpty()) return
        withTimeoutOrNull(FRAME_COMMIT_TIMEOUT_MS) {
            for (v in views) {
                suspendCancellableCoroutine<Unit> { cont ->
                    mainHandler.post {
                        if (!cont.isActive) return@post
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            v.viewTreeObserver.registerFrameCommitCallback {
                                if (cont.isActive) cont.resume(Unit)
                            }
                            v.invalidate()
                        } else {
                            v.postOnAnimation {
                                if (cont.isActive) cont.resume(Unit)
                            }
                            v.invalidate()
                        }
                    }
                }
            }
        }
    }

    override fun showTouch(x: Int, y: Int, x2: Int?, y2: Int?, long: Boolean) {
        mainHandler.post {
            if (!service.isConnectionLive()) return@post
            val sizePx = dp(48)
            val half = sizePx / 2
            val isLong = long
            val isSwipe = x2 != null && y2 != null

            val dot = View(service).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(if (isLong) "#66F59E0B" else "#5510B981"))
                    setStroke(dp(3), Color.parseColor(if (isLong) "#FFF59E0B" else "#FF34D399"))
                }
                scaleX = 0.45f
                scaleY = 0.45f
                alpha = 0.95f
            }

            val params = WindowManager.LayoutParams(
                sizePx,
                sizePx,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                this.x = x - half
                this.y = y - half
            }

            val added = try {
                wm.addView(dot, params)
                true
            } catch (_: Exception) {
                false
            }
            if (!added) return@post

            var removed = false
            fun removeSafely() {
                if (removed) return
                removed = true
                runCatching { wm.removeView(dot) }
            }

            val durationMs = when {
                isSwipe -> 420L
                isLong -> 680L
                else -> 400L
            }

            if (isSwipe) {
                val startX = x - half
                val startY = y - half
                val endX = x2!! - half
                val endY = y2!! - half
                val animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = durationMs
                    addUpdateListener { anim ->
                        val f = anim.animatedValue as Float
                        params.x = (startX + (endX - startX) * f).toInt()
                        params.y = (startY + (endY - startY) * f).toInt()
                        dot.scaleX = 0.7f + 0.35f * f
                        dot.scaleY = 0.7f + 0.35f * f
                        dot.alpha = 0.95f * (1f - f)
                        if (!removed) runCatching { wm.updateViewLayout(dot, params) }
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            removeSafely()
                        }
                    })
                }
                animator.start()
            } else {
                val targetScale = if (isLong) 1.75f else 1.55f
                dot.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .alpha(0f)
                    .setDuration(durationMs)
                    .withEndAction { removeSafely() }
                    .start()
            }

            // Safety cleanup in case the animation callback is skipped under heavy load.
            mainHandler.postDelayed({ removeSafely() }, durationMs + 180L)
        }
    }

    companion object {
        // Safety cap (30 minutes) so a wake lock can never stay held indefinitely.
        private const val MAX_WAKE_LOCK_MS = 30 * 60 * 1000L
        private const val PASS_THROUGH_APPLY_MS = 40L
        private const val FRAME_COMMIT_TIMEOUT_MS = 250L
    }
}
