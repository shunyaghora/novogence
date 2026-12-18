package com.novogence.novobot.phoneuse.service

import kotlin.math.abs
import kotlin.math.hypot

sealed class TwoFingerGesture {
    abstract val starts: List<Pair<Int, Int>>
    abstract val travelPx: Double

    data class Rotation(val cx: Int, val cy: Int, val radius: Int, val degrees: Int) : TwoFingerGesture() {
        override val starts get() = listOf(cx - radius to cy, cx + radius to cy)
        override val travelPx get() = radius * Math.toRadians(abs(degrees).toDouble())
    }

    data class Swipe(val x1: Int, val y1: Int, val x2: Int, val y2: Int, val halfSpacing: Int) : TwoFingerGesture() {
        override val starts get() = listOf(x1 - halfSpacing to y1, x1 + halfSpacing to y1)
        override val travelPx get() = hypot(x2.toDouble() - x1, y2.toDouble() - y1)
    }
}
