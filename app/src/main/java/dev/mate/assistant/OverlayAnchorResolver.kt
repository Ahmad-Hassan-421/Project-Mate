package dev.mate.assistant

import android.graphics.RectF

/** All rectangles are in overlay-local pixels. Never place a label far from its control. */
internal class OverlayAnchorResolver(private val safe: RectF, private val gap: Float) {
    private val placed = mutableListOf<RectF>()

    fun place(target: RectF, width: Float, height: Float): RectF? {
        if (!RectF.intersects(target, safe) || width > safe.width() || height > safe.height()) return null
        val wide = target.width() > safe.width() * .60f
        val insideY = (target.top + gap).coerceAtMost(maxOf(target.top, target.bottom - height))
        val xPositions = if (wide) listOf(target.right - width - gap, target.left + gap, target.centerX() - width / 2)
            else listOf(target.centerX() - width / 2, target.right - width, target.left)
        val yPositions = if (wide) listOf(insideY, target.bottom + gap, target.top - height - gap)
            else listOf(target.top - height - gap, insideY, target.bottom + gap)
        for (top in yPositions) for (left in xPositions) {
            val x = left.coerceIn(safe.left, safe.right - width)
            val y = top.coerceIn(safe.top, safe.bottom - height)
            val candidate = RectF(x, y, x + width, y + height)
            val padded = RectF(candidate).apply { inset(-gap / 2, -gap / 2) }
            if (placed.none { RectF.intersects(padded, it) }) {
                placed += candidate
                return candidate
            }
        }
        return null
    }
}
