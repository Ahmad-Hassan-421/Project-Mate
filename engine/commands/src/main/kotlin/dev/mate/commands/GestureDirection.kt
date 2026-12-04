package dev.mate.commands

import java.util.Locale

enum class GestureAxis { Horizontal, Vertical }
data class GesturePath(val startX: Float, val startY: Float, val endX: Float, val endY: Float)

enum class GestureDirection(val axis: GestureAxis, val forward: Boolean) {
    Up(GestureAxis.Vertical, true), Down(GestureAxis.Vertical, false),
    Left(GestureAxis.Horizontal, false), Right(GestureAxis.Horizontal, true);

    fun path(left: Int, top: Int, right: Int, bottom: Int, small: Boolean): GesturePath {
        require(right > left && bottom > top)
        val x = (left + right) / 2f
        val y = (top + bottom) / 2f
        val distance = (if (axis == GestureAxis.Horizontal) .45f else if (small) .15f else .30f) * if (forward) 1 else -1
        return if (axis == GestureAxis.Horizontal)
            GesturePath(x + distance * (right - left), y, x - distance * (right - left), y)
        else GesturePath(x, y + distance * (bottom - top), x, y - distance * (bottom - top))
    }

    companion object {
        fun parse(value: String) = entries.firstOrNull { it.name.lowercase(Locale.ROOT) == value.lowercase(Locale.ROOT) }
    }
}

