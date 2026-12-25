package io.github.nanomuse.hands

import kotlin.math.roundToInt

/** Bounds the image sent to the screen model without changing its aspect ratio. */
internal object HandsVisionImage {
    const val MAX_EDGE = 720
    const val JPEG_QUALITY = 50
    const val VOICE_MAX_EDGE = 576
    const val VOICE_JPEG_QUALITY = 42

    fun scaledSize(width: Int, height: Int, maxEdge: Int = MAX_EDGE): Pair<Int, Int> {
        require(width > 0 && height > 0 && maxEdge > 0)
        val longest = maxOf(width, height)
        if (longest <= maxEdge) return width to height
        val scale = maxEdge.toFloat() / longest
        return (width * scale).roundToInt().coerceAtLeast(1) to
            (height * scale).roundToInt().coerceAtLeast(1)
    }
}
