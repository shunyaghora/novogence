package com.novogence.novobot.phoneuse.screen

/**
 * Computes which part of a UI element is not covered by windows drawn above it
 * (keyboard, dialogs, system bars) so taps target visible areas.
 */
object Occlusion {
    fun visiblePart(b: Bounds, above: List<Bounds>): Bounds? {
        var cur = b
        for (r in above) {
            if (!r.intersects(cur)) continue
            if (r.contains(cur)) return null
            cur = when {
                r.left <= cur.left && r.right >= cur.right -> when {
                    r.top <= cur.top -> Bounds(cur.left, r.bottom, cur.right, cur.bottom)
                    r.bottom >= cur.bottom -> Bounds(cur.left, cur.top, cur.right, r.top)
                    r.top - cur.top >= cur.bottom - r.bottom -> Bounds(cur.left, cur.top, cur.right, r.top)
                    else -> Bounds(cur.left, r.bottom, cur.right, cur.bottom)
                }
                r.top <= cur.top && r.bottom >= cur.bottom -> when {
                    r.left <= cur.left -> Bounds(r.right, cur.top, cur.right, cur.bottom)
                    r.right >= cur.right -> Bounds(cur.left, cur.top, r.left, cur.bottom)
                    r.left - cur.left >= cur.right - r.right -> Bounds(cur.left, cur.top, r.left, cur.bottom)
                    else -> Bounds(r.right, cur.top, cur.right, cur.bottom)
                }
                r.containsPoint(cur.centerX, cur.centerY) -> return null
                else -> cur
            }
            if (cur.isEmpty) return null
        }
        return cur
    }
}
