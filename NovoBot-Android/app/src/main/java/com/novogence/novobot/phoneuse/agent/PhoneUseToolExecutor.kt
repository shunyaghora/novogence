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
import com.novogence.novobot.phoneuse.screen.CompressedScreen
import com.novogence.novobot.phoneuse.screen.TreeCompressor
import com.novogence.novobot.phoneuse.screen.UiNode
import com.novogence.novobot.phoneuse.service.DeviceController
import com.novogence.novobot.phoneuse.service.GlobalAction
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
 * Executes all automated Android phone-use tools adapted from OpenPhoneUse:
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

    @Volatile
    private var lastScreen: CompressedScreen? = null

    private val loginHandledPackages = mutableSetOf<String>()

    // Tracks tap alternatives attempted without a meaningful screen change (ignores blinking
    // cursors / minor text churn so the LLM can never loop between index and coordinate taps).
    private var lastTapPackage: String? = null
    private var lastTapLabelSet: Set<String> = emptySet()
    private var triedIndexTapOnScreen = false
    private var triedCoordTapOnScreen = false
    private var lastAttemptedTargetDesc: String? = null
    private var consecutiveTapNoOps = 0

    fun resetSession() {
        lastScreen = null
        loginHandledPackages.clear()
        resetTapAttemptState()
        journal.reset()
    }

    private fun resetTapAttemptState() {
        lastTapPackage = null
        lastTapLabelSet = emptySet()
        triedIndexTapOnScreen = false
        triedCoordTapOnScreen = false
        lastAttemptedTargetDesc = null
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
        "tap" -> "Tap Element"
        "long_press" -> "Long Press"
        "type_text" -> "Type Text"
        "scroll" -> "Scroll Screen"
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

        val controller = controllerProvider()
            ?: return PhoneUseToolResult(
                output = ServiceUnavailableException().message ?: "Accessibility service is not enabled.",
                isError = true
            )

        // Respect pause state from the floating HUD overlay
        val overlay = NovoBotAccessibilityService.instance?.overlay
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
                "tap" -> executeTap(controller, args, long = false, includeVisionScreenshots)
                "long_press" -> executeTap(controller, args, long = true, includeVisionScreenshots)
                "type_text" -> executeTypeText(controller, args, includeVisionScreenshots)
                "scroll" -> executeScroll(controller, args, includeVisionScreenshots)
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
                    executeLoginHandoff(controller, reason, includeVisionScreenshots)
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
     * Exact port of OpenPhoneUse's sameElement(index, seen, now):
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

        // Always read the LIVE screen right before acting (OpenPhoneUse liveScreen() pattern).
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
                // Match OpenPhoneUse StaleTarget(now): return the fresh live screen instead of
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
            val (tx, ty) = currentLive.tapPoint(liveIdx)
            attemptedPoint = tx to ty

            if (!triedIndexTapOnScreen) {
                // OpenPhoneUse pattern: click element via accessibility first; if it returns true,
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

        // OpenPhoneUse settle + one extra look before firing the fallback real touch once.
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
        val afterPkg = lastScreen?.packageName
        val afterLabels = normalizedLabelSet(lastScreen)
        if (!isSameScreenState(baselinePkg, baselineLabels, afterPkg, afterLabels)) {
            resetTapAttemptState()
            val pt = attemptedPoint
            return if (usedAutoCoordFallback && pt != null) {
                fresh.copy(
                    output = "[Auto-fallback: element-tree $toolName had no effect, so NovoBot touched (${pt.first}, ${pt.second}) once and succeeded.]\n\n${fresh.output}"
                )
            } else {
                fresh
            }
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
                output = "OK (no visible change). Try element index once if listed; if that also fails, pause and ask the user to tap $targetDesc manually.\n\n${fresh.output}"
            )
        } else {
            fresh.copy(output = "OK (no visible change)\n\n${fresh.output}")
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

    private suspend fun executeScroll(
        controller: DeviceController,
        args: JsonObject,
        withShot: Boolean
    ): PhoneUseToolResult {
        val direction = args["direction"]?.jsonPrimitive?.contentOrNull?.lowercase()
            ?: return PhoneUseToolResult("Missing required 'direction' (up, down, left, right).", isError = true)
        val (resolvedIdx, _) = if (hasStableSelector(args) || args["index"]?.jsonPrimitive?.intOrNull != null) {
            resolveElementIndex(controller, args, timeoutMs = 1500L)
        } else {
            Pair(null, null)
        }
        val node = resolvedIdx?.let { lastScreen?.elements?.get(it) }
        val baseline = lastScreen?.text

        val ok = controller.scroll(node, direction)
        if (!ok) {
            val fresh = captureAndFormatScreen(controller, withScreenshot = withShot)
            return fresh.copy(
                output = "Scroll $direction failed. Review the current screen below.\n\n${fresh.output}",
                isError = true
            )
        }
        controller.settleAfterAction(baseline, SettleKind.ACTION)
        return captureAndFormatScreen(controller, withScreenshot = withShot)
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
        return captureAndFormatScreen(controller, withScreenshot = withShot)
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
        withShot: Boolean
    ): PhoneUseToolResult {
        val overlay = NovoBotAccessibilityService.instance?.overlay
        val pkg = lastScreen?.packageName
        if (!pkg.isNullOrBlank()) {
            loginHandledPackages.add(pkg)
        }
        if (overlay == null) {
            return PhoneUseToolResult(
                output = "Login required: $reason. Please complete login in the app manually, then tell me to continue.",
                isError = false
            )
        }

        val resumedDeferred = CompletableDeferred<Boolean>()
        overlay.showLoginHandoffPrompt(
            message = reason,
            onResume = { resumedDeferred.complete(true) },
            onStop = {
                overlay.onStopRequested?.invoke()
                resumedDeferred.complete(false)
            }
        )
        val shouldResume = try {
            resumedDeferred.await()
        } finally {
            overlay.hideLoginHandoffPrompt()
        }
        if (!shouldResume) {
            return PhoneUseToolResult("Automation stopped by user during login.", isError = true)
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
        resetTapAttemptState()
        val overlay = NovoBotAccessibilityService.instance?.overlay
        val promptMessage = "Could not activate $targetDescription automatically. Please tap or focus $targetDescription manually, then tap Resume."
        if (overlay == null) {
            return PhoneUseToolResult(
                output = "${reasonPrefix?.let { "$it " }.orEmpty()}$promptMessage",
                isError = true
            )
        }

        val resumedDeferred = CompletableDeferred<Boolean>()
        overlay.showLoginHandoffPrompt(
            title = "Manual Focus Needed — Automation Paused",
            message = promptMessage,
            onResume = { resumedDeferred.complete(true) },
            onStop = {
                overlay.onStopRequested?.invoke()
                resumedDeferred.complete(false)
            }
        )
        val shouldResume = try {
            resumedDeferred.await()
        } finally {
            overlay.hideLoginHandoffPrompt()
        }
        if (!shouldResume) {
            return PhoneUseToolResult("Automation stopped by user while waiting for manual focus on $targetDescription.", isError = true)
        }
        delay(300)
        val fresh = captureAndFormatScreen(controller, withScreenshot = withShot, checkLogin = false)
        return fresh.copy(
            output = "User manually tapped/focused $targetDescription and tapped Resume. Continue executing the remaining steps on the fresh screen below.\n\n${fresh.output}"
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

        private val SELECTOR_TOOLS = setOf("tap", "long_press", "type_text", "scroll")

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
            "get_screen", "tap", "long_press", "type_text", "scroll", "swipe",
            "pinch", "rotate", "two_finger_swipe", "press_key", "open_app",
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
                description = "Scroll a scrollable container by [index], or scroll the screen center if index is omitted.",
                parameters = schema(
                    required = listOf("direction"),
                    props = mapOf(
                        "index" to prop("integer", "Optional scrollable element index."),
                        "direction" to enumProp("Scroll direction.", listOf("up", "down", "left", "right"))
                    )
                )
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
                description = "Pause automation and ask the user to complete login, password entry, 2FA, biometric auth, or CAPTCHA in the current app. Resumes automatically with a fresh screen after the user taps Resume.",
                parameters = schema(
                    props = mapOf("reason" to prop("string", "Short instruction telling the user what to complete before tapping Resume."))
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
