package com.novogence.novobot.phoneuse.screen

/**
 * Detects whether the active app window is still loading (visible indeterminate spinner
 * or short loading label) so automation waits before acting on a half-drawn screen.
 */
object ScreenBusy {
    private val LOADING_WORDS = listOf("loading", "please wait", "refreshing")
    private const val MAX_LABEL = 24

    fun isBusy(snapshot: ScreenSnapshot): Boolean {
        if (snapshot.packageName == null) return !snapshot.ownAppInFront
        return snapshot.appRoots.any { busy(it, snapshot.displayWidth, snapshot.displayHeight) }
    }

    fun isBlank(snapshot: ScreenSnapshot): Boolean =
        !snapshot.activeIsSystem && snapshot.appRoots.none { hasContent(it, snapshot.displayWidth, snapshot.displayHeight) }

    private fun hasContent(node: UiNode, width: Int, height: Int): Boolean {
        if (node.covered) return false
        val shown = visible(node.bounds, width, height) &&
            (node.isActionable || !node.text.isNullOrBlank() || !node.contentDescription.isNullOrBlank())
        return shown || node.children.any { hasContent(it, width, height) }
    }

    private fun busy(node: UiNode, width: Int, height: Int): Boolean {
        if (!node.visibleToUser || node.covered) return false
        if (visible(node.bounds, width, height) && looksLoading(node)) return true
        return node.children.any { busy(it, width, height) }
    }

    private fun looksLoading(node: UiNode): Boolean {
        val cls = node.className.orEmpty()
        if (cls.endsWith("ProgressBar") || cls.endsWith("ProgressIndicator")) return !node.hasRange
        return listOfNotNull(node.text, node.contentDescription).any { raw ->
            val text = raw.trim()
            text.length <= MAX_LABEL && LOADING_WORDS.any { text.contains(it, ignoreCase = true) }
        }
    }

    private fun visible(b: Bounds, width: Int, height: Int): Boolean =
        b.right > b.left && b.bottom > b.top && b.right > 0 && b.bottom > 0 && b.left < width && b.top < height
}
