package com.novogence.novobot.phoneuse.agent

import com.novogence.novobot.phoneuse.screen.CompressedScreen

/**
 * Tracks screens visited during a phone-use run to report revisit counts
 * so the model recognizes navigation loops and adjusts its approach.
 */
class ScreenJournal {
    private val visits = HashMap<Int, Int>()
    private val digitRegex = Regex("[0-9]")

    fun record(screen: CompressedScreen): String? {
        val signature = buildString {
            append(screen.packageName.orEmpty())
            append('|')
            screen.labels.values.take(25).forEach { label ->
                append(digitRegex.replace(label.lowercase(), "0"))
                append(';')
            }
        }.hashCode()
        val count = (visits[signature] ?: 0) + 1
        visits[signature] = count
        return if (count >= 2) {
            "Note: You have visited this screen $count times in this session."
        } else {
            null
        }
    }

    fun reset() {
        visits.clear()
    }
}
