package com.openminis.app.live

import kotlin.math.roundToInt

/** Pure geometry shared by screen-frame encoding and its JVM regression tests. */
internal object LiveFrameGeometry {
    data class Size(val width: Int, val height: Int)
    data class Bounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    fun scaledSize(sourceWidth: Int, sourceHeight: Int, maxSide: Int = 768): Size {
        require(sourceWidth > 0 && sourceHeight > 0 && maxSide > 0)
        val scale = minOf(1.0, maxSide.toDouble() / maxOf(sourceWidth, sourceHeight))
        return Size(
            (sourceWidth * scale).roundToInt().coerceAtLeast(1),
            (sourceHeight * scale).roundToInt().coerceAtLeast(1),
        )
    }

    fun scaleBounds(bounds: List<Int>, sourceWidth: Int, sourceHeight: Int, target: Size): Bounds {
        require(bounds.size == 4 && sourceWidth > 0 && sourceHeight > 0)
        val sx = target.width.toFloat() / sourceWidth
        val sy = target.height.toFloat() / sourceHeight
        return Bounds(bounds[0] * sx, bounds[1] * sy, bounds[2] * sx, bounds[3] * sy)
    }
}
