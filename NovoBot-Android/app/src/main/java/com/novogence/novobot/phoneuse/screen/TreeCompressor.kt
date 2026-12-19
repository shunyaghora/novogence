package com.novogence.novobot.phoneuse.screen

import java.util.Collections
import java.util.IdentityHashMap

class CompressedScreen(
    val text: String,
    val elements: Map<Int, UiNode>,
    val labels: Map<Int, String>,
    val packageName: String?,
    val fullLabels: Map<Int, String>,
    val displayWidth: Int,
    val displayHeight: Int,
    val density: Float = ScreenSnapshot.DEFAULT_DENSITY,
    val listContinues: Boolean = false,
    val captureBlocked: Boolean = false,
) {
    fun tapPoint(index: Int): Pair<Int, Int> {
        val n = elements.getValue(index)
        val b = (n.uncovered ?: n.bounds).clippedTo(displayWidth, displayHeight)
        return b.centerX to b.centerY
    }
}

object TreeCompressor {
    private const val MAX_LABEL = 80
    const val LIST_CONTINUES = "list continues below (more-below): scroll to see the rest"

    private class Entry(val node: UiNode, val fullLabel: String) {
        val label = truncate(fullLabel)
    }

    fun compress(s: ScreenSnapshot, maxElements: Int = 300): CompressedScreen {
        val entries = ArrayList<Entry>()
        val absorbed: MutableSet<UiNode> = Collections.newSetFromMap(IdentityHashMap())
        for (root in s.roots) collect(root, s, entries, absorbed)

        val shown = entries.take(maxElements)
        val elements = LinkedHashMap<Int, UiNode>()
        val labels = LinkedHashMap<Int, String>()
        val fullLabels = LinkedHashMap<Int, String>()
        val sb = StringBuilder()
        sb.append("app: ").append(s.packageName).append(" | screen ")
            .append(s.displayWidth).append('x').append(s.displayHeight)
        if (s.keyboardVisible) sb.append(" | keyboard open")
        val continues = shown.any { it.node.scrollable && it.node.moreAfter && !it.node.horizontal }
        if (continues) sb.append(" | $LIST_CONTINUES")
        shown.forEachIndexed { idx, e ->
            val i = idx + 1
            elements[i] = e.node
            labels[i] = e.label
            fullLabels[i] = e.fullLabel
            sb.append('\n').append(line(i, e, s))
        }
        val omitted = entries.size - shown.size
        if (omitted > 0) sb.append("\n... ($omitted more elements omitted)")
        return CompressedScreen(
            sb.toString(), elements, labels, s.packageName, fullLabels, s.displayWidth, s.displayHeight, s.density,
            continues,
        )
    }

    private fun line(i: Int, e: Entry, s: ScreenSnapshot): String {
        val n = e.node
        val sb = StringBuilder()
        sb.append('[').append(i).append("] ")
            .append(n.className?.substringAfterLast('.')?.ifEmpty { null } ?: "View")
            .append(" \"").append(e.label).append('"')
        if (n.clickable) sb.append(" clickable")
        if (n.editable) sb.append(" editable")
        if (n.scrollable) {
            sb.append(" scrollable")
            if (n.moreBefore) sb.append(if (n.horizontal) " more-left" else " more-above")
            if (n.moreAfter) sb.append(if (n.horizontal) " more-right" else " more-below")
        }
        if (n.checkable) sb.append(if (n.checked) " checked" else " unchecked")
        if (!n.enabled) sb.append(" disabled")
        if (n.focused) sb.append(" focused")
        if (n.selected) sb.append(" selected")
        if (n.password) sb.append(" password")
        val c = (n.uncovered ?: n.bounds).clippedTo(s.displayWidth, s.displayHeight)
        sb.append(" (").append(c.centerX).append(',').append(c.centerY).append(')')
        return sb.toString()
    }

    private fun ownText(n: UiNode): String? =
        n.text?.takeIf { it.isNotBlank() }
            ?: n.contentDescription?.takeIf { it.isNotBlank() }
            ?: n.tooltipText?.takeIf { it.isNotBlank() }

    private fun visible(n: UiNode, s: ScreenSnapshot): Boolean {
        if (n.covered) return false
        val b = n.bounds
        if (b.isEmpty) return false
        return b.left < s.displayWidth && b.right > 0 && b.top < s.displayHeight && b.bottom > 0
    }

