package com.novogence.novobot.phoneuse.agent

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.util.Base64
import com.novogence.novobot.phoneuse.risk.RiskCategory
import com.novogence.novobot.phoneuse.risk.RiskGuard
import com.novogence.novobot.phoneuse.screen.Bounds
import com.novogence.novobot.phoneuse.screen.CompressedScreen
import com.novogence.novobot.phoneuse.screen.ScrollContainerDetector
import com.novogence.novobot.phoneuse.screen.TreeCompressor
import com.novogence.novobot.phoneuse.screen.UiNode
import com.novogence.novobot.phoneuse.service.DeviceController
import com.novogence.novobot.phoneuse.service.GlobalAction
import com.novogence.novobot.phoneuse.service.ManualFocusConfig
import com.novogence.novobot.phoneuse.service.NovoBotAccessibilityService
import com.novogence.novobot.phoneuse.service.ScreenMark
import com.novogence.novobot.phoneuse.service.ServiceUnavailableException
import com.novogence.novobot.phoneuse.service.SettleKind
import com.novogence.novobot.services.OpenAIToolSchema
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PhoneUseToolResult(
    val output: String,
    val isError: Boolean = false,
    val screenshotBase64: String? = null,
    val replayArgumentsJSON: String? = null
)

/**
 * Executes all automated Android phone-use tools for native device control:
 * screen inspection, Set-of-Mark screenshots, gestures (tap, long press, swipe, pinch, rotate,
 * two-finger swipe), typing, scrolling, system keys, app/URI launching, batched multi-step flows,
 * and device state queries.
 */
