package com.novogence.novobot.phoneuse.screen

/**
 * Deterministic detection and fingerprinting of scrollable containers so scrolling targets
 * the actual list/scroll/WebView node rather than firing blind center-screen swipes.
 */
object ScrollContainerDetector {

    private val VERTICAL_SCROLL_CLASSES = listOf(
        "RecyclerView",
        "LazyColumn",
        "ListView",
        "ScrollView",
        "NestedScrollView",
        "GridView",
        "WebView"
    )

    private val HORIZONTAL_SCROLL_CLASSES = listOf(
        "HorizontalScrollView",
        "ViewPager",
        "ViewPager2",
        "LazyRow"
    )

    private val END_OF_LIST_PHRASES = listOf(
        "no more results",
        "end of results",
        "that's all",
        "you've reached the end",
        "you're all caught up",
        "no more items",
        "no results found",
        "showing all",
        "nothing more to show",
        "back to top"
    )

    private val DIGIT_REGEX = Regex("[0-9]")

    /**
     * Picks the best primary vertical scroll container on screen (preferring explicit
     * vertical scrollable nodes with large visible area, avoiding small nested carousels,
     * chip rows, and horizontal strips).
     */
    fun findPrimaryVerticalContainer(screen: CompressedScreen): Pair<Int, UiNode>? {
        val screenArea = (screen.displayWidth.toLong() * screen.displayHeight.toLong()).coerceAtLeast(1L)
        var best: Pair<Int, UiNode>? = null
        var bestScore = Long.MIN_VALUE

        for ((idx, node) in screen.elements) {
            if (!node.enabled || node.covered) continue
            val clipped = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (clipped.isEmpty) continue
            val w = (clipped.right - clipped.left).toLong()
            val h = (clipped.bottom - clipped.top).toLong()
            val area = w * h
            val simple = node.className?.substringAfterLast('.').orEmpty()

            val isKnownHorizontal = HORIZONTAL_SCROLL_CLASSES.any { simple.endsWith(it, ignoreCase = true) }
            if (node.horizontal || isKnownHorizontal) continue

            val isKnownVertical = VERTICAL_SCROLL_CLASSES.any { simple.endsWith(it, ignoreCase = true) }
            if (!node.scrollable && !isKnownVertical) continue

            // Ignore tiny strips or carousels that are much wider than tall
            if (h < screen.displayHeight * 0.18f) continue
            if (area * 10L < screenArea) continue

            var score = area
            if (node.scrollable) score += screenArea
            if (node.moreAfter) score += screenArea / 2L
            if (isKnownVertical) score += screenArea / 3L
            if (simple.endsWith("RecyclerView") || simple.endsWith("ListView") || simple.endsWith("NestedScrollView")) {
                score += screenArea / 4L
            }
            // Prefer containers spanning most of the screen height over short nested panes
            if (h >= screen.displayHeight * 0.45f) score += screenArea / 3L
            // Prefer containers closer to full width rather than narrow sidebars
            if (w >= screen.displayWidth * 0.7f) score += screenArea / 5L

            if (score > bestScore) {
                bestScore = score
                best = idx to node
            }
        }
        return best
    }

    /**
     * Finds horizontal scrollable chip/tab/carousel containers near the top portion of the screen
     * (useful for discovering off-screen Sort/Filter chips).
     */
    fun findTopHorizontalBars(
        screen: CompressedScreen,
        maxTopFraction: Float = 0.38f
    ): List<Pair<Int, UiNode>> {
        val topCutoff = (screen.displayHeight * maxTopFraction).toInt()
        val result = ArrayList<Pair<Int, UiNode>>()
        for ((idx, node) in screen.elements) {
            if (!node.enabled || node.covered) continue
            val clipped = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (clipped.isEmpty || clipped.top > topCutoff) continue
            val w = clipped.right - clipped.left
            val h = clipped.bottom - clipped.top
            val simple = node.className?.substringAfterLast('.').orEmpty()
            val isHorizClass = HORIZONTAL_SCROLL_CLASSES.any { simple.endsWith(it, ignoreCase = true) }
            val looksHorizontalStrip = (node.scrollable || isHorizClass) &&
                (node.horizontal || isHorizClass || (h > 0 && w >= h * 2))
            if (looksHorizontalStrip) {
                result.add(idx to node)
            }
        }
        return result.sortedBy { (_, node) -> node.bounds.top }
    }

    /**
     * Returns true when a scrollable container explicitly reports it can scroll in the opposite
     * direction but NOT in the requested [direction] (i.e. definitively at the top, bottom, start,
     * or end boundary). Returns false if both flags are absent so custom views without semantic
     * actions can still use gesture fallback.
     */
    fun isAtScrollBoundary(node: UiNode?, direction: String): Boolean {
        if (node == null || !node.scrollable) return false
        return when (direction.lowercase()) {
            "down", "right" -> !node.moreAfter && node.moreBefore
            "up", "left" -> !node.moreBefore && node.moreAfter
            else -> false
        }
    }

    fun boundaryLabel(direction: String): String = when (direction.lowercase()) {
        "down" -> "bottom"
        "up" -> "top"
        "right" -> "end"
        "left" -> "start"
        else -> "boundary"
    }

    /**
     * Returns true if the screen visibly displays an explicit end-of-list or empty footer state.
     */
    fun hasEndOfListFooter(screen: CompressedScreen): Boolean {
        for (label in screen.fullLabels.values) {
            val low = label.trim().lowercase()
            if (low.isEmpty() || low.length > 90) continue
            if (END_OF_LIST_PHRASES.any { low.contains(it) }) {
                return true
            }
        }
        return false
    }

    /**
     * Computes a fingerprint of the visible items (label key + quantized position) within [container]
     * (or across the entire screen if [container] is null). Used to verify whether a scroll moved
     * real content instead of trusting swipe counts or raw LLM memory.
     */
    fun containerFingerprint(screen: CompressedScreen, container: UiNode? = null): Int {
        val scope = container?.bounds?.clippedTo(screen.displayWidth, screen.displayHeight)
        var h = 17
        h = 31 * h + (screen.packageName?.hashCode() ?: 0)
        var count = 0
        for ((idx, node) in screen.elements) {
            val b = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (scope != null && !scope.intersects(b)) continue
            val rawLabel = screen.fullLabels[idx]?.trim().orEmpty()
            if (rawLabel.isEmpty() && !node.clickable && !node.checkable) continue
            val stableKey = if (rawLabel.length <= 16) DIGIT_REGEX.replace(rawLabel.lowercase(), "0") else rawLabel.lowercase()
            val qTop = b.top / 24
            val qLeft = b.left / 24
            h = 31 * h + stableKey.hashCode()
            h = 31 * h + qTop
            h = 31 * h + qLeft
            h = 31 * h + (node.className?.substringAfterLast('.')?.hashCode() ?: 0)
            count += 1
        }
        h = 31 * h + count
        return h
    }

    /**
     * Collects visible text lines belonging to [container] (or the full screen if null).
     */
    fun visibleLabelsIn(screen: CompressedScreen, container: UiNode? = null): LinkedHashSet<String> {
        val scope = container?.bounds?.clippedTo(screen.displayWidth, screen.displayHeight)
        val out = LinkedHashSet<String>()
        for ((idx, node) in screen.elements) {
            if (node.covered) continue
            val b = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (scope != null && !scope.intersects(b)) continue
            val label = screen.fullLabels[idx]?.trim().orEmpty()
            if (label.isNotEmpty()) out.add(label)
        }
        return out
    }
}
