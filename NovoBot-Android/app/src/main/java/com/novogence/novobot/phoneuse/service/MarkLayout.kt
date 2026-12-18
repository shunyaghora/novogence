package com.novogence.novobot.phoneuse.service

/**
 * Pure geometry layout for Set-of-Mark element outlines and numbered tags on screenshots.
 */
object MarkLayout {
    class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        fun overlaps(o: Box): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom
    }

    class Tag(val index: Int, val label: String, val box: Box, val tag: Box, val pad: Float)

    fun textSize(width: Int, height: Int): Float = (maxOf(width, height) / 60f).coerceIn(11f, 28f)

    fun place(marks: List<ScreenMark>, scale: Float, width: Int, height: Int, measure: (String) -> Float): List<Tag> {
        val size = textSize(width, height)
        val pad = size / 6
        val tagH = size + 2 * pad
        val placed = ArrayList<Tag>(marks.size)
        for (m in marks) {
            val b = m.bounds
            val box = Box(
                (b.left * scale).coerceIn(0f, width.toFloat()), (b.top * scale).coerceIn(0f, height.toFloat()),
                (b.right * scale).coerceIn(0f, width.toFloat()), (b.bottom * scale).coerceIn(0f, height.toFloat()),
            )
            if (box.right - box.left < 1f || box.bottom - box.top < 1f) continue
            val label = m.index.toString()
            val tagW = measure(label) + 2 * pad
            val corners = listOf(
                box.left to box.top, box.right - tagW to box.top,
                box.left to box.bottom - tagH, box.right - tagW to box.bottom - tagH,
                box.left to box.top - tagH,
            ).map { (x, y) ->
                val l = x.coerceIn(0f, maxOf(0f, width - tagW))
                val t = y.coerceIn(0f, maxOf(0f, height - tagH))
                Box(l, t, l + tagW, t + tagH)
            }
            val tag = corners.firstOrNull { c -> placed.none { it.tag.overlaps(c) } } ?: corners.first()
            placed += Tag(m.index, label, box, tag, pad)
        }
        return placed
    }
}