class PhoneUseToolExecutor(
    private val appContext: Context,
    private val controllerProvider: () -> DeviceController? = { NovoBotAccessibilityService.instance?.controller }
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val journal = ScreenJournal()
    val taskMemory = TaskMemory()

    @Volatile
    private var lastScreen: CompressedScreen? = null

    private val loginHandledPackages = mutableSetOf<String>()
    private val lastObservedAuthUrls = mutableListOf<String>()

    // Tracks tap alternatives attempted without a meaningful screen change (ignores blinking
    // cursors / minor text churn so the LLM can never loop between index and coordinate taps).
    private var lastTapPackage: String? = null
    private var lastTapLabelSet: Set<String> = emptySet()
    private var triedIndexTapOnScreen = false
    private var triedCoordTapOnScreen = false
    private var lastAttemptedTargetDesc: String? = null
    private var lastAttemptedPoint: Pair<Int, Int>? = null
    private var lastAttemptedNode: UiNode? = null
    private var lastAttemptedSelectorArgs: JsonObject? = null
    private var lastAttemptedLong: Boolean = false
    private var consecutiveTapNoOps = 0

    fun resetSession() {
        lastScreen = null
        loginHandledPackages.clear()
        lastObservedAuthUrls.clear()
        resetTapAttemptState()
        journal.reset()
        taskMemory.reset()
    }

    /**
     * Records OAuth/authentication URLs observed in MCP tool outputs or assistant turns so
     * `request_user_login` can always render a visible, clickable link even if the model omits
     * the URL from its `reason` string.
     */
    fun recordObservedAuthUrlsFromText(text: String, includeAnyHttpUrl: Boolean = false) {
        val linkUtils = com.novogence.novobot.ui.components.LinkUtils
        val urls = linkUtils.extractHttpUrls(text)
            .filterNot { linkUtils.isDocumentationUrl(it) }
        if (urls.isEmpty()) return
        val relevant = urls.filter { url ->
            includeAnyHttpUrl || linkUtils.isOAuthOrAuthUrl(url)
        }.sortedByDescending { linkUtils.isOAuthOrAuthUrl(it) }
        if (relevant.isEmpty()) return
        // Insert in reverse order so the first (primary) auth link stays at index 0.
        for (url in relevant.asReversed()) {
            lastObservedAuthUrls.remove(url)
            lastObservedAuthUrls.add(0, url)
        }
        while (lastObservedAuthUrls.size > 3) {
            lastObservedAuthUrls.removeAt(lastObservedAuthUrls.lastIndex)
        }
    }

    fun compactLedgerSummary(): String = taskMemory.compactLedgerSummary()

    private fun resetTapAttemptState() {
        lastTapPackage = null
        lastTapLabelSet = emptySet()
        triedIndexTapOnScreen = false
        triedCoordTapOnScreen = false
        lastAttemptedTargetDesc = null
        lastAttemptedPoint = null
        lastAttemptedNode = null
        lastAttemptedSelectorArgs = null
        lastAttemptedLong = false
        consecutiveTapNoOps = 0
    }

    private fun normalizedLabelSet(screen: CompressedScreen?): Set<String> {
        if (screen == null) return emptySet()
        return screen.fullLabels.values
            .map { it.trim().lowercase() }
            .filter { it.length >= 2 }
            .toSet()
    }

    /**
     * Returns true when two screen snapshots represent essentially the same UI state
     * (same foreground package and high overlap in visible element labels).
     */
    private fun isSameScreenState(
        pkgA: String?,
        labelsA: Set<String>,
        pkgB: String?,
        labelsB: Set<String>
    ): Boolean {
        if (pkgA != pkgB) return false
        if (labelsA == labelsB) return true
        if (labelsA.isEmpty() || labelsB.isEmpty()) return false
        val intersection = labelsA.count { it in labelsB }
        val union = labelsA.size + labelsB.size - intersection
        return union > 0 && (intersection.toFloat() / union.toFloat()) >= 0.85f
    }

    /**
     * Converts normalized 0..1000 screenshot coordinates (nx, ny) into exact real full-screen pixels.
     */
    private fun resolveNormalizedPoint(nx: Double, ny: Double): Pair<Int, Int> {
        val (w, h) = lastScreen?.let { it.displayWidth to it.displayHeight }
            ?.takeIf { (dw, dh) -> dw > 0 && dh > 0 }
            ?: NovoBotAccessibilityService.instance?.let { svc ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val wm = svc.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
                    val b = wm.currentWindowMetrics.bounds
                    b.width() to b.height()
                } else {
                    val dm = svc.resources.displayMetrics
                    dm.widthPixels to dm.heightPixels
                }
            }
            ?: (appContext.resources.displayMetrics.widthPixels to appContext.resources.displayMetrics.heightPixels)
        val px = ((nx.coerceIn(0.0, 1000.0) / 1000.0) * w).toInt().coerceIn(0, (w - 1).coerceAtLeast(0))
        val py = ((ny.coerceIn(0.0, 1000.0) / 1000.0) * h).toInt().coerceIn(0, (h - 1).coerceAtLeast(0))
        return px to py
    }

    private fun screenKeyFor(screen: CompressedScreen?): String? =
        screen?.let { "${it.packageName.orEmpty()}:${it.text.hashCode()}" }

    private fun describeElement(node: UiNode?, label: String?): String {
        val cls = node?.className?.substringAfterLast('.')?.trim()?.takeIf { it.isNotEmpty() }
        val cleanLabel = label?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            cls != null && cleanLabel != null -> "$cls \"$cleanLabel\""
            cleanLabel != null -> "\"$cleanLabel\""
            cls != null -> cls
            else -> "the target element"
        }
    }

    private fun describeSelectorArgs(args: JsonObject): String {
        val label = args["target"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val cls = args["target_class"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val id = args["target_id"]?.jsonPrimitive?.contentOrNull?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
        val idx = args["index"]?.jsonPrimitive?.intOrNull
        return when {
            cls != null && label != null -> "$cls \"$label\""
            label != null -> "\"$label\""
            cls != null && id != null -> "$cls (id: $id)"
            id != null -> "element (id: $id)"
            idx != null -> "element [$idx]"
            else -> "the target element"
        }
    }

    fun isPhoneUseTool(name: String): Boolean = name in TOOL_NAMES

    fun displayNameFor(name: String): String = when (name) {
        "get_screen" -> "Inspect Screen"
        "tap", "click_node" -> "Tap Element"
        "long_press" -> "Long Press"
        "type_text" -> "Type Text"
        "scroll" -> "Scroll Screen"
        "scroll_and_collect" -> "Scroll & Collect List"
        "record_items" -> "Record Items"
        "find_sort_filter" -> "Find Sort / Filter"
        "open_overflow" -> "Open Overflow Menu"
        "swipe" -> "Swipe Gesture"
        "pinch" -> "Pinch Zoom"
        "rotate" -> "Two-Finger Rotate"
        "two_finger_swipe" -> "Two-Finger Swipe"
        "press_key" -> "System Key"
        "open_app" -> "Open App"
        "open_uri" -> "Open URI"
        "list_apps" -> "List Apps"
        "screenshot" -> "Capture Screenshot"
        "wait" -> "Wait"
        "batch" -> "Batch Actions"
        "request_user_login" -> "Login Required"
        "device_info" -> "Device Info"
        else -> name
    }

    /**
     * Checks whether a phone-use tool call requires explicit user confirmation via RiskGuard.
     * Returns a human-readable risk reason if confirmation is required, or null if safe.
     */
    fun checkRisk(name: String, argumentsJSON: String): String? {
        val args = parseArgs(argumentsJSON)
        val declaredRisk = args["risk"]?.jsonPrimitive?.contentOrNull?.uppercase()
        val declaredEffect = args["effect"]?.jsonPrimitive?.contentOrNull

        if (declaredRisk in setOf("MONEY", "SECURITY", "DELETE", "SEND")) {
            val detail = declaredEffect?.takeIf { it.isNotBlank() } ?: "Action flagged as $declaredRisk"
            return "[$declaredRisk] $detail"
        }

        val screen = lastScreen ?: return null
        val pkg = screen.packageName

        when (name) {
            "tap", "long_press" -> {
                val idx = args["index"]?.jsonPrimitive?.intOrNull
                val node = idx?.let { screen.elements[it] }
                val label = idx?.let { screen.fullLabels[it] }.orEmpty()
                val match = RiskGuard.classify(label, pkg, isPassword = node?.password == true)
                if (match != null) {
                    return "[${match.category.name}] $name on \"$label\" in ${pkg ?: "current app"}"
                }
            }
            "type_text" -> {
                val idx = args["index"]?.jsonPrimitive?.intOrNull
                val node = idx?.let { screen.elements[it] }
                val label = idx?.let { screen.fullLabels[it] }.orEmpty()
                if (node?.password == true) {
                    return "[SECURITY] Typing into password field \"$label\""
                }
                val match = RiskGuard.classify(label, pkg, isPassword = false)
                if (match != null && (match.category == RiskCategory.MONEY || match.category == RiskCategory.SECURITY)) {
                    return "[${match.category.name}] Typing into \"$label\""
                }
            }
            "batch" -> {
                val actions = args["actions"] as? JsonArray ?: return null
                for (el in actions) {
                    val obj = el as? JsonObject ?: continue
                    val subTool = obj["tool"]?.jsonPrimitive?.contentOrNull ?: continue
                    val subArgs = obj["args"]?.toString() ?: "{}"
                    val subRisk = checkRisk(subTool, subArgs)
                    if (subRisk != null) return "Batch step ($subTool): $subRisk"
                }
            }
        }
        return null
    }

    suspend fun execute(
        name: String,
        argumentsJSON: String,
        includeVisionScreenshots: Boolean = true,
        onStatusUpdate: ((String) -> Unit)? = null
    ): PhoneUseToolResult {
        if (name == "device_info") {
            return PhoneUseToolResult(output = collectDeviceInfo(), isError = false)
        }

        val svc = NovoBotAccessibilityService.instance
        if (svc != null && !svc.verifyWindowState()) {
            return PhoneUseToolResult(
                output = "Accessibility Service window state is unavailable (possible OEM kill or permission dialog). Re-enable or restart NovoBot in Android Accessibility Settings.",
                isError = true
            )
        }

        val controller = controllerProvider()
            ?: return PhoneUseToolResult(
                output = ServiceUnavailableException().message ?: "Accessibility service is not enabled.",
                isError = true
            )

        // Respect pause state from the floating HUD overlay
        val overlay = svc?.overlay
        while (overlay?.paused?.value == true) {
            onStatusUpdate?.invoke("Paused")
            delay(250)
        }

        val args = parseArgs(argumentsJSON)
        // Capture stable label / resource-id / class selectors BEFORE the action changes the screen,
        // so saved automations do not depend on ephemeral numeric element indices.
        val replayArgs = captureReplayArguments(name, args, lastScreen)
        onStatusUpdate?.invoke(displayNameFor(name))

        val result = try {
            when (name) {
                "get_screen" -> {
                    val wantShot = args["screenshot"]?.jsonPrimitive?.booleanOrNull ?: includeVisionScreenshots
                    captureAndFormatScreen(controller, withScreenshot = wantShot)
                }
                "screenshot" -> {
                    captureAndFormatScreen(controller, withScreenshot = true)
                }
                "tap", "click_node" -> executeTap(controller, args, long = false, includeVisionScreenshots)
                "long_press" -> executeTap(controller, args, long = true, includeVisionScreenshots)
                "type_text" -> executeTypeText(controller, args, includeVisionScreenshots)
                "scroll" -> executeScroll(controller, args, includeVisionScreenshots)
                "scroll_and_collect" -> executeScrollAndCollect(controller, args, includeVisionScreenshots, onStatusUpdate)
                "record_items" -> executeRecordItems(args)
                "find_sort_filter" -> executeFindSortFilter(controller, args, includeVisionScreenshots, onStatusUpdate)
                "open_overflow" -> executeOpenOverflow(controller, includeVisionScreenshots)
                "swipe" -> executeSwipe(controller, args, includeVisionScreenshots)
                "pinch" -> executePinch(controller, args, includeVisionScreenshots)
                "rotate" -> executeRotate(controller, args, includeVisionScreenshots)
                "two_finger_swipe" -> executeTwoFingerSwipe(controller, args, includeVisionScreenshots)
                "press_key" -> executePressKey(controller, args, includeVisionScreenshots)
                "open_app" -> executeOpenApp(controller, args, includeVisionScreenshots)
                "open_uri" -> executeOpenUri(controller, args, includeVisionScreenshots)
                "list_apps" -> executeListApps(controller, args)
                "wait" -> executeWait(controller, args, includeVisionScreenshots)
                "batch" -> executeBatch(controller, args, includeVisionScreenshots, onStatusUpdate)
                "request_user_login" -> {
                    val reason = args["reason"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                        ?: "Please complete login in the app, then tap Resume."
                    val explicitUrl = args["url"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                    executeLoginHandoff(controller, reason, includeVisionScreenshots, explicitUrl = explicitUrl)
                }
                else -> PhoneUseToolResult("Unknown phone-use tool: $name", isError = true)
            }
        } catch (e: ServiceUnavailableException) {
            PhoneUseToolResult(e.message ?: "Accessibility service unavailable.", isError = true)
        } catch (e: Exception) {
            PhoneUseToolResult("Phone-use error ($name): ${e.localizedMessage ?: e.message}", isError = true)
        }
        return if (replayArgs != null && result.replayArgumentsJSON == null) {
            result.copy(replayArgumentsJSON = replayArgs)
        } else {
            result
        }
    }

    private data class ElementIdentity(
        val packageName: String?,
        val className: String?,
        val label: String?,
        val bounds: com.novogence.novobot.phoneuse.screen.Bounds
    )

    private fun elementIdentity(index: Int, screen: CompressedScreen): ElementIdentity? {
        val node = screen.elements[index] ?: return null
        return ElementIdentity(screen.packageName, node.className, screen.fullLabels[index], node.bounds)
    }

    private fun elementKind(index: Int, screen: CompressedScreen): Pair<String?, String?> =
        screen.elements[index]?.className to screen.fullLabels[index]

    /**
     * Matches the same UI element across screen snapshots:
     * Finds the element [index] from [seen] on the freshly read live screen [now]:
     * - same app, class, label, and bounds: at the same index, else the unique such element;
     * - else, when it only moved (list scrolled or banner shifted it): same app, non-blank
     *   class-and-label pair that is unique on both screens, same width/height, and visible now.
     */
    private fun sameElement(index: Int, seen: CompressedScreen, now: CompressedScreen): Int? {
        val want = elementIdentity(index, seen) ?: return null
        if (elementIdentity(index, now) == want) return index
        now.elements.keys.singleOrNull { elementIdentity(it, now) == want }?.let { return it }

        if (seen.packageName != now.packageName) return null
        val node = seen.elements.getValue(index)
        val kind = elementKind(index, seen)
        if (kind.second.isNullOrBlank()) return null
        if (seen.elements.keys.count { elementKind(it, seen) == kind } != 1) return null
        val moved = now.elements.keys.singleOrNull { elementKind(it, now) == kind } ?: return null
        val b = now.elements.getValue(moved).bounds
        val sameSize = kotlin.math.abs((b.right - b.left) - (node.bounds.right - node.bounds.left)) <= 8 &&
            kotlin.math.abs((b.bottom - b.top) - (node.bounds.bottom - node.bounds.top)) <= 8
        val visible = !b.isEmpty && b.right > 0 && b.bottom > 0 &&
            b.left < now.displayWidth && b.top < now.displayHeight
        return moved.takeIf { sameSize && visible }
    }

    private fun exactPrint(screen: CompressedScreen): Int =
        (screen.packageName.orEmpty() + "\n" + screen.text).hashCode()

    private suspend fun executeTap(
        controller: DeviceController,
        args: JsonObject,
        long: Boolean,
        withShot: Boolean
    ): PhoneUseToolResult {
        val seen = lastScreen
        val hasSelector = hasStableSelector(args)
        val rawIdx = args["index"]?.jsonPrimitive?.intOrNull
        val nx = args["nx"]?.jsonPrimitive?.doubleOrNull
        val ny = args["ny"]?.jsonPrimitive?.doubleOrNull
        val x = args["x"]?.jsonPrimitive?.intOrNull
        val y = args["y"]?.jsonPrimitive?.intOrNull
        val hasNormalized = nx != null && ny != null
        val usedIndexBasedTap = hasSelector || rawIdx != null
        val toolName = if (long) "long_press" else "tap"

        // Always read the LIVE screen right before acting (live-screen pattern).
        val liveSnap = controller.snapshot()
        val now = TreeCompressor.compress(liveSnap)
        lastScreen = now
        val baseline = now.text
        val baselinePkg = now.packageName
        val baselinePrint = exactPrint(now)
        val baselineLabels = normalizedLabelSet(now)

        if (lastTapPackage != null && !isSameScreenState(lastTapPackage, lastTapLabelSet, baselinePkg, baselineLabels)) {
            resetTapAttemptState()
        }
        lastTapPackage = baselinePkg
        lastTapLabelSet = baselineLabels

        var attemptedPoint: Pair<Int, Int>? = null
        var targetDesc = lastAttemptedTargetDesc ?: describeSelectorArgs(args)
        var clickFallback: Pair<Int, Int>? = null
        var usedAutoCoordFallback = false

        // Hard anti-loop guard: if we already tried both methods or had 2+ no-op taps in the
        // same package/screen state, pause immediately and ask the user to focus the element.
        if (consecutiveTapNoOps >= 2 || (triedIndexTapOnScreen && triedCoordTapOnScreen)) {
            return executeManualFocusHandoff(
                controller = controller,
                targetDescription = targetDesc,
                withShot = withShot,
                reasonPrefix = "Already tried both element-tree and coordinate $toolName for $targetDesc without changing the screen."
            )
        }

        val ok: Boolean = if (usedIndexBasedTap) {
            val liveIdx: Int? = if (hasSelector) {
                val (resolvedIdx, selectorError) = resolveElementIndex(controller, args)
                if (selectorError != null) {
                    consecutiveTapNoOps += 1
                    val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                    return if (consecutiveTapNoOps >= 2) {
                        executeManualFocusHandoff(
                            controller = controller,
                            targetDescription = describeSelectorArgs(args),
                            withShot = withShot,
                            reasonPrefix = selectorError
                        )
                    } else {
                        fresh.copy(
                            output = "$selectorError Check the updated screen below (scroll or choose a visible element).\n\n${fresh.output}",
                            isError = true
                        )
                    }
                }
                resolvedIdx
            } else {
                val idx = rawIdx!!
                if (seen == null) {
                    return PhoneUseToolResult("No screen snapshot yet. Call get_screen first.", isError = true)
                }
                // Handle stale targets gracefully: return the fresh live screen instead of
                // interrupting the user with a manual-focus dialog when dynamic content shifts.
                sameElement(idx, seen, now)
                    ?: run {
                        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                        return fresh.copy(
                            output = "STOPPED: the screen changed and element [$idx] shifted or is no longer present. Choose the updated element from the fresh screen below.\n\n${fresh.output}",
                            isError = true
                        )
                    }
            }

            val currentLive = lastScreen ?: now
            val node = liveIdx?.let { currentLive.elements[it] }
                ?: run {
                    val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                    return fresh.copy(
                        output = "Target element was not found on the live screen. Choose from the fresh screen below.\n\n${fresh.output}",
                        isError = true
                    )
                }

            targetDesc = describeElement(node, currentLive.fullLabels[liveIdx])
            lastAttemptedTargetDesc = targetDesc
            lastAttemptedNode = node
            lastAttemptedSelectorArgs = if (hasSelector) args else null
            lastAttemptedLong = long
            val (tx, ty) = currentLive.tapPoint(liveIdx)
            attemptedPoint = tx to ty
            lastAttemptedPoint = attemptedPoint

            if (!triedIndexTapOnScreen) {
                // Semantic-first click: click element via accessibility first; if it returns true,
                // remember clickFallback so we can re-check after settle and touch for real ONCE if ignored.
                val clicked = controller.click(node, long = long)
                triedIndexTapOnScreen = true
                if (clicked) {
                    if (!long) clickFallback = tx to ty
                    true
                } else if (!triedCoordTapOnScreen) {
                    triedCoordTapOnScreen = true
                    usedAutoCoordFallback = true
                    if (long) controller.longPress(tx, ty) else controller.tap(tx, ty)
                } else {
                    false
                }
            } else {
                // Element-tree tap already failed once; try real touch coordinates exactly once.
                triedCoordTapOnScreen = true
                usedAutoCoordFallback = true
                if (long) controller.longPress(tx, ty) else controller.tap(tx, ty)
            }
        } else if (hasNormalized || (x != null && y != null)) {
            val (tx, ty) = if (hasNormalized) {
                resolveNormalizedPoint(nx!!, ny!!)
            } else {
                x!! to y!!
            }
            attemptedPoint = tx to ty
            lastAttemptedPoint = attemptedPoint
            lastAttemptedNode = null
            lastAttemptedSelectorArgs = null
            lastAttemptedLong = long
            if (triedCoordTapOnScreen) {
                return executeManualFocusHandoff(
                    controller = controller,
                    targetDescription = targetDesc,
                    withShot = withShot,
                    reasonPrefix = "Already tried coordinate $toolName on this screen without changing it."
                )
            }
            triedCoordTapOnScreen = true
            if (long) controller.longPress(tx, ty) else controller.tap(tx, ty)
        } else {
            return PhoneUseToolResult("Provide 'target' label, 'target_id', 'index', normalized ('nx', 'ny' in 0..1000), or pixel ('x', 'y').", isError = true)
        }

        if (!ok) {
            consecutiveTapNoOps += 1
            return if (!usedIndexBasedTap || triedCoordTapOnScreen) {
                executeManualFocusHandoff(
                    controller = controller,
                    targetDescription = targetDesc,
                    withShot = withShot,
                    reasonPrefix = "Could not dispatch $toolName for $targetDesc."
                )
            } else {
                val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                fresh.copy(
                    output = "Action failed to dispatch for $targetDesc. Try once with coordinates or pause for user help.\n\n${fresh.output}",
                    isError = true
                )
            }
        }

        // Settle + one extra look before firing the fallback real touch once.
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        var afterScreen = TreeCompressor.compress(controller.snapshot())
        if (clickFallback != null && exactPrint(afterScreen) == baselinePrint) {
            // A slow app may still answer after the quick settle, so look once more before touching.
            controller.settleAfterAction(baseline, SettleKind.ACTION)
            afterScreen = TreeCompressor.compress(controller.snapshot())
            if (exactPrint(afterScreen) == baselinePrint && !triedCoordTapOnScreen) {
                triedCoordTapOnScreen = true
                val (fx, fy) = clickFallback
                if (controller.tap(fx, fy)) {
                    usedAutoCoordFallback = true
                    controller.settleAfterAction(baseline, SettleKind.ACTION)
                }
            }
        }

        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
        val afterScreenLive = lastScreen
        val afterPkg = afterScreenLive?.packageName
        val afterLabels = normalizedLabelSet(afterScreenLive)
        val assertion = buildPostActionAssertion(now, afterScreenLive)
        if (!isSameScreenState(baselinePkg, baselineLabels, afterPkg, afterLabels)) {
            if (baselinePkg != null && afterPkg == baselinePkg) {
                taskMemory.pushBackStack(now, ScrollContainerDetector.findPrimaryVerticalContainer(now)?.second)
            }
            resetTapAttemptState()
            val pt = attemptedPoint
            val prefix = if (usedAutoCoordFallback && pt != null) {
                "[Auto-fallback: element-tree $toolName had no effect, so NovoBot touched (${pt.first}, ${pt.second}) once and succeeded.] $assertion"
            } else {
                assertion
            }
            return fresh.copy(output = "$prefix\n\n${fresh.output}")
        }

        // Screen did not meaningfully change after the attempt(s).
        consecutiveTapNoOps += 1
        if (triedIndexTapOnScreen && triedCoordTapOnScreen) {
            return executeManualFocusHandoff(
                controller = controller,
                targetDescription = targetDesc,
                withShot = withShot,
                reasonPrefix = "OK (no visible change) after trying both element-tree and coordinate $toolName on $targetDesc."
            )
        }
        return if (!usedIndexBasedTap) {
            fresh.copy(
                output = "OK (no visible change) $assertion. Try element index once if listed; if that also fails, pause and ask the user to tap $targetDesc manually.\n\n${fresh.output}"
            )
        } else {
            fresh.copy(output = "OK (no visible change) $assertion\n\n${fresh.output}")
        }
    }

    private suspend fun executeTypeText(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val text = args["text"]?.jsonPrimitive?.contentOrNull
            ?: return PhoneUseToolResult("Missing required 'text'.", isError = true)
        val submit = args["submit"]?.jsonPrimitive?.booleanOrNull ?: false

        val (resolvedIdx, selectorError) = resolveElementIndex(controller, args)
        if (selectorError != null) {
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
            return fresh.copy(
                output = "$selectorError\n\n${fresh.output}",
                isError = true
            )
        }
        val idx = resolvedIdx
            ?: return PhoneUseToolResult("Missing required 'target', 'target_id', or 'index'.", isError = true)

        val screen = lastScreen
            ?: return PhoneUseToolResult("No screen snapshot yet. Call get_screen first.", isError = true)
        val node = screen.elements[idx]
            ?: run {
                val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                return fresh.copy(
                    output = "Element [$idx] not found. Check the fresh screen below and retry.\n\n${fresh.output}",
                    isError = true
                )
            }

        val baseline = screen.text
        val ok = controller.setText(node, text)
        if (!ok) {
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
            return fresh.copy(
                output = "Failed to enter text into element [$idx]. Try tapping the field first or using the updated screen below.\n\n${fresh.output}",
                isError = true
            )
        }
        if (submit) {
            delay(120)
            controller.imeEnter(node)
        }
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private fun buildPostActionAssertion(before: CompressedScreen?, after: CompressedScreen?): String {
        if (before == null || after == null) return ""
        val pkgChanged = before.packageName != after.packageName
        val beforeFocused = before.elements.entries.firstOrNull { it.value.focused }
        val afterFocused = after.elements.entries.firstOrNull { it.value.focused }
        val sameFocus = beforeFocused != null && afterFocused != null &&
            beforeFocused.value.className == afterFocused.value.className &&
            before.fullLabels[beforeFocused.key] == after.fullLabels[afterFocused.key]
        val beforeLabels = ScrollContainerDetector.visibleLabelsIn(before)
        val afterLabels = ScrollContainerDetector.visibleLabelsIn(after)
        val addedCount = afterLabels.count { it !in beforeLabels }
        val parts = mutableListOf<String>()
        if (pkgChanged) {
            parts.add("app changed: ${before.packageName ?: "?"} -> ${after.packageName ?: "?"}")
        } else if (addedCount > 0) {
            parts.add("screen updated (+$addedCount new labels)")
        } else {
            parts.add("screen unchanged")
        }
        if (sameFocus && afterFocused != null) {
            val lbl = after.fullLabels[afterFocused.key].orEmpty().take(32)
            parts.add("focus stayed on ${afterFocused.value.className?.substringAfterLast('.') ?: "View"} \"$lbl\"")
        } else if (beforeFocused?.key != afterFocused?.key && afterFocused != null) {
            val lbl = after.fullLabels[afterFocused.key].orEmpty().take(32)
            parts.add("focus moved to ${afterFocused.value.className?.substringAfterLast('.') ?: "View"} \"$lbl\"")
        }
        return "[assert: ${parts.joinToString("; ")}]"
    }

    private suspend fun executeScroll(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val direction = args["direction"]?.jsonPrimitive?.contentOrNull?.lowercase()
            ?: return PhoneUseToolResult("Missing required 'direction' (up, down, left, right).", isError = true)
        val beforeScreen = lastScreen ?: TreeCompressor.compress(controller.snapshot()).also { lastScreen = it }
        val (resolvedIdx, _) = if (hasStableSelector(args) || args["index"]?.jsonPrimitive?.intOrNull != null) {
            resolveElementIndex(controller, args, timeoutMs = 1500L)
        } else {
            Pair(null, null)
        }
        // Detect the real scrollable container automatically when index is omitted instead of
        // firing blind center-screen swipes that nested carousels/sheets may swallow.
        val detectedContainer = if (resolvedIdx == null) {
            when (direction) {
                "down", "up" -> ScrollContainerDetector.findPrimaryVerticalContainer(beforeScreen)
                "left", "right" -> ScrollContainerDetector.findTopHorizontalBars(beforeScreen, maxTopFraction = 0.7f).firstOrNull()
                else -> null
            }
        } else {
            null
        }
        val targetNode = resolvedIdx?.let { lastScreen?.elements?.get(it) } ?: detectedContainer?.second
        val containerNote = if (targetNode != null) {
            val cls = targetNode.className?.substringAfterLast('.') ?: "Container"
            val idxNote = resolvedIdx ?: detectedContainer?.first
            "target=$cls${idxNote?.let { " [$it]" }.orEmpty()}"
        } else {
            "target=screen"
        }
        if (ScrollContainerDetector.isAtScrollBoundary(targetNode, direction)) {
            val edge = ScrollContainerDetector.boundaryLabel(direction)
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
            return fresh.copy(
                output = "[assert: scroll $direction $containerNote, already at $edge — stopped (do not keep scrolling $direction)]\n\n${fresh.output}"
            )
        }
        val beforeFp = ScrollContainerDetector.containerFingerprint(beforeScreen, targetNode)
        val baseline = beforeScreen.text

        val ok = controller.scroll(targetNode, direction)
        if (!ok) {
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
            val freshContainer = if (resolvedIdx == null) {
                when (direction) {
                    "down", "up" -> lastScreen?.let { ScrollContainerDetector.findPrimaryVerticalContainer(it)?.second }
                    "left", "right" -> lastScreen?.let { ScrollContainerDetector.findTopHorizontalBars(it, maxTopFraction = 0.7f).firstOrNull()?.second }
                    else -> null
                }
            } else {
                lastScreen?.elements?.get(resolvedIdx)
            }
            val msg = if (ScrollContainerDetector.isAtScrollBoundary(freshContainer, direction)) {
                val edge = ScrollContainerDetector.boundaryLabel(direction)
                "[assert: scroll $direction $containerNote, reached $edge — stopped (do not keep scrolling $direction)]"
            } else {
                "Scroll $direction failed (no scrollable target accepted the action). Review the current screen below."
            }
            return fresh.copy(
                output = "$msg\n\n${fresh.output}",
                isError = !ScrollContainerDetector.isAtScrollBoundary(freshContainer, direction)
            )
        }
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        taskMemory.noteScrollStep(direction)
        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
        val afterScreen = lastScreen
        val afterFp = afterScreen?.let { ScrollContainerDetector.containerFingerprint(it, targetNode) }
        val afterContainer = afterScreen?.let { screen ->
            if (resolvedIdx != null) screen.elements[resolvedIdx]
            else when (direction) {
                "down", "up" -> ScrollContainerDetector.findPrimaryVerticalContainer(screen)?.second
                "left", "right" -> ScrollContainerDetector.findTopHorizontalBars(screen, maxTopFraction = 0.7f).firstOrNull()?.second
                else -> null
            }
        }
        val movedNote = when {
            ScrollContainerDetector.isAtScrollBoundary(afterContainer, direction) ->
                "reached ${ScrollContainerDetector.boundaryLabel(direction)} — stopped (do not keep scrolling $direction)"
            afterFp != null && afterFp == beforeFp ->
                "unchanged (at ${ScrollContainerDetector.boundaryLabel(direction)} boundary — stop scrolling $direction)"
            else -> "moved"
        }
        val ledgerNote = afterScreen?.let {
            val added = taskMemory.extractAndRecordFromViewport(it, targetNode)
            if (added.isNotEmpty()) "; ledger +${added.size} new (total ${taskMemory.itemCount})" else ""
        }.orEmpty()
        return fresh.copy(
            output = "[assert: scroll $direction $containerNote, $movedNote$ledgerNote]\n\n${fresh.output}"
        )
    }

    /**
     * Deterministic controller-driven scroll-and-collect loop:
     * - Detects the actual scrollable container (RecyclerView/LazyColumn/ScrollView/WebView).
     * - Tries programmatic ACTION_SCROLL_FORWARD first, falling back to bounded gestures.
     * - Waits for UI settle + brief async pagination window after each scroll.
     * - Verifies end-of-list via container fingerprints & consecutive no-change streak (never swipe count).
     * - Canonicalizes & deduplicates every item inside TaskMemory to survive virtualized recycling.
     * - Returns a compact ledger summary + viewport diff + current valid indices.
     */
    private suspend fun executeScrollAndCollect(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean,
        onStatusUpdate: ((String) -> Unit)?
    ): PhoneUseToolResult {
        val direction = resolveScrollCollectDirection(args["direction"]?.jsonPrimitive?.contentOrNull)
        val maxScrolls = (args["max_scrolls"]?.jsonPrimitive?.intOrNull ?: 15).coerceIn(1, 30)
        val findText = args["find_text"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val explicitIdx = args["index"]?.jsonPrimitive?.intOrNull
        val resetLedger = args["reset_ledger"]?.jsonPrimitive?.booleanOrNull ?: false
        if (resetLedger) taskMemory.reset()

        var currentScreen = TreeCompressor.compress(controller.snapshot())
        lastScreen = currentScreen
        fun detectContainer(screen: CompressedScreen): Pair<Int, UiNode>? =
            if (explicitIdx != null) {
                screen.elements[explicitIdx]?.let { explicitIdx to it }
            } else if (direction == "left" || direction == "right") {
                ScrollContainerDetector.findTopHorizontalBars(screen, maxTopFraction = 0.7f).firstOrNull()
            } else {
                ScrollContainerDetector.findPrimaryVerticalContainer(screen)
            }

        var activeContainerPair = detectContainer(currentScreen)
        var targetContainerIdx = activeContainerPair?.first
        var targetContainerNode = activeContainerPair?.second

        taskMemory.recordVisitedScreen(currentScreen, targetContainerNode)
        taskMemory.extractAndRecordFromViewport(currentScreen, targetContainerNode)
        val startingCount = taskMemory.itemCount
        val initialDiff = taskMemory.computeViewportDiff(currentScreen, targetContainerNode)

        var lastFp = ScrollContainerDetector.containerFingerprint(currentScreen, targetContainerNode)
        var scrollCount = 0
        var semanticCount = 0
        var gestureCount = 0
        var preferGesture = false
        var useScreenGesture = false
        var noChangeStreak = 0
        var stopReason = "max_scrolls reached"
        var foundTargetMatch: String? = null

        if (findText != null) {
            foundTargetMatch = currentScreen.fullLabels.values.firstOrNull {
                it.contains(findText, ignoreCase = true)
            }
            if (foundTargetMatch != null) stopReason = "target found"
        }

        while (foundTargetMatch == null && scrollCount < maxScrolls) {
            if (direction == "down" && ScrollContainerDetector.hasEndOfListFooter(currentScreen)) {
                stopReason = "end-of-list footer detected"
                break
            }
            // Re-resolve the active container on each iteration so collapsing headers or
            // recycled views never leave us scrolling a stale UiNode.
            if (explicitIdx == null) {
                activeContainerPair = detectContainer(currentScreen)
                targetContainerIdx = activeContainerPair?.first
                targetContainerNode = activeContainerPair?.second
            }
            if (ScrollContainerDetector.isAtScrollBoundary(targetContainerNode, direction)) {
                val edge = ScrollContainerDetector.boundaryLabel(direction)
                stopReason = "reached $edge of list"
                break
            }
            val activeScope = if (useScreenGesture) null else targetContainerNode
            scrollCount += 1
            onStatusUpdate?.invoke("Collecting list $direction ($scrollCount/$maxScrolls, ${taskMemory.itemCount} items)...")
            val baseline = currentScreen.text
            var usedGestureThisStep = false
            val dispatched = if (preferGesture) {
                usedGestureThisStep = true
                gestureCount += 1
                controller.scrollGesture(activeScope, direction)
            } else {
                val okSemantic = controller.scroll(targetContainerNode, direction)
                if (okSemantic) {
                    semanticCount += 1
                    true
                } else {
                    // Check fresh screen before firing any gesture fallback: if semantic scroll
                    // refused because we hit the top/bottom boundary, stop right away.
                    val checkScreen = TreeCompressor.compress(controller.snapshot())
                    lastScreen = checkScreen
                    val checkContainer = if (explicitIdx == null) detectContainer(checkScreen)?.second else targetContainerNode
                    if (ScrollContainerDetector.isAtScrollBoundary(checkContainer, direction)) {
                        currentScreen = checkScreen
                        targetContainerNode = checkContainer
                        stopReason = "reached ${ScrollContainerDetector.boundaryLabel(direction)} of list"
                        break
                    }
                    usedGestureThisStep = true
                    gestureCount += 1
                    controller.scrollGesture(activeScope, direction)
                }
            }
            if (!dispatched) {
                stopReason = "reached ${ScrollContainerDetector.boundaryLabel(direction)} of list"
                break
            }
            controller.settleAfterAction(baseline, SettleKind.ACTION)
            // Short quiet pause for async pagination (e.g. infinite-scroll WebViews/RecyclerViews)
            delay(250)

            var nextSnap = controller.snapshot()
            currentScreen = TreeCompressor.compress(nextSnap)
            lastScreen = currentScreen
            var newlyAdded = taskMemory.extractAndRecordFromViewport(currentScreen, activeScope)
            var nextFp = ScrollContainerDetector.containerFingerprint(currentScreen, activeScope)
            var postContainer = if (explicitIdx == null) detectContainer(currentScreen)?.second else targetContainerNode

            // Stop immediately if we just arrived at the top/bottom/start/end boundary.
            if (ScrollContainerDetector.isAtScrollBoundary(postContainer, direction)) {
                taskMemory.noteScrollStep(direction)
                taskMemory.recordVisitedScreen(currentScreen, if (useScreenGesture) null else postContainer)
                targetContainerNode = postContainer
                stopReason = "reached ${ScrollContainerDetector.boundaryLabel(direction)} of list"
                break
            }

            if (direction == "down" && ScrollContainerDetector.hasEndOfListFooter(currentScreen)) {
                taskMemory.noteScrollStep(direction)
                taskMemory.recordVisitedScreen(currentScreen, if (useScreenGesture) null else postContainer)
                stopReason = "end-of-list footer detected"
                break
            }

            var triedAllFallbacksThisStep = false
            // If semantic ACTION_SCROLL_DOWN/FORWARD returned true without moving the viewport
            // (common on WebViews, nested headers, or Compose lists), immediately retry ONCE with
            // a direct bounded gesture swipe and switch to gesture mode for the rest of this pass.
            if (!usedGestureThisStep && nextFp == lastFp && newlyAdded.isEmpty()) {
                val fallbackNode = if (targetContainerNode?.scrollable == true) targetContainerNode else null
                val beforeFallbackFp = ScrollContainerDetector.containerFingerprint(currentScreen, fallbackNode)
                val fallbackOk = controller.scrollGesture(fallbackNode, direction)
                if (fallbackOk) {
                    gestureCount += 1
                    controller.settleAfterAction(currentScreen.text, SettleKind.ACTION)
                    delay(300)
                    nextSnap = controller.snapshot()
                    currentScreen = TreeCompressor.compress(nextSnap)
                    lastScreen = currentScreen
                    newlyAdded = taskMemory.extractAndRecordFromViewport(currentScreen, fallbackNode)
                    val afterFallbackFp = ScrollContainerDetector.containerFingerprint(currentScreen, fallbackNode)
                    nextFp = ScrollContainerDetector.containerFingerprint(currentScreen, activeScope)
                    if (afterFallbackFp != beforeFallbackFp || newlyAdded.isNotEmpty()) {
                        preferGesture = true
                        if (fallbackNode == null) {
                            useScreenGesture = true
                            nextFp = afterFallbackFp
                        }
                    } else if (fallbackNode != null) {
                        // Container-bounded swipe also failed to move; retry once with a safe
                        // middle-screen swipe before concluding we hit the boundary.
                        val beforeScreenFp = ScrollContainerDetector.containerFingerprint(currentScreen, null)
                        if (controller.scrollGesture(null, direction)) {
                            triedAllFallbacksThisStep = true
                            gestureCount += 1
                            controller.settleAfterAction(currentScreen.text, SettleKind.ACTION)
                            delay(300)
                            nextSnap = controller.snapshot()
                            currentScreen = TreeCompressor.compress(nextSnap)
                            lastScreen = currentScreen
                            newlyAdded = taskMemory.extractAndRecordFromViewport(currentScreen, null)
                            val afterScreenFp = ScrollContainerDetector.containerFingerprint(currentScreen, null)
                            nextFp = ScrollContainerDetector.containerFingerprint(currentScreen, activeScope)
                            if (afterScreenFp != beforeScreenFp || newlyAdded.isNotEmpty()) {
                                preferGesture = true
                                useScreenGesture = true
                                nextFp = afterScreenFp
                            }
                        }
                    } else {
                        triedAllFallbacksThisStep = true
                    }
                    postContainer = if (explicitIdx == null) detectContainer(currentScreen)?.second else targetContainerNode
                }
            }

            taskMemory.noteScrollStep(direction)
            taskMemory.recordVisitedScreen(currentScreen, if (useScreenGesture) null else postContainer)
            targetContainerNode = postContainer

            if (findText != null) {
                foundTargetMatch = currentScreen.fullLabels.values.firstOrNull {
                    it.contains(findText, ignoreCase = true)
                }
                if (foundTargetMatch != null) {
                    stopReason = "target found"
                    break
                }
            }

            if (ScrollContainerDetector.isAtScrollBoundary(postContainer, direction)) {
                stopReason = "reached ${ScrollContainerDetector.boundaryLabel(direction)} of list"
                break
            }

            if (nextFp == lastFp && newlyAdded.isEmpty()) {
                // If we already tried semantic + gesture fallbacks on this step and got zero
                // movement, wait once briefly for async pagination and stop immediately instead
                // of firing another full round of redundant scrolls against the boundary.
                if (triedAllFallbacksThisStep) {
                    delay(350)
                    val verifyScreen = TreeCompressor.compress(controller.snapshot())
                    lastScreen = verifyScreen
                    val verifyAdded = taskMemory.extractAndRecordFromViewport(verifyScreen, if (useScreenGesture) null else postContainer)
                    val verifyFp = ScrollContainerDetector.containerFingerprint(verifyScreen, if (useScreenGesture) null else postContainer)
                    currentScreen = verifyScreen
                    if (verifyFp == lastFp && verifyAdded.isEmpty()) {
                        stopReason = "reached ${ScrollContainerDetector.boundaryLabel(direction)} (no movement after fallback)"
                        break
                    }
                    noChangeStreak = 0
                    lastFp = verifyFp
                } else {
                    noChangeStreak += 1
                    if (noChangeStreak >= NO_CHANGE_STREAK_LIMIT) {
                        stopReason = "reached ${ScrollContainerDetector.boundaryLabel(direction)} ($noChangeStreak unchanged scrolls)"
                        break
                    }
                    delay(350)
                }
            } else {
                noChangeStreak = 0
            }
            lastFp = nextFp
        }

        val endDiff = taskMemory.computeViewportDiff(currentScreen, if (useScreenGesture) null else targetContainerNode)
        var shotBase64: String? = null
        if (withShot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val marks = currentScreen.elements.entries
                .filter { (_, node) -> node.isActionable }
                .take(MAX_MARKS)
                .map { (i, node) -> ScreenMark(i, (node.uncovered ?: node.bounds)) }
            val bytes = runCatching { controller.markedScreenshot(marks) }.getOrNull()
            if (bytes != null) shotBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
        }

        val containerDesc = targetContainerNode?.className?.substringAfterLast('.')?.let {
            "$it${targetContainerIdx?.let { i -> " [$i]" }.orEmpty()}"
        } ?: "screen"
        val collectedNew = taskMemory.itemCount - startingCount
        val output = buildString {
            appendLine("scroll_and_collect finished: direction=$direction, container=$containerDesc, scrolls=$scrollCount, semantic=$semanticCount, gesture=$gestureCount, stop_reason=\"$stopReason\", new_items=$collectedNew, total_unique=${taskMemory.itemCount}")
            if (direction == "up" && collectedNew == 0) {
                appendLine("Note: direction='up' scrolls toward the TOP of the list. To collect items below, call scroll_and_collect with direction='down' (or omit direction).")
            }
            if (foundTargetMatch != null) {
                appendLine("Matched target \"$findText\": \"$foundTargetMatch\"")
            }
            appendLine(taskMemory.compactLedgerSummary(maxItems = 50))
            val diffItems = (if (scrollCount == 0) initialDiff else endDiff).take(20)
            if (diffItems.isNotEmpty()) {
                appendLine("--- VIEWPORT DIFF (latest frame) ---")
                diffItems.forEach { appendLine("  + $it") }
            }
            appendLine("--- CURRENT VISIBLE SCREEN (indices valid for actions) ---")
            append(currentScreen.text)
            if (shotBase64 != null) append("\n[Set-of-Mark annotated screenshot attached]")
        }
        return PhoneUseToolResult(output = output, isError = false, screenshotBase64 = shotBase64)
    }

    /**
     * Merges structured items extracted by the LLM (map-reduce pass) into the externalized
     * TaskMemory ledger with deterministic canonicalization and deduplication.
     */
    private fun executeRecordItems(args: JsonObject): PhoneUseToolResult {
        val arr = args["items"] as? JsonArray
            ?: return PhoneUseToolResult("Missing required 'items' array.", isError = true)
        val sourceScreen = args["source_screen"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: lastScreen?.packageName.orEmpty().ifBlank { "manual" }
        val toAdd = mutableListOf<ExtractedItem>()
        for (el in arr) {
            val obj = el as? JsonObject ?: continue
            val title = obj["title"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (title.isEmpty()) continue
            val price = obj["price"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val subtitle = obj["subtitle"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val sponsored = obj["sponsored"]?.jsonPrimitive?.booleanOrNull ?: false
            toAdd.add(
                ExtractedItem(
                    key = "",
                    title = title,
                    normalizedTitle = "",
                    price = price,
                    subtitle = subtitle,
                    isSponsored = sponsored,
                    sourceScreen = sourceScreen
                )
            )
        }
        val added = taskMemory.recordItems(toAdd)
        return PhoneUseToolResult(
            output = "Recorded $added new unique item${if (added == 1) "" else "s"} (${toAdd.size - added} duplicate${if (toAdd.size - added == 1) "" else "s"} merged).\n${taskMemory.compactLedgerSummary()}"
        )
    }

    /**
     * Deterministically opens the toolbar overflow menu (`More options`, `⋮`, or top-right icon).
     */
    private suspend fun executeOpenOverflow(
        controller: DeviceController,
        withShot: Boolean
    ): PhoneUseToolResult {
        val before = TreeCompressor.compress(controller.snapshot())
        lastScreen = before
        val overflow = ControlDiscovery.findOverflowCandidate(before)
            ?: run {
                val cropped = if (withShot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    runCatching { controller.croppedScreenshot(ControlDiscovery.headerCropBounds(before)) }
                        .getOrNull()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
                } else null
                return PhoneUseToolResult(
                    output = "No overflow menu button found in header tree.${if (cropped != null) " [Cropped top-bar screenshot attached for targeted visual inspection]" else ""}\n\n${before.text}",
                    isError = true,
                    screenshotBase64 = cropped
                )
            }
        val (tx, ty) = before.tapPoint(overflow.index)
        val ok = controller.click(overflow.node, long = false) || controller.tap(tx, ty)
        if (!ok) {
            return PhoneUseToolResult("Failed to open overflow menu (${overflow.label}).", isError = true)
        }
        controller.settleAfterAction(before.text, SettleKind.ACTION)
        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
        val assertion = buildPostActionAssertion(before, lastScreen)
        return fresh.copy(
            output = "Opened overflow candidate [${overflow.index}] \"${overflow.label}\" (${overflow.reason}). $assertion\n\n${fresh.output}"
        )
    }

    /**
     * Bounded deterministic discovery sub-routine for Sort/Filter controls:
     * 0. Checks TransitionCache for a previously discovered path on this package.
     * 1. Ranks candidates on the current screen (text, contentDescription, tooltipText, viewId, structure).
     * 2. Horizontally scrolls top chip bars if present.
     * 3. Checks the toolbar overflow menu (backing out cleanly if absent).
     * 4. Checks a primary Filter button to reveal a sheet containing Sort options.
     * 5. If the header has zero labeled interactive nodes, crops ONLY the top bar for targeted VLM check.
     */
    private suspend fun executeFindSortFilter(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean,
        onStatusUpdate: ((String) -> Unit)?
    ): PhoneUseToolResult {
        val goal = args["goal"]?.jsonPrimitive?.contentOrNull?.trim()?.ifEmpty { "sort" } ?: "sort"
        val openIfFound = args["open"]?.jsonPrimitive?.booleanOrNull ?: true
        val initialScreen = TreeCompressor.compress(controller.snapshot())
        lastScreen = initialScreen
        val pkg = initialScreen.packageName.orEmpty()

        // 0. Check cached transition path for this package + goal
        val cached = ControlDiscovery.getCachedPath(pkg, goal)
        if (cached != null) {
            val cachedIdx = findElementIndexBySelector(initialScreen, cached.label, cached.viewId, cached.className)
            if (cachedIdx != null) {
                val node = initialScreen.elements[cachedIdx]
                if (openIfFound && node != null) {
                    val (tx, ty) = initialScreen.tapPoint(cachedIdx)
                    controller.click(node, long = false) || controller.tap(tx, ty)
                    controller.settleAfterAction(initialScreen.text, SettleKind.ACTION)
                    val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                    return fresh.copy(
                        output = "Opened cached $goal control \"${cached.label}\" (strategy=${cached.strategy}).\n\n${fresh.output}"
                    )
                }
                return PhoneUseToolResult(
                    output = "Found cached $goal control at [$cachedIdx] \"${cached.label}\" (strategy=${cached.strategy}).\n\n${initialScreen.text}"
                )
            }
        }

        // 1. Direct candidate scan on frame 1
        val direct = ControlDiscovery.rankSortFilterCandidates(initialScreen, goal)
        val topDirect = direct.firstOrNull { it.score >= 70 }
        if (topDirect != null) {
            ControlDiscovery.cachePath(
                CachedControlPath(pkg, goal, DiscoveryStrategy.DIRECT_NODE, topDirect.label, topDirect.node.viewId, topDirect.node.className)
            )
            if (openIfFound) {
                val (tx, ty) = initialScreen.tapPoint(topDirect.index)
                controller.click(topDirect.node, long = false) || controller.tap(tx, ty)
                controller.settleAfterAction(initialScreen.text, SettleKind.ACTION)
                val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                return fresh.copy(
                    output = "Found and opened $goal control [${topDirect.index}] \"${topDirect.label}\" (score=${topDirect.score}, ${topDirect.reason}).\n\n${fresh.output}"
                )
            }
            return formatCandidatesResult(goal, direct, initialScreen)
        }

        // 2. Bounded horizontal scroll on top chip bar(s)
        val chipBars = ScrollContainerDetector.findTopHorizontalBars(initialScreen)
        if (chipBars.isNotEmpty()) {
            onStatusUpdate?.invoke("Checking top chip bar for $goal...")
            val (_, barNode) = chipBars.first()
            for (step in 1..2) {
                val before = lastScreen ?: initialScreen
                val moved = controller.scroll(barNode, "right")
                if (!moved) break
                controller.settleAfterAction(before.text, SettleKind.ACTION)
                val scrolledScreen = TreeCompressor.compress(controller.snapshot())
                lastScreen = scrolledScreen
                val foundInBar = ControlDiscovery.rankSortFilterCandidates(scrolledScreen, goal)
                val winner = foundInBar.firstOrNull { it.score >= 70 }
                if (winner != null) {
                    ControlDiscovery.cachePath(
                        CachedControlPath(pkg, goal, DiscoveryStrategy.HORIZONTAL_CHIP_BAR, winner.label, winner.node.viewId, winner.node.className)
                    )
                    if (openIfFound) {
                        val (tx, ty) = scrolledScreen.tapPoint(winner.index)
                        controller.click(winner.node, long = false) || controller.tap(tx, ty)
                        controller.settleAfterAction(scrolledScreen.text, SettleKind.ACTION)
                        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                        return fresh.copy(
                            output = "Found $goal control in top chip bar (scroll $step): \"${winner.label}\".\n\n${fresh.output}"
                        )
                    }
                    return formatCandidatesResult(goal, foundInBar, scrolledScreen)
                }
            }
        }

        // 3. Check toolbar overflow menu (backing out cleanly if the target isn't inside)
        val screenForOverflow = lastScreen ?: initialScreen
        val overflow = ControlDiscovery.findOverflowCandidate(screenForOverflow)
        if (overflow != null && overflow.score >= 85) {
            onStatusUpdate?.invoke("Checking overflow menu for $goal...")
            val (ox, oy) = screenForOverflow.tapPoint(overflow.index)
            if (controller.click(overflow.node, long = false) || controller.tap(ox, oy)) {
                controller.settleAfterAction(screenForOverflow.text, SettleKind.ACTION)
                val menuScreen = TreeCompressor.compress(controller.snapshot())
                lastScreen = menuScreen
                val inMenu = ControlDiscovery.rankSortFilterCandidates(menuScreen, goal)
                val menuWinner = inMenu.firstOrNull { it.score >= 70 }
                if (menuWinner != null) {
                    ControlDiscovery.cachePath(
                        CachedControlPath(pkg, goal, DiscoveryStrategy.OVERFLOW_MENU, menuWinner.label, menuWinner.node.viewId, menuWinner.node.className)
                    )
                    if (openIfFound) {
                        val (mx, my) = menuScreen.tapPoint(menuWinner.index)
                        controller.click(menuWinner.node, long = false) || controller.tap(mx, my)
                        controller.settleAfterAction(menuScreen.text, SettleKind.ACTION)
                        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                        return fresh.copy(
                            output = "Found $goal control in overflow menu: \"${menuWinner.label}\".\n\n${fresh.output}"
                        )
                    }
                    return formatCandidatesResult(goal, inMenu, menuScreen)
                } else {
                    controller.globalAction(GlobalAction.BACK)
                    controller.settleAfterAction(menuScreen.text, SettleKind.ACTION)
                    lastScreen = TreeCompressor.compress(controller.snapshot())
                }
            }
        }

        // 4. If looking for sort, try opening a primary Filter sheet if present
        val currentForSheet = lastScreen ?: initialScreen
        if (!goal.contains("filter", ignoreCase = true)) {
            val filterCandidate = ControlDiscovery.rankSortFilterCandidates(currentForSheet, "filter")
                .firstOrNull { it.score >= 70 }
            if (filterCandidate != null) {
                ControlDiscovery.cachePath(
                    CachedControlPath(pkg, goal, DiscoveryStrategy.FILTER_SHEET, filterCandidate.label, filterCandidate.node.viewId, filterCandidate.node.className)
                )
                if (openIfFound) {
                    val (fx, fy) = currentForSheet.tapPoint(filterCandidate.index)
                    controller.click(filterCandidate.node, long = false) || controller.tap(fx, fy)
                    controller.settleAfterAction(currentForSheet.text, SettleKind.ACTION)
                    val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                    return fresh.copy(
                        output = "Opened Filter sheet [${filterCandidate.index}] \"${filterCandidate.label}\" to look for $goal options.\n\n${fresh.output}"
                    )
                }
            }
        }

        // 5. Targeted header crop only when the header yields zero labeled interactive candidates
        val finalScreen = lastScreen ?: initialScreen
        val cropB64 = if (withShot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && ControlDiscovery.hasAmbiguousHeader(finalScreen)) {
            runCatching { controller.croppedScreenshot(ControlDiscovery.headerCropBounds(finalScreen)) }
                .getOrNull()?.let { Base64.encodeToString(it, Base64.NO_WRAP) }
        } else null

        val note = if (cropB64 != null) {
            "No $goal control found deterministically (header has zero labeled controls). [Cropped top-bar screenshot attached for targeted visual inspection]"
        } else if (direct.isNotEmpty()) {
            val summary = direct.take(5).joinToString("; ") { "[${it.index}] \"${it.label}\" (score=${it.score}, ${it.reason})" }
            "No high-confidence $goal control found. Weak candidates: $summary"
        } else {
            "No $goal or filter control found after checking current screen, top chip bar, and overflow menu."
        }
        return PhoneUseToolResult(
            output = "$note\n\n${finalScreen.text}",
            isError = false,
            screenshotBase64 = cropB64
        )
    }

    private fun formatCandidatesResult(
        goal: String,
        candidates: List<ControlCandidate>,
        screen: CompressedScreen
    ): PhoneUseToolResult {
        val listText = candidates.take(8).joinToString("\n") {
            "  - [${it.index}] \"${it.label}\" (${it.zone}, score=${it.score}, ${it.reason})"
        }
        return PhoneUseToolResult(
            output = "Ranked $goal candidates:\n$listText\n\n${screen.text}"
        )
    }

    private suspend fun executeSwipe(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val x1 = args["x1"]?.jsonPrimitive?.intOrNull
        val y1 = args["y1"]?.jsonPrimitive?.intOrNull
        val x2 = args["x2"]?.jsonPrimitive?.intOrNull
        val y2 = args["y2"]?.jsonPrimitive?.intOrNull
        val durationMs = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 300L
        if (x1 == null || y1 == null || x2 == null || y2 == null) {
            return PhoneUseToolResult("Missing swipe coordinates (x1, y1, x2, y2).", isError = true)
        }
        val baseline = lastScreen?.text
        val ok = controller.swipe(x1, y1, x2, y2, durationMs)
        if (!ok) {
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
            return fresh.copy(output = "Swipe failed.\n\n${fresh.output}", isError = true)
        }
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun executePinch(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val x = args["x"]?.jsonPrimitive?.intOrNull
        val y = args["y"]?.jsonPrimitive?.intOrNull
        val zoom = args["zoom"]?.jsonPrimitive?.contentOrNull?.lowercase()
        if (x == null || y == null || (zoom != "in" && zoom != "out")) {
            return PhoneUseToolResult("Provide x, y, and zoom ('in' or 'out').", isError = true)
        }
        val baseline = lastScreen?.text
        val ok = controller.pinch(x, y, zoomIn = zoom == "in")
        if (!ok) return PhoneUseToolResult("Pinch gesture failed.", isError = true)
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun executeRotate(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val x = args["x"]?.jsonPrimitive?.intOrNull
        val y = args["y"]?.jsonPrimitive?.intOrNull
        val dir = args["direction"]?.jsonPrimitive?.contentOrNull?.lowercase()
        val deg = args["degrees"]?.jsonPrimitive?.intOrNull
        val spreadPx = args["spread_px"]?.jsonPrimitive?.intOrNull
        if (x == null || y == null || deg == null || (dir != "clockwise" && dir != "counterclockwise")) {
            return PhoneUseToolResult("Provide x, y, direction ('clockwise'/'counterclockwise'), and degrees (1..180).", isError = true)
        }
        val signedDeg = if (dir == "counterclockwise") -deg else deg
        val plan = controller.planRotate(x, y, signedDeg, spreadPx)
            ?: return PhoneUseToolResult("Cannot fit rotation gesture at ($x, $y).", isError = true)
        val baseline = lastScreen?.text
        val ok = controller.executeTwoFinger(plan)
        if (!ok) return PhoneUseToolResult("Rotation gesture failed.", isError = true)
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        val res = captureAndFormatScreen(controller, withScreenshot = withShot)
        return res.copy(output = "Rotated ${plan.degrees} deg around (${plan.cx},${plan.cy}).\n\n${res.output}")
    }

    private suspend fun executeTwoFingerSwipe(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val x1 = args["x1"]?.jsonPrimitive?.intOrNull
        val y1 = args["y1"]?.jsonPrimitive?.intOrNull
        val x2 = args["x2"]?.jsonPrimitive?.intOrNull
        val y2 = args["y2"]?.jsonPrimitive?.intOrNull
        val durationMs = args["duration_ms"]?.jsonPrimitive?.longOrNull ?: 300L
        if (x1 == null || y1 == null || x2 == null || y2 == null) {
            return PhoneUseToolResult("Provide x1, y1, x2, y2.", isError = true)
        }
        val plan = controller.planTwoFingerSwipe(x1, y1, x2, y2)
            ?: return PhoneUseToolResult("Cannot fit two-finger swipe.", isError = true)
        val baseline = lastScreen?.text
        val ok = controller.executeTwoFinger(plan, durationMs)
        if (!ok) return PhoneUseToolResult("Two-finger swipe failed.", isError = true)
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun executePressKey(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val key = args["key"]?.jsonPrimitive?.contentOrNull?.lowercase()
        val action = when (key) {
            "back" -> GlobalAction.BACK
            "home" -> GlobalAction.HOME
            "recents" -> GlobalAction.RECENTS
            "notifications" -> GlobalAction.NOTIFICATIONS
            "quick_settings" -> GlobalAction.QUICK_SETTINGS
            else -> return PhoneUseToolResult("Unsupported key: $key", isError = true)
        }
        val baseline = lastScreen?.text
        val ok = controller.globalAction(action)
        if (!ok) return PhoneUseToolResult("Failed to press key '$key'.", isError = true)
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
        if (action == GlobalAction.BACK) {
            val popped = taskMemory.popBackStack()
            if (popped != null) {
                val afterSig = lastScreen?.let { ScrollContainerDetector.containerFingerprint(it) }
                val matchNote = if (afterSig == popped.screenSignature) {
                    "matched previous screen"
                } else {
                    "screen differs from snapshot (expected: ${popped.labelDigest.ifBlank { "previous screen" }})"
                }
                return fresh.copy(
                    output = "[back-stack: resumed at offset ${popped.scrollOffsetSteps}; $matchNote]\n\n${fresh.output}"
                )
            }
        }
        return fresh
    }

    private suspend fun executeOpenApp(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val pkgArg = args["package"]?.jsonPrimitive?.contentOrNull?.trim()
        val nameArg = args["name"]?.jsonPrimitive?.contentOrNull?.trim()
        val fresh = args["fresh"]?.jsonPrimitive?.booleanOrNull ?: false

        val targetPkg = if (!pkgArg.isNullOrEmpty()) {
            pkgArg
        } else if (!nameArg.isNullOrEmpty()) {
            val apps = controller.installedApps()
            apps.firstOrNull { it.label.equals(nameArg, ignoreCase = true) }?.packageName
                ?: apps.firstOrNull { it.label.contains(nameArg, ignoreCase = true) }?.packageName
                ?: apps.firstOrNull { it.packageName.contains(nameArg, ignoreCase = true) }?.packageName
                ?: return PhoneUseToolResult("No installed app found matching \"$nameArg\".", isError = true)
        } else {
            return PhoneUseToolResult("Provide 'package' or 'name'.", isError = true)
        }

        val baseline = lastScreen?.text
        val ok = controller.launchApp(targetPkg, fresh = fresh)
        if (!ok) return PhoneUseToolResult("Could not launch app '$targetPkg'.", isError = true)
        controller.settleAfterAction(baseline, SettleKind.APP)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun executeOpenUri(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val uri = args["uri"]?.jsonPrimitive?.contentOrNull?.trim()
            ?: return PhoneUseToolResult("Missing 'uri'.", isError = true)
        val baseline = lastScreen?.text
        val ok = controller.openUri(uri)
        if (!ok) return PhoneUseToolResult("Could not open URI: $uri", isError = true)
        controller.settleAfterAction(baseline, SettleKind.LINK)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun executeListApps(controller: DeviceController, args: JsonObject): PhoneUseToolResult {
        val query = args["query"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val apps = controller.installedApps()
            .filter {
                query.isEmpty() ||
                    it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
            .sortedBy { it.label.lowercase() }
            .take(80)
        if (apps.isEmpty()) {
            return PhoneUseToolResult("No installed apps matched \"$query\".")
        }
        val lines = apps.joinToString("\n") { "${it.label} (${it.packageName})" }
        return PhoneUseToolResult("Installed apps (${apps.size}):\n$lines")
    }

    private suspend fun executeWait(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val ms = (args["ms"]?.jsonPrimitive?.longOrNull ?: 1000L).coerceIn(100L, 5000L)
        delay(ms)
        controller.waitForIdle(1000L)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun executeBatch(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean,
        onStatusUpdate: ((String) -> Unit)?
    ): PhoneUseToolResult {
        val actions = args["actions"] as? JsonArray
            ?: return PhoneUseToolResult("Missing 'actions' array.", isError = true)
        val log = StringBuilder()
        for ((idx, element) in actions.withIndex()) {
            val stepObj = element as? JsonObject ?: continue
            val tool = stepObj["tool"]?.jsonPrimitive?.contentOrNull ?: continue
            var stepArgs = (stepObj["args"] as? JsonObject) ?: buildJsonObject { }
            val targetLabel = stepArgs["target"]?.jsonPrimitive?.contentOrNull
            val targetId = stepArgs["target_id"]?.jsonPrimitive?.contentOrNull
            val targetClass = stepArgs["target_class"]?.jsonPrimitive?.contentOrNull

            // If a stable selector is specified, wait up to 4s for a matching element to appear
            if (!targetLabel.isNullOrBlank() || !targetId.isNullOrBlank()) {
                val foundIdx = waitForTargetSelector(controller, targetLabel, targetId, targetClass)
                if (foundIdx == null) {
                    val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
                    val desc = targetLabel?.takeIf { it.isNotBlank() } ?: targetId.orEmpty()
                    return fresh.copy(
                        output = "${log}STOPPED at batch step ${idx + 1}: target \"$desc\" did not appear.\n\n${fresh.output}",
                        isError = true
                    )
                }
                stepArgs = buildJsonObject {
                    stepArgs.forEach { (k, v) ->
                        if (k != "target" && k != "target_id" && k != "target_class") put(k, v)
                    }
                    put("index", JsonPrimitive(foundIdx))
                }
            }

            onStatusUpdate?.invoke("Step ${idx + 1}/${actions.size}: ${displayNameFor(tool)}")
            val isLast = idx == actions.lastIndex
            val res = execute(
                name = tool,
                argumentsJSON = stepArgs.toString(),
                includeVisionScreenshots = isLast && withShot,
                onStatusUpdate = onStatusUpdate
            )
            log.append("Step ${idx + 1} ($tool): ${if (res.isError) "FAILED" else "OK"}\n")
            if (res.isError) {
                return res.copy(output = "${log}STOPPED at step ${idx + 1}.\n\n${res.output}")
            }
            if (isLast) {
                return res.copy(output = "${log}\n${res.output}")
            }
        }
        return captureAndFormatScreen(controller, withScreenshot = withShot)
    }

    private suspend fun resolveElementIndex(
        controller: DeviceController,
        args: JsonObject,
        timeoutMs: Long = 4000L
    ): Pair<Int?, String?> {
        val targetLabel = args["target"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val targetId = args["target_id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        val targetClass = args["target_class"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        if (targetLabel != null || targetId != null) {
            val found = waitForTargetSelector(controller, targetLabel, targetId, targetClass, timeoutMs)
            if (found != null) return Pair(found, null)
            val desc = buildString {
                if (targetLabel != null) append("label \"$targetLabel\"")
                if (targetLabel != null && targetId != null) append(" / ")
                if (targetId != null) append("id \"$targetId\"")
            }
            return Pair(null, "Could not find element with $desc on the current screen.")
        }
        return Pair(args["index"]?.jsonPrimitive?.intOrNull, null)
    }

    private suspend fun waitForTargetSelector(
        controller: DeviceController,
        targetLabel: String?,
        targetId: String?,
        targetClass: String?,
        timeoutMs: Long = 4000L
    ): Int? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val snap = controller.snapshot()
            val compressed = TreeCompressor.compress(snap)
            lastScreen = compressed
            val match = findElementIndexBySelector(compressed, targetLabel, targetId, targetClass)
            if (match != null) return match
            if (System.currentTimeMillis() >= deadline) return null
            delay(150)
        }
    }

    private suspend fun executeLoginHandoff(
        controller: DeviceController,
        reason: String,
        withShot: Boolean,
        explicitUrl: String? = null
    ): PhoneUseToolResult {
        val overlay = NovoBotAccessibilityService.instance?.overlay
        val pkg = lastScreen?.packageName
        if (!pkg.isNullOrBlank()) {
            loginHandledPackages.add(pkg)
        }
        val authUrls = resolveLoginAuthUrls(reason, explicitUrl, lastObservedAuthUrls)
        if (overlay == null) {
            val linkSuffix = if (authUrls.isNotEmpty()) "\nAuthentication link(s):\n${authUrls.joinToString("\n")}" else ""
            return PhoneUseToolResult(
                output = "Login required: $reason.$linkSuffix Please complete login manually, then tell me to continue.",
                isError = false
            )
        }

        val resumedDeferred = CompletableDeferred<Boolean>()
        val svc = NovoBotAccessibilityService.instance
        svc?.setOnDisconnectedListener {
            resumedDeferred.complete(false)
        }
        overlay.showLoginHandoffPrompt(
            message = reason,
            actionUrls = authUrls,
            onResume = { resumedDeferred.complete(true) },
            onStop = {
                overlay.onStopRequested?.invoke()
                resumedDeferred.complete(false)
            }
        )
        val shouldResume = try {
            resumedDeferred.await()
        } finally {
            svc?.setOnDisconnectedListener(null)
            overlay.hideLoginHandoffPrompt()
        }
        if (!shouldResume) {
            return PhoneUseToolResult("Automation stopped by user during login.", isError = true)
        }
        if (authUrls.isNotEmpty()) {
            lastObservedAuthUrls.clear()
        }
        delay(300)
        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot, checkLogin = false)
        return fresh.copy(
            output = "User completed login and tapped Resume. Continue executing the remaining steps on the fresh screen below.\n\n${fresh.output}"
        )
    }

    private suspend fun executeManualFocusHandoff(
        controller: DeviceController,
        targetDescription: String,
        withShot: Boolean,
        reasonPrefix: String? = null
    ): PhoneUseToolResult {
        val baselineScreen = lastScreen
        val baselinePkg = baselineScreen?.packageName
        val baselineLabels = normalizedLabelSet(baselineScreen)
        val retryPoint = lastAttemptedPoint
        val retrySelector = lastAttemptedSelectorArgs
        val retryNode = lastAttemptedNode
        val retryLong = lastAttemptedLong
        val overlay = NovoBotAccessibilityService.instance?.overlay

        // Retry up to 3 times automatically before interrupting the user with the manual focus dialog.
        for (attempt in 1..MANUAL_FOCUS_RETRY_LIMIT) {
            overlay?.updateStatus("Retrying $targetDescription ($attempt/$MANUAL_FOCUS_RETRY_LIMIT)...")
            delay(400L * attempt)

            val liveSnap = controller.snapshot()
            val now = TreeCompressor.compress(liveSnap)
            lastScreen = now
            if (baselineScreen != null && !isSameScreenState(baselinePkg, baselineLabels, now.packageName, normalizedLabelSet(now))) {
                resetTapAttemptState()
                val fresh = captureAndFormatScreen(controller, withScreenshot = withShot, checkLogin = false)
                return fresh.copy(
                    output = "[Auto-retry $attempt/$MANUAL_FOCUS_RETRY_LIMIT: screen updated automatically for $targetDescription.]\n\n${fresh.output}"
                )
            }

            val selectorIdx = retrySelector?.let { sel ->
                findElementIndexBySelector(
                    now,
                    sel["target"]?.jsonPrimitive?.contentOrNull,
                    sel["target_id"]?.jsonPrimitive?.contentOrNull,
                    sel["target_class"]?.jsonPrimitive?.contentOrNull
                )
            }
            val liveNode = selectorIdx?.let { now.elements[it] } ?: retryNode
            val point = selectorIdx?.let { now.tapPoint(it) } ?: retryPoint

            val dispatched = when {
                attempt == 1 && liveNode != null -> {
                    val clicked = runCatching { controller.click(liveNode, long = retryLong) }.getOrDefault(false)
                    if (clicked) {
                        true
                    } else if (point != null) {
                        if (retryLong) controller.longPress(point.first, point.second) else controller.tap(point.first, point.second)
                    } else false
                }
                point != null -> {
                    if (retryLong) controller.longPress(point.first, point.second) else controller.tap(point.first, point.second)
                }
                liveNode != null -> runCatching { controller.click(liveNode, long = retryLong) }.getOrDefault(false)
                else -> false
            }

            if (dispatched) {
                controller.settleAfterAction(now.text, SettleKind.ACTION)
                val after = TreeCompressor.compress(controller.snapshot())
                lastScreen = after
                if (baselineScreen != null && !isSameScreenState(baselinePkg, baselineLabels, after.packageName, normalizedLabelSet(after))) {
                    resetTapAttemptState()
                    val fresh = captureAndFormatScreen(controller, withScreenshot = withShot, checkLogin = false)
                    return fresh.copy(
                        output = "[Auto-retry $attempt/$MANUAL_FOCUS_RETRY_LIMIT succeeded for $targetDescription.]\n\n${fresh.output}"
                    )
                }
            }
        }

        resetTapAttemptState()
        if (!ManualFocusConfig.enabled) {
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot, checkLogin = false)
            return fresh.copy(
                output = "OK (no visible change) after $MANUAL_FOCUS_RETRY_LIMIT automatic retries on $targetDescription. Manual focus dialog is disabled—do NOT repeat the same tap; switch approaches (scroll, search bar, menu, deep link, or a different element).\n\n${fresh.output}",
                isError = false
            )
        }
        val promptMessage = "Could not activate $targetDescription automatically after $MANUAL_FOCUS_RETRY_LIMIT retries. Please tap or focus $targetDescription manually, then tap Resume."
        if (overlay == null) {
            return PhoneUseToolResult(
                output = "${reasonPrefix?.let { "$it " }.orEmpty()}$promptMessage",
                isError = true
            )
        }

        // Wait up to MANUAL_FOCUS_AUTO_RESUME_SECONDS; auto-resume cleanly if there is no user response.
        val outcomeDeferred = CompletableDeferred<String>()
        val svc = NovoBotAccessibilityService.instance
        svc?.setOnDisconnectedListener {
            outcomeDeferred.complete("stopped")
        }
        overlay.showLoginHandoffPrompt(
            title = "Manual Focus Needed — Automation Paused",
            message = promptMessage,
            autoResumeAfterSeconds = MANUAL_FOCUS_AUTO_RESUME_SECONDS,
            onAutoResume = { outcomeDeferred.complete("auto_resumed") },
            onResume = { outcomeDeferred.complete("user_resumed") },
            onStop = {
                overlay.onStopRequested?.invoke()
                outcomeDeferred.complete("stopped")
            }
        )
        val outcome = try {
            kotlinx.coroutines.withTimeoutOrNull((MANUAL_FOCUS_AUTO_RESUME_SECONDS + 2) * 1000L) {
                outcomeDeferred.await()
            } ?: "auto_resumed"
        } finally {
            svc?.setOnDisconnectedListener(null)
            overlay.hideLoginHandoffPrompt()
        }
        if (outcome == "stopped") {
            return PhoneUseToolResult("Automation stopped by user while waiting for manual focus on $targetDescription.", isError = true)
        }
        delay(300)
        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot, checkLogin = false)
        val note = if (outcome == "auto_resumed") {
            "No response from user after ${MANUAL_FOCUS_AUTO_RESUME_SECONDS}s (following $MANUAL_FOCUS_RETRY_LIMIT automatic retries). Auto-resumed automation—re-check the fresh screen below and continue with an alternative approach (e.g. scroll, search, or another element)."
        } else {
            "User manually tapped/focused $targetDescription and tapped Resume. Continue executing the remaining steps on the fresh screen below."
        }
        return fresh.copy(
            output = "$note\n\n${fresh.output}"
        )
    }

    private suspend fun captureAndFormatScreen(
        controller: DeviceController,
        withScreenshot: Boolean,
        checkLogin: Boolean = true
    ): PhoneUseToolResult {
        val snap = controller.snapshot()
        val compressed = TreeCompressor.compress(snap)
        lastScreen = compressed

        // Automatically pause and ask the user to log in if a login/password screen is detected.
        val pkg = compressed.packageName
        if (checkLogin && !pkg.isNullOrBlank() && pkg != appContext.packageName && pkg !in loginHandledPackages) {
            val loginReason = detectLoginRequired(compressed)
            if (loginReason != null) {
                return executeLoginHandoff(controller, loginReason, withScreenshot)
            }
        }

        var shotBase64: String? = null
        if (withScreenshot && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val marks = compressed.elements.entries
                .filter { (_, node) -> node.isActionable }
                .take(MAX_MARKS)
                .map { (i, node) -> ScreenMark(i, (node.uncovered ?: node.bounds)) }
            val bytes = runCatching { controller.markedScreenshot(marks) }.getOrNull()
            if (bytes != null) {
                shotBase64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            }
        }

        val revisitNote = journal.record(compressed)
        val output = buildString {
            append(compressed.text)
            if (revisitNote != null) {
                append("\n").append(revisitNote)
            }
            if (shotBase64 != null) {
                append("\n[Set-of-Mark annotated screenshot attached]")
            }
        }
        return PhoneUseToolResult(output = output, isError = false, screenshotBase64 = shotBase64)
    }

    private fun collectDeviceInfo(): String {
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val network = when {
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> "Wi-Fi"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> "Cellular"
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> "Ethernet"
            else -> "Offline"
        }

        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val ringer = when (am?.ringerMode) {
            AudioManager.RINGER_MODE_SILENT -> "Silent"
            AudioManager.RINGER_MODE_VIBRATE -> "Vibrate"
            else -> "Normal"
        }

        val dm = appContext.resources.displayMetrics
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())

        return buildString {
            appendLine("Time: $now")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})")
            appendLine("Screen: ${dm.widthPixels}x${dm.heightPixels} (density ${dm.density})")
            appendLine("Battery: ${if (batteryPct >= 0) "$batteryPct%" else "unknown"} (${if (charging) "charging" else "on battery"})")
            appendLine("Network: $network")
            appendLine("Ringer: $ringer")
            append("Accessibility Service: ${if (NovoBotAccessibilityService.connected.value) "Connected" else "Disconnected"}")
        }
    }

    private fun parseArgs(argumentsJSON: String): JsonObject = try {
        json.parseToJsonElement(argumentsJSON).jsonObject
    } catch (_: Exception) {
        buildJsonObject { }
    }

    companion object {
        private const val MAX_MARKS = 120
        private const val NO_CHANGE_STREAK_LIMIT = 2
        internal const val MANUAL_FOCUS_RETRY_LIMIT = 3
        internal const val MANUAL_FOCUS_AUTO_RESUME_SECONDS = 15
        private val VALID_SCROLL_DIRECTIONS = setOf("down", "up", "right", "left")

        internal fun resolveLoginAuthUrls(
            reason: String,
            explicitUrl: String?,
            observedAuthUrls: List<String>
        ): List<String> {
            val linkUtils = com.novogence.novobot.ui.components.LinkUtils
            val validObserved = observedAuthUrls
                .map { linkUtils.normalizeJsonUrl(it.trim()) }
                .filter { linkUtils.isAllowedHttpUrl(it) && !linkUtils.isDocumentationUrl(it) }
            val inlineUrls = linkUtils.extractHttpUrls(reason)
                .filter { linkUtils.isOAuthOrAuthUrl(it) }
            val explicit = explicitUrl?.trim()
                ?.let { linkUtils.normalizeJsonUrl(it) }
                ?.takeIf { linkUtils.isAllowedHttpUrl(it) && linkUtils.isOAuthOrAuthUrl(it) }
            // Prefer verbatim MCP/tool output URLs over model-supplied URLs to avoid hallucinated
            // or truncated links (such as developers.google.com documentation URLs returning 404).
            return (validObserved + listOfNotNull(explicit) + inlineUrls)
                .distinct()
                .sortedByDescending {
                    val low = it.lowercase()
                    when {
                        low.contains("client_id=") || low.contains("oauth2") -> 3
                        linkUtils.isOAuthOrAuthUrl(it) -> 2
                        else -> 1
                    }
                }
                .take(2)
        }

        internal fun resolveScrollCollectDirection(raw: String?): String {
            val cleaned = raw?.trim()?.lowercase()
            return if (cleaned != null && cleaned in VALID_SCROLL_DIRECTIONS) cleaned else "down"
        }

        private val SELECTOR_TOOLS = setOf("tap", "click_node", "long_press", "type_text", "scroll")

        internal fun hasStableSelector(args: JsonObject): Boolean {
            val hasLabel = !args["target"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
            val hasId = !args["target_id"]?.jsonPrimitive?.contentOrNull.isNullOrBlank()
            return hasLabel || hasId
        }

        /**
         * Replaces ephemeral screen element indices with stable selectors (label, resource id,
         * and widget class) so saved automations replay reliably across sessions.
         */
        internal fun captureReplayArguments(
            toolName: String,
            args: JsonObject,
            screen: CompressedScreen?
        ): String? {
            if (screen == null) return null
            if (toolName in SELECTOR_TOOLS) {
                val enriched = enrichSingleActionArgs(args, screen) ?: return null
                return enriched.toString()
            }
            if (toolName == "batch") {
                val actions = args["actions"] as? JsonArray ?: return null
                var changed = false
                val newActions = kotlinx.serialization.json.buildJsonArray {
                    for (el in actions) {
                        val stepObj = el as? JsonObject
                        if (stepObj == null) {
                            add(el)
                            continue
                        }
                        val subTool = stepObj["tool"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val subArgs = stepObj["args"] as? JsonObject
                        val enrichedSub = if (subTool in SELECTOR_TOOLS && subArgs != null && !hasStableSelector(subArgs)) {
                            enrichSingleActionArgs(subArgs, screen)
                        } else null
                        if (enrichedSub != null) {
                            changed = true
                            add(buildJsonObject {
                                stepObj.forEach { (k, v) ->
                                    if (k == "args") put(k, enrichedSub) else put(k, v)
                                }
                            })
                        } else {
                            add(stepObj)
                        }
                    }
                }
                if (!changed) return null
                return buildJsonObject {
                    args.forEach { (k, v) ->
                        if (k == "actions") put(k, newActions) else put(k, v)
                    }
                }.toString()
            }
            return null
        }

        private fun enrichSingleActionArgs(args: JsonObject, screen: CompressedScreen): JsonObject? {
            if (hasStableSelector(args)) return null
            val idx = args["index"]?.jsonPrimitive?.intOrNull ?: return null
            val label = screen.fullLabels[idx]?.trim()?.takeIf { it.isNotEmpty() }
            val node = screen.elements[idx]
            val viewId = node?.viewId?.trim()?.takeIf { it.isNotEmpty() }
            val simpleClass = node?.className?.substringAfterLast('.')?.trim()?.takeIf { it.isNotEmpty() }
            if (label == null && viewId == null) return null
            return buildJsonObject {
                args.forEach { (k, v) ->
                    if (k != "index") put(k, v)
                }
                if (label != null) put("target", JsonPrimitive(label))
                if (viewId != null) put("target_id", JsonPrimitive(viewId))
                if (simpleClass != null) put("target_class", JsonPrimitive(simpleClass))
            }
        }

        internal fun findElementIndexBySelector(
            screen: CompressedScreen,
            targetLabel: String?,
            targetId: String?,
            targetClass: String?
        ): Int? {
            val cleanLabel = targetLabel?.trim()?.takeIf { it.isNotEmpty() }
            val cleanId = targetId?.trim()?.takeIf { it.isNotEmpty() }
            val cleanClass = targetClass?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanLabel == null && cleanId == null) return null

            var bestIdx: Int? = null
            var bestScore = 0
            var bestLabelLen = Int.MAX_VALUE

            for ((idx, node) in screen.elements) {
                val nodeLabel = screen.fullLabels[idx]?.trim().orEmpty()
                val nodeId = node.viewId?.trim().orEmpty()
                val nodeClass = node.className?.substringAfterLast('.')?.trim().orEmpty()

                val idMatch = cleanId != null && nodeId.equals(cleanId, ignoreCase = true)
                val exactLabel = cleanLabel != null && nodeLabel.equals(cleanLabel, ignoreCase = true)
                val partialLabel = cleanLabel != null && !exactLabel && nodeLabel.contains(cleanLabel, ignoreCase = true)
                val classMatch = cleanClass != null && nodeClass.equals(cleanClass, ignoreCase = true)

                val score = when {
                    idMatch && exactLabel -> 100
                    exactLabel && classMatch -> 90
                    exactLabel -> 80
                    idMatch -> 70
                    partialLabel && classMatch -> 50
                    partialLabel -> 40
                    else -> 0
                }
                if (score > 0 && (score > bestScore || (score == bestScore && nodeLabel.length < bestLabelLen))) {
                    bestScore = score
                    bestIdx = idx
                    bestLabelLen = nodeLabel.length
                }
            }
            return bestIdx
        }

        val TOOL_NAMES: Set<String> = setOf(
            "get_screen", "tap", "click_node", "long_press", "type_text", "scroll",
            "scroll_and_collect", "record_items", "find_sort_filter", "open_overflow",
            "swipe", "pinch", "rotate", "two_finger_swipe", "press_key", "open_app",
            "open_uri", "list_apps", "screenshot", "wait", "batch",
            "request_user_login", "device_info"
        )

        private val LOGIN_PHRASES = listOf(
            "sign in", "log in", "login", "enter your password", "forgot password",
            "continue with google", "continue with apple", "two-factor", "verification code",
            "2-step verification", "enter passcode"
        )

        internal fun detectLoginRequired(screen: CompressedScreen): String? {
            val hasPasswordField = screen.elements.values.any { it.password && it.editable }
            if (hasPasswordField) {
                return "Password entry detected. Please complete login in the app, then tap Resume."
            }
            val labels = screen.fullLabels.values.map { it.lowercase() }
            val hasEditable = screen.elements.values.any { it.editable }
            val hasLoginPhrase = labels.any { label -> LOGIN_PHRASES.any { phrase -> label.contains(phrase) } }
            val hasSignInButton = screen.elements.entries.any { (idx, node) ->
                val lbl = screen.fullLabels[idx].orEmpty().lowercase()
                node.clickable && (lbl == "sign in" || lbl == "log in" || lbl == "login" || lbl.contains("continue with google"))
            }
            if (hasLoginPhrase && (hasEditable || hasSignInButton)) {
                return "App login appears required. Please sign in, then tap Resume."
            }
            return null
        }

        private fun prop(type: String, description: String): JsonObject = buildJsonObject {
            put("type", type)
            put("description", description)
        }

        private fun enumProp(description: String, values: List<String>): JsonObject = buildJsonObject {
            put("type", "string")
            put("description", description)
            putJsonArray("enum") { values.forEach { add(JsonPrimitive(it)) } }
        }

        private fun schema(
            required: List<String> = emptyList(),
            props: Map<String, JsonElement> = emptyMap()
        ): JsonObject = buildJsonObject {
            put("type", "object")
            putJsonObject("properties") {
                props.forEach { (k, v) -> put(k, v) }
            }
            if (required.isNotEmpty()) {
                putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
            }
        }

        private val riskProps: Map<String, JsonElement> = mapOf(
            "risk" to enumProp(
                "Declare risk category if this action spends money, changes security/passwords, deletes data, or sends a message.",
                listOf("MONEY", "SECURITY", "DELETE", "SEND", "CHANGE")
            ),
            "effect" to prop("string", "Short plain-English summary of the risky effect if risk is set.")
        )

        val toolSchemas: List<OpenAIToolSchema> = listOf(
            OpenAIToolSchema(
                name = "get_screen",
                description = "Inspect the current Android screen element tree and optionally capture a Set-of-Mark screenshot.",
                parameters = schema(props = mapOf("screenshot" to prop("boolean", "Also capture an annotated screenshot.")))
            ),
            OpenAIToolSchema(
                name = "tap",
                description = "Tap an element by [index] from the latest screen tree, by normalized screenshot coordinates (nx, ny in 0..1000 — preferred for visual targeting), or by pixel coordinates (x, y).",
                parameters = schema(
                    props = mapOf(
                        "index" to prop("integer", "Element number shown as [n] on the screen."),
                        "nx" to prop("number", "Normalized horizontal coordinate from 0 (left edge) to 1000 (right edge). Preferred when tapping visually from a screenshot."),
                        "ny" to prop("number", "Normalized vertical coordinate from 0 (top edge) to 1000 (bottom edge). Preferred when tapping visually from a screenshot."),
                        "x" to prop("integer", "X pixel coordinate (real full-screen pixels)."),
                        "y" to prop("integer", "Y pixel coordinate (real full-screen pixels).")
                    ) + riskProps
                )
            ),
            OpenAIToolSchema(
                name = "long_press",
                description = "Long-press an element by [index], by normalized screenshot coordinates (nx, ny in 0..1000), or by pixel coordinates (x, y).",
                parameters = schema(
                    props = mapOf(
                        "index" to prop("integer", "Element number shown as [n]."),
                        "nx" to prop("number", "Normalized horizontal coordinate from 0 (left edge) to 1000 (right edge)."),
                        "ny" to prop("number", "Normalized vertical coordinate from 0 (top edge) to 1000 (bottom edge)."),
                        "x" to prop("integer", "X pixel coordinate (real full-screen pixels)."),
                        "y" to prop("integer", "Y pixel coordinate (real full-screen pixels).")
                    ) + riskProps
                )
            ),
            OpenAIToolSchema(
                name = "type_text",
                description = "Enter text into an editable element by [index]. Set submit=true to press Enter/Search afterwards.",
                parameters = schema(
                    required = listOf("index", "text"),
                    props = mapOf(
                        "index" to prop("integer", "Editable element index [n]."),
                        "text" to prop("string", "Text to enter."),
                        "submit" to prop("boolean", "Press Enter/Search after typing.")
                    ) + riskProps
                )
            ),
            OpenAIToolSchema(
                name = "scroll",
                description = "Scroll a scrollable container by [index], or auto-detect the primary scroll container if index is omitted. Uses semantic scroll actions first with bounded gesture fallback.",
                parameters = schema(
                    required = listOf("direction"),
                    props = mapOf(
                        "index" to prop("integer", "Optional scrollable element index."),
                        "direction" to enumProp(
                            "Viewport direction to reveal (NOT finger swipe direction): 'down' reveals content BELOW (finger swipes up), 'up' reveals content ABOVE (finger swipes down), 'right' reveals content to the RIGHT, 'left' reveals content to the LEFT.",
                            listOf("down", "up", "left", "right")
                        )
                    )
                )
            ),
            OpenAIToolSchema(
                name = "scroll_and_collect",
                description = "Deterministically scroll the primary list/container (RecyclerView, ScrollView, WebView) until the fingerprint stabilizes, an end-of-list footer appears, or find_text is matched. Deduplicates items inside TaskMemory and returns a compact ledger summary plus the current viewport.",
                parameters = schema(
                    props = mapOf(
                        "direction" to enumProp(
                            "Viewport direction to reveal (default 'down' = move down to see items BELOW, NOT finger swipe direction). To collect a full list from top to bottom, omit this or use 'down'. Only pass 'up' to move back toward the top.",
                            listOf("down", "up", "right", "left")
                        ),
                        "index" to prop("integer", "Optional explicit scrollable container index."),
                        "max_scrolls" to prop("integer", "Max scrolls to perform (default 15, max 30)."),
                        "find_text" to prop("string", "Optional substring to stop early once found."),
                        "reset_ledger" to prop("boolean", "Clear previously collected items in TaskMemory before starting.")
                    )
                )
            ),
            OpenAIToolSchema(
                name = "record_items",
                description = "Save structured extracted items into the app-side TaskMemory ledger with automatic canonicalization and deduplication across screens (use for multi-screen lists, prices, or comparisons).",
                parameters = schema(
                    required = listOf("items"),
                    props = mapOf(
                        "source_screen" to prop("string", "Optional source app/screen name."),
                        "items" to buildJsonObject {
                            put("type", "array")
                            put("description", "Extracted item objects to merge into the ledger.")
                            putJsonObject("items") {
                                put("type", "object")
                                putJsonObject("properties") {
                                    put("title", prop("string", "Item title/name."))
                                    put("price", prop("string", "Optional price text."))
                                    put("subtitle", prop("string", "Optional rating/details/metadata."))
                                    put("sponsored", prop("boolean", "True if tagged Sponsored/Ad."))
                                }
                                putJsonArray("required") { add(JsonPrimitive("title")) }
                            }
                        }
                    )
                )
            ),
            OpenAIToolSchema(
                name = "find_sort_filter",
                description = "Deterministically locate (and optionally open) Sort or Filter controls: checks transition cache, ranks tree nodes (text/desc/tooltip/viewId), horizontally scrolls top chip bars, checks overflow menus, checks Filter sheets, and crops only the top header if icon-only.",
                parameters = schema(
                    props = mapOf(
                        "goal" to prop("string", "Control goal: 'sort' or 'filter' (default 'sort')."),
                        "open" to prop("boolean", "Tap/open the discovered control automatically (default true).")
                    )
                )
            ),
            OpenAIToolSchema(
                name = "open_overflow",
                description = "Deterministically locate and open the toolbar overflow menu (More options, three-dots, or top-right icon button).",
                parameters = schema()
            ),
            OpenAIToolSchema(
                name = "swipe",
                description = "Swipe from (x1, y1) to (x2, y2). Prefer scroll for lists.",
                parameters = schema(
                    required = listOf("x1", "y1", "x2", "y2"),
                    props = mapOf(
                        "x1" to prop("integer", "Start X."),
                        "y1" to prop("integer", "Start Y."),
                        "x2" to prop("integer", "End X."),
                        "y2" to prop("integer", "End Y."),
                        "duration_ms" to prop("integer", "Duration in milliseconds (default 300).")
                    ) + riskProps
                )
            ),
            OpenAIToolSchema(
                name = "pinch",
                description = "Two-finger pinch zoom in or out centered at (x, y).",
                parameters = schema(
                    required = listOf("x", "y", "zoom"),
                    props = mapOf(
                        "x" to prop("integer", "Center X."),
                        "y" to prop("integer", "Center Y."),
                        "zoom" to enumProp("Zoom direction.", listOf("in", "out"))
                    )
                )
            ),
            OpenAIToolSchema(
                name = "rotate",
                description = "Two-finger rotation gesture around (x, y).",
                parameters = schema(
                    required = listOf("x", "y", "direction", "degrees"),
                    props = mapOf(
                        "x" to prop("integer", "Pivot X."),
                        "y" to prop("integer", "Pivot Y."),
                        "direction" to enumProp("Rotation direction.", listOf("clockwise", "counterclockwise")),
                        "degrees" to prop("integer", "Degrees from 1 to 180."),
                        "spread_px" to prop("integer", "Optional finger spacing in pixels.")
                    ) + riskProps
                )
            ),
            OpenAIToolSchema(
                name = "two_finger_swipe",
                description = "Move two fingers side-by-side from (x1, y1) to (x2, y2) to pan or tilt.",
                parameters = schema(
                    required = listOf("x1", "y1", "x2", "y2"),
                    props = mapOf(
                        "x1" to prop("integer", "Start midpoint X."),
                        "y1" to prop("integer", "Start midpoint Y."),
                        "x2" to prop("integer", "End midpoint X."),
                        "y2" to prop("integer", "End midpoint Y."),
                        "duration_ms" to prop("integer", "Duration in milliseconds (default 300).")
                    ) + riskProps
                )
            ),
            OpenAIToolSchema(
                name = "press_key",
                description = "Press an Android system navigation or panel key.",
                parameters = schema(
                    required = listOf("key"),
                    props = mapOf(
                        "key" to enumProp("System key.", listOf("back", "home", "recents", "notifications", "quick_settings"))
                    )
                )
            ),
            OpenAIToolSchema(
                name = "open_app",
                description = "Launch an installed Android app by package name or app display name.",
                parameters = schema(
                    props = mapOf(
                        "package" to prop("string", "Exact Android package name."),
                        "name" to prop("string", "App display name or partial match."),
                        "fresh" to prop("boolean", "Clear task stack and start app fresh.")
                    )
                )
            ),
            OpenAIToolSchema(
                name = "open_uri",
                description = "Open a URI (https:, tel:, geo:, intent:) or Android Settings action (e.g. android.settings.WIFI_SETTINGS).",
                parameters = schema(
                    required = listOf("uri"),
                    props = mapOf("uri" to prop("string", "URI or android.settings.* action."))
                )
            ),
            OpenAIToolSchema(
                name = "list_apps",
                description = "List installed launcher apps, optionally filtered by query.",
                parameters = schema(props = mapOf("query" to prop("string", "Optional case-insensitive filter.")))
            ),
            OpenAIToolSchema(
                name = "screenshot",
                description = "Capture a fresh Set-of-Mark annotated screenshot along with the current screen element tree.",
                parameters = schema()
            ),
            OpenAIToolSchema(
                name = "wait",
                description = "Wait for up to 5000 ms before inspecting the screen again.",
                parameters = schema(
                    required = listOf("ms"),
                    props = mapOf("ms" to prop("integer", "Milliseconds to wait (100 to 5000)."))
                )
            ),
            OpenAIToolSchema(
                name = "batch",
                description = "Execute multiple phone-use steps sequentially in one call. Steps can use args.index or args.target (visible label to wait for up to 3s).",
                parameters = schema(
                    required = listOf("actions"),
                    props = mapOf(
                        "actions" to buildJsonObject {
                            put("type", "array")
                            put("description", "Ordered list of {tool, args} steps.")
                            putJsonObject("items") {
                                put("type", "object")
                                putJsonObject("properties") {
                                    putJsonObject("tool") { put("type", "string") }
                                    putJsonObject("args") { put("type", "object") }
                                }
                                putJsonArray("required") {
                                    add(JsonPrimitive("tool"))
                                    add(JsonPrimitive("args"))
                                }
                            }
                        }
                    )
                )
            ),
            OpenAIToolSchema(
                name = "request_user_login",
                description = "Pause automation and ask the user to complete login, OAuth authorization, password entry, 2FA, biometric auth, or CAPTCHA. Resumes automatically with a fresh screen after the user taps Resume. If an MCP server or previous tool output explicitly returned an OAuth/authentication URL verbatim, pass that exact URL in 'url'. NEVER invent, guess, truncate, or pass documentation links (like developers.google.com).",
                parameters = schema(
                    props = mapOf(
                        "reason" to prop("string", "Short instruction telling the user what to complete before tapping Resume. Include the exact verbatim OAuth URL only if a tool returned one."),
                        "url" to prop("string", "Optional exact verbatim OAuth/authentication HTTP(S) URL returned by a tool (never invent or pass docs URLs).")
                    )
                )
            ),
            OpenAIToolSchema(
                name = "device_info",
                description = "Read current local device info: time, model, screen size, battery, network type, ringer mode, and Accessibility status.",
                parameters = schema()
            )
        )
    }
}
