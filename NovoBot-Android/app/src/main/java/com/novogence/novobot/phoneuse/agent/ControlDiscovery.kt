package com.novogence.novobot.phoneuse.agent

import com.novogence.novobot.phoneuse.screen.Bounds
import com.novogence.novobot.phoneuse.screen.CompressedScreen
import com.novogence.novobot.phoneuse.screen.UiNode
import java.util.Locale

enum class DiscoveryZone {
    HEADER,
    CHIP_BAR,
    OVERFLOW_MENU,
    FILTER_SHEET,
    BODY
}

enum class DiscoveryStrategy {
    DIRECT_NODE,
    HORIZONTAL_CHIP_BAR,
    OVERFLOW_MENU,
    FILTER_SHEET
}

data class ControlCandidate(
    val index: Int,
    val node: UiNode,
    val label: String,
    val score: Int,
    val reason: String,
    val zone: DiscoveryZone
)

data class CachedControlPath(
    val packageName: String,
    val goal: String,
    val strategy: DiscoveryStrategy,
    val label: String,
    val viewId: String?,
    val className: String?
)

/**
 * Deterministic candidate ranker and transition cache for discovering Sort, Filter,
 * and Overflow controls across inconsistent Android apps before invoking the LLM.
 */
object ControlDiscovery {

    private val PRIMARY_SORT_KEYWORDS = listOf(
        "sort by", "sort", "order by", "arrange"
    )
    private val PRIMARY_FILTER_KEYWORDS = listOf(
        "all filters", "filter by", "filters", "filter", "refine"
    )
    private val SORT_VALUE_KEYWORDS = listOf(
        "relevance", "featured", "price", "low to high", "high to low",
        "newest", "oldest", "rating", "reviews", "best seller", "bestseller",
        "date", "distance", "popular", "top rated", "most recent"
    )
    private val OVERFLOW_KEYWORDS = listOf(
        "more options", "overflow", "more actions", "options", "menu", "more"
    )
    private val OVERFLOW_GLYPHS = setOf("⋮", "⋯", "...", "•••")

    private val DROPDOWN_CLASSES = listOf("Spinner", "AutoCompleteTextView", "ExposedDropdownMenuBox")
    private val CHIP_CLASSES = listOf("Chip", "Tab", "ToggleButton", "CompoundButton")

    private val transitionCache = LinkedHashMap<String, CachedControlPath>()

    fun clearCache() {
        synchronized(transitionCache) { transitionCache.clear() }
    }

    fun cachePath(path: CachedControlPath) {
        val key = "${path.packageName}|${path.goal.lowercase(Locale.ENGLISH)}"
        synchronized(transitionCache) {
            if (transitionCache.size > 100) {
                val oldest = transitionCache.keys.firstOrNull()
                if (oldest != null) transitionCache.remove(oldest)
            }
            transitionCache[key] = path
        }
    }

    fun getCachedPath(packageName: String?, goal: String): CachedControlPath? {
        if (packageName.isNullOrBlank()) return null
        val key = "$packageName|${goal.lowercase(Locale.ENGLISH)}"
        return synchronized(transitionCache) { transitionCache[key] }
    }

