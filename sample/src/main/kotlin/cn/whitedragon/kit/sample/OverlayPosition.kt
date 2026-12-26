package cn.whitedragon.kit.sample

import kotlin.math.roundToInt

/** Position as a fraction of the movable area after subtracting the window size. */
internal data class OverlayPosition(val x: Float, val y: Float) {
    companion object {
        val Default = OverlayPosition(1f, 0.5f)

        fun fraction(value: Int, start: Int, travel: Int, previous: Float): Float =
            if (travel == 0) previous else ((value - start).toFloat() / travel).coerceIn(0f, 1f)

        fun coordinate(ratio: Float, start: Int, travel: Int, fallback: Float): Int =
            start + ((if (ratio.isFinite()) ratio.coerceIn(0f, 1f) else fallback) * travel).roundToInt()
    }
}
