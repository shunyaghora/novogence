package com.novogence.novobot.phoneuse.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import com.novogence.novobot.phoneuse.screen.Bounds
import com.novogence.novobot.phoneuse.screen.ScreenBusy
import com.novogence.novobot.phoneuse.screen.ScreenSnapshot
import com.novogence.novobot.phoneuse.screen.TreeCompressor
import com.novogence.novobot.phoneuse.screen.UiNode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.net.URISyntaxException
import kotlin.coroutines.resume

class AccessibilityDeviceController : DeviceController {

    @Volatile
    var overlay: OverlayHooks? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun service(): NovoBotAccessibilityService =
        NovoBotAccessibilityService.instance ?: throw ServiceUnavailableException()

    private suspend fun <T> passThrough(x: Int, y: Int, block: suspend () -> T): T =
        passThrough(listOf(x to y), block)

    private suspend fun <T> passThrough(starts: List<Pair<Int, Int>>, block: suspend () -> T): T =
        overlay.let { o -> if (o != null) o.passThrough(starts, block) else block() }

    private fun displayBounds(s: NovoBotAccessibilityService): Rect {
        val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            wm.currentWindowMetrics.bounds
        } else {
            val dm = s.resources.displayMetrics
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
    }

    private class Read(val startedAt: Long, val doneAt: Long, val snap: ScreenSnapshot) {
        val textHash: Int by lazy { TreeCompressor.compress(snap).text.hashCode() }
        val stability: Int by lazy { TreeCompressor.stabilityHash(snap) }
    }

    private class InFlight(val startedAt: Long, val budget: ReadBudget, val result: Deferred<Read>)

    private val readScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val readLock = Any()
    private var inFlight: InFlight? = null

    @Volatile
    private var settledSample: Read? = null

    @Volatile
    private var minStart = Long.MIN_VALUE

    @Volatile
    private var lastSettled: Settled? = null

    private val shown = ArrayDeque<Read>()

    override suspend fun snapshot(): ScreenSnapshot {
        val s = service()
        val kept = settledSample
        settledSample = null
        val lastEvent = s.idleWaiter.lastEventAt
        val notBefore = if (gaveUp()) minStart else lastEvent
        val read = if (kept != null && reusable(kept, lastEvent)) kept else read(s, notBefore = notBefore, whole = true)
        lastSettled = null
        synchronized(shown) {
            shown.addFirst(read)
            while (shown.size > SHOWN_KEPT) shown.removeLast()
        }
        return read.snap
    }

    private fun reusable(kept: Read, lastEventAt: Long): Boolean {
        if (kept.snap.truncated) return false
        if (SystemClock.uptimeMillis() - kept.doneAt > SAMPLE_REUSE_MS) return false
        if (lastEventAt < kept.startedAt) return true
        return kept.startedAt >= minStart && gaveUp()
    }

    private fun gaveUp(): Boolean = lastSettled.let { it == Settled.CAP || it == Settled.ANIMATED || it == Settled.NO_CHANGE }

    private fun shownStability(textHash: Int): Int? =
        synchronized(shown) { shown.firstOrNull { it.textHash == textHash } }?.stability

    private suspend fun read(
        s: NovoBotAccessibilityService,
        deadline: Long = SystemClock.uptimeMillis() + READ_BUDGET_MS,
        notBefore: Long = Long.MIN_VALUE,
        whole: Boolean = false,
    ): Read {
        val f = synchronized(readLock) {
            val cur = inFlight
            if (cur != null && cur.result.isActive && cur.startedAt >= notBefore) {
                cur
            } else {
                if (cur != null && cur.result.isActive) cur.budget.stop()
                startRead(s).also { inFlight = it }
            }
        }
        f.budget.extendTo(deadline)
        if (whole) return f.result.await()
        val wait = deadline - SystemClock.uptimeMillis()
        val done = if (wait > 0) withTimeoutOrNull(wait) { f.result.await() } else null
        if (done != null) return done
        val now = SystemClock.uptimeMillis()
        return Read(now, now, ScreenSnapshot(null, 0, 0, emptyList(), truncated = true))
    }

