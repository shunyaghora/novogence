package com.novogence.novobot.phoneuse.agent

import com.novogence.novobot.phoneuse.screen.CompressedScreen
import com.novogence.novobot.phoneuse.screen.ScrollContainerDetector
import com.novogence.novobot.phoneuse.screen.UiNode
import java.util.Locale

data class ExtractedItem(
    val key: String,
    val title: String,
    val normalizedTitle: String,
    val price: String? = null,
    val subtitle: String? = null,
    val isSponsored: Boolean = false,
    val sourceScreen: String = ""
)

data class BackStackEntry(
    val screenSignature: Int,
    val packageName: String?,
    val scrollOffsetSteps: Int,
    val labelDigest: String
)

/**
 * Deterministic app-side ledger that externalizes extracted items, visited screen signatures,
 * pending actions, and a back-navigation stack so local LLMs never lose track of earlier
 * items across virtualized scroll passes or context compaction.
 */
class TaskMemory {
    private val itemsByKey = LinkedHashMap<String, ExtractedItem>()
    private val visitedSignatures = LinkedHashSet<Int>()
    private val navStack = ArrayDeque<BackStackEntry>()
    private val pendingActions = mutableListOf<String>()
    private var lastViewportLabels: Set<String> = emptySet()
    private var currentScrollStep = 0
    private var sponsoredSeenCount = 0

    val itemCount: Int get() = itemsByKey.size
    val sponsoredCount: Int get() = sponsoredSeenCount
    val visitedCount: Int get() = visitedSignatures.size
    val backStackDepth: Int get() = navStack.size
    val items: List<ExtractedItem> get() = itemsByKey.values.toList()
    val currentScrollOffset: Int get() = currentScrollStep

    fun reset() {
        itemsByKey.clear()
        visitedSignatures.clear()
        navStack.clear()
        pendingActions.clear()
        lastViewportLabels = emptySet()
        currentScrollStep = 0
        sponsoredSeenCount = 0
    }

    fun noteScrollStep(direction: String) {
        when (direction.lowercase(Locale.ENGLISH)) {
            "down", "right" -> currentScrollStep += 1
            "up", "left" -> currentScrollStep = (currentScrollStep - 1).coerceAtLeast(0)
        }
    }

    fun resetScrollStep() {
        currentScrollStep = 0
    }

    fun setPendingAction(description: String?) {
        pendingActions.clear()
        description?.trim()?.takeIf { it.isNotEmpty() }?.let { pendingActions.add(it) }
    }

    fun recordVisitedScreen(screen: CompressedScreen, container: UiNode? = null): Int {
        val sig = ScrollContainerDetector.containerFingerprint(screen, container)
        visitedSignatures.add(sig)
        return sig
    }

    fun hasVisited(signature: Int): Boolean = signature in visitedSignatures

