package com.novogence.novobot.phoneuse.service

import com.novogence.novobot.phoneuse.screen.Bounds
import com.novogence.novobot.phoneuse.screen.UiNode
import kotlin.math.abs

internal object NodeMatch {
    const val SIZE_SLACK = 8

    fun atPath(expected: UiNode, cls: String?, viewId: String?, text: String?, desc: String?, b: Bounds): Boolean {
        if (expected.className != null && cls != expected.className) return false
        if (b == expected.bounds) return true
        val keys = listOf(expected.viewId to viewId, expected.text to text, expected.contentDescription to desc)
        if (keys.all { it.first == null }) return false
        return keys.all { (want, got) -> want == null || want == got }
    }

    fun byPosition(expected: UiNode, cls: String?, b: Bounds): Boolean {
        if (expected.className != null && cls != expected.className) return false
        val e = expected.bounds
        return abs(b.centerX - e.centerX) <= SIZE_SLACK && abs(b.centerY - e.centerY) <= SIZE_SLACK &&
            abs((b.right - b.left) - (e.right - e.left)) <= SIZE_SLACK &&
            abs((b.bottom - b.top) - (e.bottom - e.top)) <= SIZE_SLACK
    }
}