    private fun collect(
        n: UiNode,
        s: ScreenSnapshot,
        out: MutableList<Entry>,
        absorbed: MutableSet<UiNode>,
    ) {
        if (visible(n, s) && n !in absorbed) {
            val own = ownText(n)
            if (n.isActionable) {
                var label = own ?: n.hint?.takeIf { it.isNotBlank() }
                if (label == null) {
                    val parts = ArrayList<String>()
                    for (c in n.children) gather(c, s, parts, absorbed)
                    label = parts.joinToString(" ")
                }
                val normalized = normalize(label)
                val isEmptyWrapper = normalized.isEmpty() && !n.editable && !n.scrollable && !n.checkable &&
                    n.children.isNotEmpty() && isContainerClass(n.className)
                if (!isEmptyWrapper) {
                    val prev = out.lastOrNull()
                    val isDuplicateWrapper = prev != null &&
                        prev.fullLabel == normalized &&
                        prev.node.bounds == n.bounds &&
                        prev.node.scrollable == n.scrollable &&
                        prev.node.editable == n.editable &&
                        prev.node.checkable == n.checkable &&
                        (prev.node.clickable == n.clickable || !n.clickable)
                    if (!isDuplicateWrapper) {
                        out.add(Entry(n, normalized))
                    }
                }
            } else if (own != null) {
                val normalized = normalize(own)
                val prev = out.lastOrNull()
                val isDuplicateText = prev != null &&
                    !prev.node.isActionable &&
                    prev.fullLabel == normalized &&
                    prev.node.bounds == n.bounds
                if (!isDuplicateText) {
                    out.add(Entry(n, normalized))
                }
            }
        }
        for (c in n.children) collect(c, s, out, absorbed)
    }

    private fun isContainerClass(className: String?): Boolean {
        val simple = className?.substringAfterLast('.').orEmpty()
        return simple in CONTAINER_CLASSES
    }

    private val CONTAINER_CLASSES = setOf(
        "FrameLayout", "LinearLayout", "RelativeLayout", "ConstraintLayout",
        "CoordinatorLayout", "ViewGroup", "View", "ComposeView"
    )

    private fun gather(
        n: UiNode,
        s: ScreenSnapshot,
        parts: MutableList<String>,
        absorbed: MutableSet<UiNode>,
    ) {
        if (n.isActionable) return
        if (visible(n, s)) {
            ownText(n)?.let {
                parts.add(it)
                absorbed.add(n)
            }
        }
        for (c in n.children) gather(c, s, parts, absorbed)
    }

    fun stabilityHash(s: ScreenSnapshot): Int {
        var h = 17
        h = 31 * h + (s.packageName?.hashCode() ?: 0)
        h = 31 * h + if (s.keyboardVisible) 1 else 0
        for (root in s.appRoots) h = hashNode(root, s, h)
        return h
    }

    private fun hashNode(n: UiNode, s: ScreenSnapshot, seed: Int): Int {
        if (!visible(n, s) && n.children.isEmpty()) return seed
        var h = seed
        if (visible(n, s)) {
            val own = ownText(n) ?: n.hint
            if (own != null || n.isActionable) {
                h = 31 * h + (n.className?.substringAfterLast('.')?.hashCode() ?: 0)
                h = 31 * h + (own?.let { stableLabel(it) }?.hashCode() ?: 0)
                var flags = 0
                if (n.clickable) flags = flags or 1
                if (n.editable) flags = flags or 2
                if (n.scrollable) flags = flags or 4
                if (n.checked) flags = flags or 8
                if (!n.enabled) flags = flags or 16
                if (n.focused) flags = flags or 32
                if (n.selected) flags = flags or 64
                if (n.moreAfter) flags = flags or 128
                if (n.moreBefore) flags = flags or 256
                h = 31 * h + flags
            }
        }
        if (isSurface(n.className)) return h
        for (c in n.children) h = hashNode(c, s, h)
        return h
    }

    private val DIGIT = Regex("[0-9]")

    private fun stableLabel(raw: String): String {
        val t = normalize(raw)
        return if (t.length <= VOLATILE_LABEL) DIGIT.replace(t, "0") else t
    }

    private const val VOLATILE_LABEL = 16

    fun isSurface(className: String?): Boolean {
        val c = className ?: return false
        val simple = c.substringAfterLast('.')
        return SURFACE_SUFFIXES.any { simple.endsWith(it) } || simple.contains("MapView") || c.contains(".maps.")
    }

    private val SURFACE_SUFFIXES = listOf("SurfaceView", "TextureView", "VideoView", "PlayerView")

    private fun normalize(raw: String): String = raw.replace(Regex("\\s+"), " ").trim().replace('"', '\'')

    private fun truncate(t: String): String {
        if (t.length <= MAX_LABEL) return t
        var cut = MAX_LABEL - 3
        if (t[cut - 1].isHighSurrogate()) cut--
        return t.take(cut) + "..."
    }
}