    /**
     * Records the current screen and scroll offset before drilling into a detail view,
     * so returning via Back resumes verification at the exact expected screen/offset.
     */
    fun pushBackStack(screen: CompressedScreen, container: UiNode? = null) {
        val sig = ScrollContainerDetector.containerFingerprint(screen, container)
        val digest = screen.fullLabels.values
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= 2 }
            .take(3)
            .joinToString(" | ")
            .take(80)
        if (navStack.lastOrNull()?.screenSignature == sig) return
        if (navStack.size >= MAX_STACK_DEPTH) navStack.removeFirst()
        navStack.addLast(
            BackStackEntry(
                screenSignature = sig,
                packageName = screen.packageName,
                scrollOffsetSteps = currentScrollStep,
                labelDigest = digest
            )
        )
    }

    fun popBackStack(): BackStackEntry? {
        val popped = if (navStack.isNotEmpty()) navStack.removeLast() else null
        if (popped != null) {
            currentScrollStep = popped.scrollOffsetSteps
        }
        return popped
    }

    fun peekBackStack(): BackStackEntry? = navStack.lastOrNull()

    /**
     * Computes only the newly surfaced labels since the previous viewport.
     */
    fun computeViewportDiff(screen: CompressedScreen, container: UiNode? = null): List<String> {
        val current = ScrollContainerDetector.visibleLabelsIn(screen, container)
        val diff = current.filter { it !in lastViewportLabels }
        lastViewportLabels = current
        return diff
    }

    /**
     * Deterministically extracts and deduplicates candidate item records from a viewport.
     * Groups title + optional price/subtitle from actionable rows or text lines inside [container].
     */
    fun extractAndRecordFromViewport(
        screen: CompressedScreen,
        container: UiNode? = null
    ): List<ExtractedItem> {
        val scope = container?.bounds?.clippedTo(screen.displayWidth, screen.displayHeight)
        val sourceScreen = screen.packageName.orEmpty().ifBlank { "unknown" }
        val added = ArrayList<ExtractedItem>()

        for ((idx, node) in screen.elements) {
            if (node.covered) continue
            val b = (node.uncovered ?: node.bounds).clippedTo(screen.displayWidth, screen.displayHeight)
            if (scope != null && !scope.intersects(b)) continue
            // Skip tiny header/nav chrome and pure containers that are scrollable themselves
            if (node.scrollable && !node.clickable) continue
            if (b.top < screen.displayHeight * 0.08f) continue

            val raw = screen.fullLabels[idx]?.trim().orEmpty()
            if (raw.length < 3) continue
            if (isChromeNoise(raw)) continue

            val isSponsored = SPONSORED_REGEX.containsMatchIn(raw)
            val price = extractPrice(raw)
            val cleanTitle = canonicalizeTitle(raw, price)
            if (cleanTitle.length < 2) continue

            val normalized = normalizeKey(cleanTitle)
            val dedupeKey = "$normalized|$sourceScreen"
            val existing = itemsByKey[dedupeKey]
            if (existing == null) {
                val subtitle = extractSubtitle(raw, price)
                val record = ExtractedItem(
                    key = dedupeKey,
                    title = cleanTitle.take(120),
                    normalizedTitle = normalized,
                    price = price,
                    subtitle = subtitle,
                    isSponsored = isSponsored,
                    sourceScreen = sourceScreen
                )
                itemsByKey[dedupeKey] = record
                if (isSponsored) sponsoredSeenCount += 1
                added.add(record)
            } else if (existing.price == null && price != null) {
                // Enrich earlier entry with price if a fuller row became visible after scrolling.
                itemsByKey[dedupeKey] = existing.copy(
                    price = price,
                    subtitle = existing.subtitle ?: extractSubtitle(raw, price),
                    isSponsored = existing.isSponsored || isSponsored
                )
            }
        }
        return added
    }

    /**
     * Merges explicitly provided structured items (e.g., from the `record_items` tool or map-reduce pass)
     * with canonicalization and deduplication.
     */
    fun recordItems(
        rawItems: List<ExtractedItem>
    ): Int {
        var addedCount = 0
        for (raw in rawItems) {
            val cleanTitle = canonicalizeTitle(raw.title, raw.price)
            if (cleanTitle.isEmpty()) continue
            val normalized = normalizeKey(cleanTitle)
            val src = raw.sourceScreen.ifBlank { "manual" }
            val key = "$normalized|$src"
            val isSponsored = raw.isSponsored || SPONSORED_REGEX.containsMatchIn(raw.title) ||
                (raw.subtitle != null && SPONSORED_REGEX.containsMatchIn(raw.subtitle))
            val existing = itemsByKey[key]
            if (existing == null) {
                itemsByKey[key] = raw.copy(
                    key = key,
                    title = cleanTitle.take(120),
                    normalizedTitle = normalized,
                    isSponsored = isSponsored,
                    sourceScreen = src
                )
                if (isSponsored) sponsoredSeenCount += 1
                addedCount += 1
            } else if (existing.price == null && raw.price != null) {
                itemsByKey[key] = existing.copy(
                    price = raw.price,
                    subtitle = existing.subtitle ?: raw.subtitle,
                    isSponsored = existing.isSponsored || isSponsored
                )
            }
        }
        return addedCount
    }

    /**
     * Returns a compact, token-efficient summary of the externalized ledger to inject
     * alongside the current viewport instead of raw historical screen dumps.
     */
    fun compactLedgerSummary(maxItems: Int = 35): String {
        if (itemsByKey.isEmpty() && navStack.isEmpty() && pendingActions.isEmpty()) return ""
        return buildString {
            append("TaskMemory Ledger: ${itemsByKey.size} unique item${if (itemsByKey.size == 1) "" else "s"}")
            if (sponsoredSeenCount > 0) {
                append(" ($sponsoredSeenCount tagged sponsored)")
            }
            if (visitedSignatures.isNotEmpty()) {
                append(" | ${visitedSignatures.size} screens visited")
            }
            append(" | scroll offset: $currentScrollStep")
            if (navStack.isNotEmpty()) {
                val top = navStack.last()
                append(" | back-stack depth: ${navStack.size} (return: ${top.labelDigest.ifBlank { "previous screen" }} @ offset ${top.scrollOffsetSteps})")
            }
            if (pendingActions.isNotEmpty()) {
                append(" | pending: ${pendingActions.joinToString(", ")}")
            }
            if (itemsByKey.isNotEmpty()) {
                val shown = itemsByKey.values.take(maxItems)
                shown.forEachIndexed { i, item ->
                    append("\n  ${i + 1}. ${item.title}")
                    if (!item.price.isNullOrBlank()) append(" — ${item.price}")
                    if (!item.subtitle.isNullOrBlank()) append(" (${item.subtitle})")
                    if (item.isSponsored) append(" [Sponsored]")
                }
                val remaining = itemsByKey.size - shown.size
                if (remaining > 0) {
                    append("\n  ... (+$remaining more deduplicated items in ledger)")
                }
            }
        }
    }

    companion object {
        private const val MAX_STACK_DEPTH = 12
        private val SPONSORED_REGEX = Regex("""\b(sponsored|promoted|advertisement|ad)\b""", RegexOption.IGNORE_CASE)
        private val PRICE_REGEX = Regex("""(?:[\$£€₹¥]\s?\d[\d,]*(?:\.\d{1,2})?|\d[\d,]*(?:\.\d{1,2})?\s?(?:USD|EUR|GBP|INR|CAD|AUD))""", RegexOption.IGNORE_CASE)
        private val CURRENCY_SYMBOL_REGEX = Regex("""[\$£€₹¥]""")
        private val MULTI_SPACE_REGEX = Regex("""\s+""")
        private val NON_ALNUM_REGEX = Regex("""[^a-z0-9 ]""")
        private val RATING_REGEX = Regex("""\b\d(?:\.\d)?\s*(?:out of 5|stars?|/5)\b""", RegexOption.IGNORE_CASE)

        private val CHROME_NOISE_EXACT = setOf(
            "home", "back", "menu", "search", "cart", "basket", "account", "profile",
            "settings", "close", "cancel", "ok", "done", "apply", "clear", "reset",
            "filter", "filters", "sort", "sort by", "share", "more", "more options",
            "skip", "next", "previous", "dismiss"
        )

        fun isChromeNoise(label: String): Boolean {
            val low = label.trim().lowercase(Locale.ENGLISH)
            if (low.length < 3) return true
            return low in CHROME_NOISE_EXACT
        }

        fun extractPrice(raw: String): String? = PRICE_REGEX.find(raw)?.value?.replace(MULTI_SPACE_REGEX, "")?.trim()

        fun extractSubtitle(raw: String, price: String?): String? {
            val rating = RATING_REGEX.find(raw)?.value?.trim()
            if (rating != null) return rating
            val withoutPrice = if (price != null) raw.replace(price, "") else raw
            val cleaned = withoutPrice.replace(SPONSORED_REGEX, "").replace(MULTI_SPACE_REGEX, " ").trim()
            return if (cleaned.length > 60) cleaned.take(57) + "..." else null
        }

        fun canonicalizeTitle(raw: String, price: String? = null): String {
            var s = raw
            if (!price.isNullOrBlank()) {
                s = s.replace(price, " ")
            }
            s = s.replace(SPONSORED_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim(' ', '-', '|', ',', '.', ';', ':')
            return s.ifBlank { raw.replace(MULTI_SPACE_REGEX, " ").trim() }
        }

        fun normalizeKey(text: String): String =
            text.lowercase(Locale.ENGLISH)
                .replace(SPONSORED_REGEX, " ")
                .replace(CURRENCY_SYMBOL_REGEX, "")
                .replace(NON_ALNUM_REGEX, " ")
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
                .take(80)
    }
}
