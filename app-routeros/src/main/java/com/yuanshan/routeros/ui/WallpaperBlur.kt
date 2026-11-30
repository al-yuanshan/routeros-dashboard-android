package com.yuanshan.routeros.ui

/**
 * 滑动窗口盒式模糊，时间复杂度 O(W * H)，与模糊半径无关。
 * 边缘像素采用钳位重复（clamp-to-edge），与朴素实现逐像素一致。
 */
internal fun boxBlur(
    src: IntArray,
    dst: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    horizontal: Boolean,
) {
    if (width <= 0 || height <= 0 || radius <= 0) {
        src.copyInto(dst)
        return
    }
    val lines = if (horizontal) height else width
    val length = if (horizontal) width else height
    val windowSize = radius * 2 + 1

    for (line in 0 until lines) {
        val base = if (horizontal) line * width else line
        val stride = if (horizontal) 1 else width

        var rSum = 0
        var gSum = 0
        var bSum = 0
        for (k in -radius..radius) {
            val j = k.coerceIn(0, length - 1)
            val pixel = src[base + j * stride]
            rSum += (pixel ushr 16) and 0xFF
            gSum += (pixel ushr 8) and 0xFF
            bSum += pixel and 0xFF
        }

        for (i in 0 until length) {
            dst[base + i * stride] =
                (0xFF shl 24) or ((rSum / windowSize) shl 16) or ((gSum / windowSize) shl 8) or (bSum / windowSize)

            val outIdx = (i - radius).coerceIn(0, length - 1)
            val inIdx = (i + radius + 1).coerceIn(0, length - 1)
            val outPixel = src[base + outIdx * stride]
            val inPixel = src[base + inIdx * stride]
            rSum += ((inPixel ushr 16) and 0xFF) - ((outPixel ushr 16) and 0xFF)
            gSum += ((inPixel ushr 8) and 0xFF) - ((outPixel ushr 8) and 0xFF)
            bSum += (inPixel and 0xFF) - (outPixel and 0xFF)
        }
    }
}
