package com.novogence.novobot.phoneuse.service

import android.os.SystemClock

class ReadBudget(deadline: Long, private val maxNodes: Int = AccessibilityTreeReader.MAX_NODES) {
    @Volatile
    var deadline: Long = deadline
        private set

    @Volatile
    var nodes = 0
        private set

    @Volatile
    var truncated = false
        private set

    @Synchronized
    fun extendTo(d: Long) {
        if (d > deadline) deadline = d
    }

    @Synchronized
    fun stop() {
        deadline = Long.MIN_VALUE
    }

    fun spent(): Boolean {
        if (truncated) return true
        if (++nodes > maxNodes || SystemClock.uptimeMillis() > deadline) truncated = true
        return truncated
    }
}