    /**
     * Ranks sort/filter control candidates on [screen] using text, contentDescription,
     * tooltipText, hint, viewId, className, and structural header/chip-bar geometry.
     */
    fun rankSortFilterCandidates(
        screen: CompressedScreen,
        goal: String = "sort"
    ): List<ControlCandidate> {
        val wantFilter = goal.contains("filter", ignoreCase = true) || goal.contains("refine", ignoreCase = true)
        val headerCutoff = (screen.displayHeight * 0.25f).toInt()
        val chipBarCutoff = (screen.displayHeight * 0.38f).toInt()
        val candidates = ArrayList<ControlCandidate>()

        for ((idx, node) in screen.elements) {
            if (!node.enabled || node.covered) continue
            if (!node.isActionable && node.tooltipText.isNullOrBlank() && node.contentDescription.isNullOrBlank()) {
                continue
            }
            val label = combinedLabel(node, screen.fullLabels[idx])
            val lowLabel = label.lowercase(Locale.ENGLISH)
            val lowViewId = node.viewId?.lowercase(Locale.ENGLISH).orEmpty()
            val simple = node.className?.substringAfterLast('.').orEmpty()
            val top = (node.uncovered ?: node.bounds).top

            var score = 0
            val reasons = mutableListOf<String>()

            if (wantFilter) {
                if (PRIMARY_FILTER_KEYWORDS.any { lowLabel.contains(it) || lowViewId.contains(it) }) {
                    score += 70; reasons.add("filter keyword")
                }
                if (PRIMARY_SORT_KEYWORDS.any { lowLabel.contains(it) || lowViewId.contains(it) }) {
                    score += 35; reasons.add("sort keyword")
                }
            } else {
                if (PRIMARY_SORT_KEYWORDS.any { lowLabel.contains(it) || lowViewId.contains(it) }) {
                    score += 75; reasons.add("sort keyword")
                }
                if (PRIMARY_FILTER_KEYWORDS.any { lowLabel.contains(it) || lowViewId.contains(it) }) {
                    score += 45; reasons.add("filter keyword")
                }
            }

            if (SORT_VALUE_KEYWORDS.any { lowLabel.contains(it) }) {
                score += 35; reasons.add("sort/filter option")
            }

            if (DROPDOWN_CLASSES.any { simple.endsWith(it, ignoreCase = true) }) {
                score += 25; reasons.add("dropdown")
            }
            if (CHIP_CLASSES.any { simple.endsWith(it, ignoreCase = true) } && top <= chipBarCutoff) {
                score += 15; reasons.add("top chip")
            }

            if (score > 0) {
                val zone = when {
                    top <= headerCutoff -> DiscoveryZone.HEADER
                    top <= chipBarCutoff -> DiscoveryZone.CHIP_BAR
                    else -> DiscoveryZone.BODY
                }
                if (zone == DiscoveryZone.HEADER) score += 20
                else if (zone == DiscoveryZone.CHIP_BAR) score += 12
                if (node.clickable) score += 10

                candidates.add(
                    ControlCandidate(
                        index = idx,
                        node = node,
                        label = label.ifBlank { simple.ifBlank { "Control" } },
                        score = score,
                        reason = reasons.joinToString(", "),
                        zone = zone
                    )
                )
            }
        }
        return candidates.sortedByDescending { it.score }
    }

    /**
     * Locates the toolbar overflow menu button (`More options`, `⋮`, or top-right icon button).
     */
    fun findOverflowCandidate(screen: CompressedScreen): ControlCandidate? {
        val headerCutoff = (screen.displayHeight * 0.22f).toInt()
        val rightEdgeStart = (screen.displayWidth * 0.72f).toInt()
        var best: ControlCandidate? = null

        for ((idx, node) in screen.elements) {
            if (!node.enabled || node.covered || !node.clickable) continue
            val b = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (b.top > headerCutoff) continue
            val label = combinedLabel(node, screen.fullLabels[idx])
            val lowLabel = label.lowercase(Locale.ENGLISH)
            val lowViewId = node.viewId?.lowercase(Locale.ENGLISH).orEmpty()

            var score = 0
            var reason = ""
            if (label.trim() in OVERFLOW_GLYPHS) {
                score = 95; reason = "overflow glyph"
            } else if (OVERFLOW_KEYWORDS.any { lowLabel == it || lowLabel.contains(it) || lowViewId.contains("overflow") || lowViewId.contains("more_options") }) {
                score = 90; reason = "overflow keyword"
            } else if (b.left >= rightEdgeStart && label.isBlank()) {
                score = 45; reason = "top-right unlabeled button"
            }

            if (score > 0 && (best == null || score > best.score || (score == best.score && b.right > best.node.bounds.right))) {
                best = ControlCandidate(
                    index = idx,
                    node = node,
                    label = label.ifBlank { "Overflow Menu" },
                    score = score,
                    reason = reason,
                    zone = DiscoveryZone.HEADER
                )
            }
        }
        return best
    }

    /**
     * Counts labeled interactive controls inside the top header band (used to decide whether
     * a targeted cropped VLM check is warranted for icon-only custom/Flutter/WebView headers).
     */
    fun hasAmbiguousHeader(screen: CompressedScreen, headerFraction: Float = 0.22f): Boolean {
        val headerCutoff = (screen.displayHeight * headerFraction).toInt()
        var labeledInteractive = 0
        for ((idx, node) in screen.elements) {
            if (!node.enabled || node.covered || !node.isActionable) continue
            val b = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (b.top > headerCutoff) continue
            val label = combinedLabel(node, screen.fullLabels[idx])
            if (label.isNotBlank()) labeledInteractive += 1
        }
        return labeledInteractive == 0
    }

    fun headerCropBounds(screen: CompressedScreen, headerFraction: Float = 0.22f): Bounds =
        Bounds(0, 0, screen.displayWidth, (screen.displayHeight * headerFraction).toInt().coerceAtLeast(100))

    fun combinedLabel(node: UiNode, compressedLabel: String?): String {
        val parts = LinkedHashSet<String>()
        compressedLabel?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        node.text?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        node.contentDescription?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        node.tooltipText?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        node.hint?.trim()?.takeIf { it.isNotEmpty() }?.let { parts.add(it) }
        return parts.joinToString(" / ")
    }
}