    private fun startRead(s: NovoBotAccessibilityService): InFlight {
        val start = SystemClock.uptimeMillis()
        val budget = ReadBudget(start + READ_BUDGET_MS)
        val result = readScope.async {
            val bounds = displayBounds(s)
            val snap = AccessibilityTreeReader(s).snapshot(
                bounds.width(), bounds.height(), s.resources.displayMetrics.density, budget,
            )
            val r = Read(start, SystemClock.uptimeMillis(), snap)
            if (!snap.truncated && start >= minStart) {
                val prev = settledSample
                if (prev == null || prev.startedAt <= start) settledSample = r
            }
            r
        }
        return InFlight(start, budget, result)
    }

    override suspend fun screenshot(): ByteArray? = markedScreenshot(emptyList())

    override suspend fun canCaptureScreen(): Boolean = capture(copyPixels = false) == ShotResult.Allowed

    override suspend fun markedScreenshot(marks: List<ScreenMark>): ByteArray? {
        val bitmap = (capture(copyPixels = true) as? ShotResult.Ok)?.bitmap ?: return null
        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longest > MAX_EDGE) {
            val f = MAX_EDGE.toFloat() / longest
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * f).toInt().coerceAtLeast(1),
                (bitmap.height * f).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        if (marks.isNotEmpty()) MarkPainter.paint(scaled, marks, scaled.width.toFloat() / bitmap.width)
        val out = ByteArrayOutputStream()
        val quality = if (longest > 1600) 60 else 70
        scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
        if (scaled !== bitmap) scaled.recycle()
        bitmap.recycle()
        return out.toByteArray()
    }

    override suspend fun croppedScreenshot(region: Bounds): ByteArray? {
        val bitmap = (capture(copyPixels = true) as? ShotResult.Ok)?.bitmap ?: return null
        return try {
            val l = region.left.coerceIn(0, (bitmap.width - 1).coerceAtLeast(0))
            val t = region.top.coerceIn(0, (bitmap.height - 1).coerceAtLeast(0))
            val r = region.right.coerceIn(l + 1, bitmap.width)
            val b = region.bottom.coerceIn(t + 1, bitmap.height)
            val cropped = Bitmap.createBitmap(bitmap, l, t, r - l, b - t)
            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 75, out)
            if (cropped !== bitmap) cropped.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    private sealed interface ShotResult {
        class Ok(val bitmap: Bitmap) : ShotResult
        data object Allowed : ShotResult
        class Error(val code: Int) : ShotResult
    }

    private suspend fun capture(copyPixels: Boolean): ShotResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ShotResult.Error(-3)
        val s = service()
        val run: suspend () -> ShotResult = {
            val first = takeScreenshotOnce(s, copyPixels)
            if (first is ShotResult.Error && first.code == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                delay(350)
                takeScreenshotOnce(s, copyPixels)
            } else first
        }
        val o = overlay
        return if (o != null) o.hiddenForCapture(run) else run()
    }

    private suspend fun takeScreenshotOnce(s: NovoBotAccessibilityService, copyPixels: Boolean): ShotResult =
        withTimeoutOrNull(SCREENSHOT_TIMEOUT_MS) { takeScreenshotUnbounded(s, copyPixels) } ?: ShotResult.Error(-2)

    private suspend fun takeScreenshotUnbounded(s: NovoBotAccessibilityService, copyPixels: Boolean): ShotResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return ShotResult.Error(-3)
        return suspendCancellableCoroutine { cont ->
            s.takeScreenshot(
                Display.DEFAULT_DISPLAY,
                SHOT_EXECUTOR,
                object : AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                        val buffer = screenshot.hardwareBuffer
                        if (!copyPixels) {
                            buffer.close()
                            if (cont.isActive) cont.resume(ShotResult.Allowed)
                            return
                        }
                        val r: ShotResult = try {
                            val hw = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            val copy = hw?.copy(Bitmap.Config.ARGB_8888, true)
                            hw?.recycle()
                            if (copy != null) ShotResult.Ok(copy) else ShotResult.Error(-1)
                        } catch (_: Throwable) {
                            ShotResult.Error(-1)
                        } finally {
                            buffer.close()
                        }
                        if (cont.isActive) cont.resume(r) else (r as? ShotResult.Ok)?.bitmap?.recycle()
                    }

                    override fun onFailure(errorCode: Int) {
                        if (cont.isActive) cont.resume(ShotResult.Error(errorCode))
                    }
                },
            )
        }
    }

    override suspend fun tap(x: Int, y: Int): Boolean {
        val bounds = displayBounds(service())
        val cx = x.coerceIn(0, (bounds.width() - 1).coerceAtLeast(0))
        val cy = y.coerceIn(0, (bounds.height() - 1).coerceAtLeast(0))
        overlay?.showTouch(cx, cy)
        return passThrough(cx, cy) { dispatch(point(cx, cy, TAP_MS), TAP_MS) }
    }

    override suspend fun longPress(x: Int, y: Int): Boolean {
        val bounds = displayBounds(service())
        val cx = x.coerceIn(0, (bounds.width() - 1).coerceAtLeast(0))
        val cy = y.coerceIn(0, (bounds.height() - 1).coerceAtLeast(0))
        overlay?.showTouch(cx, cy, long = true)
        return passThrough(cx, cy) { dispatch(point(cx, cy, LONG_PRESS_MS), LONG_PRESS_MS) }
    }

    override suspend fun click(node: UiNode, long: Boolean): Boolean {
        val live = AccessibilityTreeReader(service()).resolve(node) ?: return false
        val action = if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
        var cur: AccessibilityNodeInfo? = live
        for (depth in 0..CLICK_PARENT_DEPTH) {
            val n = cur ?: return false
            if (n.isEnabled && (if (long) n.isLongClickable else n.isClickable)) {
                if (!n.isVisibleToUser) return false
                overlay?.showTouch(node.bounds.centerX, node.bounds.centerY, long = long)
                return n.performAction(action)
            }
            cur = n.parent
        }
        return false
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): Boolean {
        val g = keepOffEdges(service(), EdgeGuard.Stroke(x1, y1, x2, y2))
        overlay?.showTouch(g.x1, g.y1, g.x2, g.y2)
        return passThrough(g.x1, g.y1) { dispatch(line(g.x1, g.y1, g.x2, g.y2, durationMs), durationMs) }
    }

    override suspend fun pinch(x: Int, y: Int, zoomIn: Boolean, durationMs: Long): Boolean {
        val e = edges(service())
        val (a, b) = EdgeGuard.pinch(x, y, zoomIn, e.width, e.height, e.side, e.top, e.bottom)
        overlay?.showTouch(a.x1, a.y1, a.x2, a.y2)
        overlay?.showTouch(b.x1, b.y1, b.x2, b.y2)
        return dispatchPair(path(a), path(b), listOf(a.x1 to a.y1, b.x1 to b.y1), durationMs)
    }

    override fun planRotate(x: Int, y: Int, degrees: Int, spreadPx: Int?) = edges(service()).rotate(x, y, degrees, spreadPx)

    override fun planTwoFingerSwipe(x1: Int, y1: Int, x2: Int, y2: Int) = edges(service()).twoFingerSwipe(x1, y1, x2, y2)

    override suspend fun executeTwoFinger(plan: TwoFingerGesture, durationMs: Long): Boolean {
        val paths = when (plan) {
            is TwoFingerGesture.Rotation -> {
                if (planRotate(plan.cx, plan.cy, plan.degrees, 2 * plan.radius) != plan) return false
                fun arc(startAngle: Float) = Path().apply {
                    addArc(
                        (plan.cx - plan.radius).toFloat(), (plan.cy - plan.radius).toFloat(),
                        (plan.cx + plan.radius).toFloat(), (plan.cy + plan.radius).toFloat(),
                        startAngle, plan.degrees.toFloat(),
                    )
                }
                arc(180f) to arc(0f)
            }
            is TwoFingerGesture.Swipe -> {
                if (planTwoFingerSwipe(plan.x1, plan.y1, plan.x2, plan.y2) != plan) return false
                fun track(offset: Int) = path(EdgeGuard.Stroke(plan.x1 + offset, plan.y1, plan.x2 + offset, plan.y2))
                track(-plan.halfSpacing) to track(plan.halfSpacing)
            }
        }
        for ((x, y) in plan.starts) overlay?.showTouch(x, y)
        return dispatchPair(paths.first, paths.second, plan.starts, durationMs)
    }

    private suspend fun dispatchPair(first: Path, second: Path, starts: List<Pair<Int, Int>>, durationMs: Long): Boolean {
        val ms = durationMs.coerceIn(MIN_GESTURE_MS, MAX_GESTURE_MS)
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(first, 0, ms))
            .addStroke(GestureDescription.StrokeDescription(second, 0, ms))
            .build()
        return passThrough(starts) { dispatch(gesture, ms) }
    }

    private fun edges(s: NovoBotAccessibilityService): EdgeGuard.Edges {
        val density = s.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val bounds = displayBounds(s)
        var side = dp(EDGE_SIDE_DP)
        var top = dp(EDGE_TOP_DP)
        var bottom = dp(EDGE_BOTTOM_DP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val gestures = wm.currentWindowMetrics.windowInsets.getInsets(WindowInsets.Type.systemGestures())
            side = maxOf(gestures.left, gestures.right, side)
            top = maxOf(gestures.top, top)
            bottom = maxOf(gestures.bottom, bottom)
        }
        return EdgeGuard.Edges(bounds.width(), bounds.height(), side, top, bottom)
    }

    private fun keepOffEdges(s: NovoBotAccessibilityService, stroke: EdgeGuard.Stroke): EdgeGuard.Stroke {
        val e = edges(s)
        return EdgeGuard.keepOff(stroke, e.width, e.height, e.side, e.top, e.bottom)
    }

    private fun path(s: EdgeGuard.Stroke) = Path().apply {
        moveTo(s.x1.toFloat(), s.y1.toFloat())
        lineTo(s.x2.toFloat(), s.y2.toFloat())
    }

    private fun point(x: Int, y: Int, ms: Long): GestureDescription {
        // Use a tiny non-zero stroke length so Android gesture dispatch, WebViews, and custom
        // views reliably register the gesture as a tap rather than dropping a zero-length path.
        val path = Path().apply {
            moveTo(x.toFloat(), y.toFloat())
            lineTo(x.toFloat() + 0.5f, y.toFloat() + 0.5f)
        }
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceIn(MIN_GESTURE_MS, MAX_GESTURE_MS)))
            .build()
    }

    private fun line(x1: Int, y1: Int, x2: Int, y2: Int, ms: Long): GestureDescription {
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        return GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, ms.coerceIn(MIN_GESTURE_MS, MAX_GESTURE_MS)))
            .build()
    }

    private suspend fun dispatch(gesture: GestureDescription, ms: Long): Boolean {
        val s = service()
        val limit = ms.coerceIn(MIN_GESTURE_MS, MAX_GESTURE_MS) + GESTURE_SLACK_MS
        return withTimeoutOrNull(limit) { dispatchUnbounded(s, gesture) } ?: false
    }

    private suspend fun dispatchUnbounded(s: NovoBotAccessibilityService, gesture: GestureDescription): Boolean {
        return suspendCancellableCoroutine { cont ->
            mainHandler.post {
                if (!cont.isActive) return@post
                val accepted = try {
                    s.dispatchGesture(
                        gesture,
                        object : AccessibilityService.GestureResultCallback() {
                            override fun onCompleted(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(true)
                            }

                            override fun onCancelled(gestureDescription: GestureDescription?) {
                                if (cont.isActive) cont.resume(false)
                            }
                        },
                        mainHandler,
                    )
                } catch (_: Exception) {
                    false
                }
                if (!accepted && cont.isActive) cont.resume(false)
            }
        }
    }

    override suspend fun setText(node: UiNode, text: String): Boolean {
        val s = service()
        val reader = AccessibilityTreeReader(s)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val live = reader.resolve(node)
        if (live != null && live.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return true
        val d = displayBounds(s)
        val b = node.bounds.clippedTo(d.width(), d.height())
        if (!tap(b.centerX, b.centerY)) return false
        delay(200)
        val focused = s.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val ownWindow = focused.packageName?.toString() == AccessibilityTreeReader.OWN_PACKAGE
        if (focused.isPassword || !focused.isEditable || ownWindow) return false
        val fr = Rect()
        focused.getBoundsInScreen(fr)
        if (!Bounds(fr.left, fr.top, fr.right, fr.bottom).intersects(node.bounds)) return false
        return focused.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    override suspend fun imeEnter(node: UiNode): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val live = AccessibilityTreeReader(service()).resolve(node) ?: return false
        return live.performAction(AccessibilityAction.ACTION_IME_ENTER.id)
    }

    override suspend fun scroll(node: UiNode?, direction: String): Boolean {
        val s = service()
        if (direction !in DIRECTIONS) return false
        if (node != null) {
            // Always attempt programmatic semantic scrolling on the target container FIRST;
            // fall back to bounded gesture swipes (avoiding edge back-gesture zones) when
            // custom/Compose/Flutter/WebView containers ignore semantic scroll actions.
            val live = AccessibilityTreeReader(s).resolve(node)
            if (live != null) {
                val acts = live.actionList
                val isVerticalDir = direction == "up" || direction == "down"
                val canDirForward = if (isVerticalDir) {
                    AccessibilityAction.ACTION_SCROLL_DOWN in acts || AccessibilityAction.ACTION_SCROLL_FORWARD in acts
                } else {
                    AccessibilityAction.ACTION_SCROLL_RIGHT in acts || AccessibilityAction.ACTION_SCROLL_FORWARD in acts
                }
                val canDirBackward = if (isVerticalDir) {
                    AccessibilityAction.ACTION_SCROLL_UP in acts || AccessibilityAction.ACTION_SCROLL_BACKWARD in acts
                } else {
                    AccessibilityAction.ACTION_SCROLL_LEFT in acts || AccessibilityAction.ACTION_SCROLL_BACKWARD in acts
                }
                val atBoundary = when (direction) {
                    "down", "right" -> !canDirForward && canDirBackward
                    "up", "left" -> !canDirBackward && canDirForward
                    else -> false
                }
                // Stop cleanly at the true top/bottom/start/end instead of falling through to
                // repeated rubber-band or pull-to-refresh gestures.
                if (live.isScrollable && atBoundary) return false

                val directional = when (direction) {
                    "up" -> AccessibilityAction.ACTION_SCROLL_UP
                    "down" -> AccessibilityAction.ACTION_SCROLL_DOWN
                    "left" -> AccessibilityAction.ACTION_SCROLL_LEFT
                    else -> AccessibilityAction.ACTION_SCROLL_RIGHT
                }
                val done = if (acts.contains(directional)) {
                    live.performAction(directional.id)
                } else {
                    val generic = if (direction == "down" || direction == "right") {
                        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    } else {
                        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    }
                    live.performAction(generic)
                }
                if (done) return true
            }
            val b = node.bounds
            val d = displayBounds(s)
            val l = maxOf(b.left, 0)
            val t = maxOf(b.top, 0)
            val r = minOf(b.right, d.width())
            val bt = minOf(b.bottom, d.height())
            if (r <= l || bt <= t) return false
            return swipeInside(l, t, r, bt, direction)
        }
        val m = displayBounds(s)
        return swipeInside(0, 0, m.width(), m.height(), direction)
    }

    override suspend fun scrollGesture(node: UiNode?, direction: String, durationMs: Long): Boolean {
        val s = service()
        if (direction !in DIRECTIONS) return false
        val d = displayBounds(s)
        if (node != null) {
            val b = node.bounds
            val l = maxOf(b.left, 0)
            val t = maxOf(b.top, 0)
            val r = minOf(b.right, d.width())
            val bt = minOf(b.bottom, d.height())
            if (r > l && bt > t) {
                return swipeInside(l, t, r, bt, direction, durationMs = durationMs)
            }
        }
        val topSafe = (d.height() * 0.14f).toInt()
        val bottomSafe = (d.height() * 0.88f).toInt()
        return swipeInside(0, topSafe, d.width(), bottomSafe, direction, durationMs = durationMs)
    }

    private suspend fun swipeInside(
        l: Int,
        t: Int,
        r: Int,
        b: Int,
        direction: String,
        durationMs: Long = 350L
    ): Boolean {
        val s = service()
        val e = edges(s)
        val safeL = maxOf(l, e.side)
        val safeR = minOf(r, e.width - e.side)
        val safeT = maxOf(t, e.top)
        val safeB = minOf(b, e.height - e.bottom)
        val useL = if (safeR > safeL) safeL else l
        val useR = if (safeR > safeL) safeR else r
        val useT = if (safeB > safeT) safeT else t
        val useB = if (safeB > safeT) safeB else b
        val cx = (useL + useR) / 2
        val cy = (useT + useB) / 2
        val spanFraction = ScrollConfig.distanceFraction.coerceIn(0.2f, 0.85f)
        val halfSpan = spanFraction / 2f
        val dx = ((useR - useL) * halfSpan).toInt()
        val dy = ((useB - useT) * halfSpan).toInt()
        return when (direction) {
            "down" -> swipe(cx, cy + dy, cx, cy - dy, durationMs = durationMs)
            "up" -> swipe(cx, cy - dy, cx, cy + dy, durationMs = durationMs)
            "right" -> swipe(cx + dx, cy, cx - dx, cy, durationMs = durationMs)
            "left" -> swipe(cx - dx, cy, cx + dx, cy, durationMs = durationMs)
            else -> false
        }
    }

    override suspend fun globalAction(action: GlobalAction): Boolean {
        val code = when (action) {
            GlobalAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalAction.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            GlobalAction.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
        }
        return service().performGlobalAction(code)
    }

    override suspend fun launchApp(packageName: String, fresh: Boolean): Boolean {
        val s = service()
        val intent = s.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (fresh) intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return start(s, intent)
    }

    override suspend fun openUri(uri: String): Boolean {
        val s = service()
        if (OpenUriPolicy.refusal(uri, s.packageName) != null) return false
        val intent = try {
            when {
                uri.startsWith("intent:") -> Intent.parseUri(uri, Intent.URI_INTENT_SCHEME).apply {
                    selector = null
                    clipData = null
                }
                SETTINGS_ACTION.matches(uri) -> Intent(uri)
                else -> Intent(Intent.ACTION_VIEW, Uri.parse(uri))
            }
        } catch (_: URISyntaxException) {
            return false
        }
        if (intent.component?.packageName == s.packageName || intent.`package` == s.packageName) return false
        if (intent.data?.authority?.startsWith(s.packageName) == true) return false
        intent.flags = OpenUriPolicy.launchFlags(intent.action)
        return start(s, intent)
    }

    private fun start(s: NovoBotAccessibilityService, intent: Intent): Boolean =
        try {
            s.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

    override suspend fun installedApps(): List<AppInfo> {
        val pm = service().packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return withContext(Dispatchers.Default) {
            pm.queryIntentActivities(intent, 0)
                .distinctBy { it.activityInfo.packageName }
                .map { AppInfo(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        }
    }

    override suspend fun waitForIdle(timeoutMs: Long) {
        val scaled = SETTLE.scaled(SettleSpeed.scale)
        val policy = scaled.copy(capMs = minOf(scaled.capMs, timeoutMs))
        settledSample = null
        minStart = SystemClock.uptimeMillis()
        lastSettled = service().idleWaiter.settle(policy, waitForChange = false, sample = ::sample)
    }

    override suspend fun settleAfterAction(baseline: String?, kind: SettleKind): String {
        val full = when (kind) {
            SettleKind.ACTION -> SETTLE
            SettleKind.APP -> APP_SETTLE
            SettleKind.LINK -> LINK_SETTLE
        }
        return settle(full.scaled(SettleSpeed.scale), baseline) + awaitAppWindow()
    }

    private suspend fun settle(policy: SettlePolicy, baseline: String?): String {
        val waiter = service().idleWaiter
        settledSample = null
        minStart = SystemClock.uptimeMillis()
        val base = baseline?.let { shownStability(it.hashCode()) }
        val how = waiter.settle(policy, waitForChange = true, baseline = base, sample = ::sample)
        lastSettled = how
        return how.name.lowercase()
    }

    private suspend fun awaitAppWindow(): String {
        val kept = settledSample
        if (kept != null && !kept.snap.truncated && hasWindow(kept.snap)) return ""
        val s = service()
        val start = SystemClock.uptimeMillis()
        var polls = 0
        while (true) {
            val snap = read(s, notBefore = minStart, whole = true).snap
            val waited = SystemClock.uptimeMillis() - start
            if (hasWindow(snap)) return if (polls == 0) "" else "+window${waited}ms"
            if (waited >= APP_WINDOW_WAIT_MS) return "+nowindow"
            if (snap.packageName != null && waited >= BLANK_WAIT_MS) return "+blank"
            polls++
            delay(APP_WINDOW_POLL_MS)
            minStart = SystemClock.uptimeMillis()
        }
    }

    private fun hasWindow(snap: ScreenSnapshot) = snap.ownAppInFront || (snap.packageName != null && !ScreenBusy.isBlank(snap))

    private suspend fun sample(deadline: Long): ScreenSample {
        val s = service()
        val r = read(s, deadline, notBefore = minStart)
        val snap = r.snap
        return ScreenSample(if (snap.truncated) 0 else r.stability, ScreenBusy.isBusy(snap), snap.truncated)
    }

    private companion object {
        const val CLICK_PARENT_DEPTH = 3
        const val TAP_MS = 100L
        const val APP_WINDOW_WAIT_MS = 2000L
        const val APP_WINDOW_POLL_MS = 100L
        const val BLANK_WAIT_MS = 1000L
        const val LONG_PRESS_MS = 600L
        const val MAX_EDGE = 3200
        const val MIN_GESTURE_MS = 1L
        const val MAX_GESTURE_MS = 10_000L
        const val EDGE_SIDE_DP = 40
        const val EDGE_TOP_DP = 48
        const val EDGE_BOTTOM_DP = 56
        val DIRECTIONS = setOf("up", "down", "left", "right")
        val SETTINGS_ACTION = Regex("""^android\.settings\.[A-Z_]+$""")
        val SETTLE = SettlePolicy()
        val APP_SETTLE = SettlePolicy(firstEventMs = 1500, quietMs = 300, capMs = 3000, animatedCapMs = 2000, sampleFromMs = 1500)
        val LINK_SETTLE = SettlePolicy(firstEventMs = 800, quietMs = 300, capMs = 3000, animatedCapMs = 1500, sampleFromMs = 800)
        const val SAMPLE_REUSE_MS = 400L
        const val READ_BUDGET_MS = 4000L
        const val SHOWN_KEPT = 4
        const val GESTURE_SLACK_MS = 2000L
        const val SCREENSHOT_TIMEOUT_MS = 3000L
        val SHOT_EXECUTOR: java.util.concurrent.Executor = Dispatchers.Default.asExecutor()
    }
}
