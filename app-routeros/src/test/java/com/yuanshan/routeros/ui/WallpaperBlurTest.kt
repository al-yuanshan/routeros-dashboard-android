package com.yuanshan.routeros.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Test
import kotlin.random.Random

class WallpaperBlurTest {

    @Test
    fun boxBlur_matchesNaiveReference_acrossSizesAndDirections() {
        val sizes = listOf(1 to 1, 3 to 5, 25 to 17)
        val radius = 6
        val random = Random(42)

        for ((width, height) in sizes) {
            val src = IntArray(width * height) {
                val r = random.nextInt(256)
                val g = random.nextInt(256)
                val b = random.nextInt(256)
                (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }

            for (horizontal in listOf(true, false)) {
                val expected = IntArray(src.size)
                naiveBoxBlur(src, expected, width, height, radius, horizontal)

                val actual = IntArray(src.size)
                boxBlur(src, actual, width, height, radius, horizontal)

                assertArrayEquals(
                    "Mismatch for ${width}x$height horizontal=$horizontal",
                    expected,
                    actual,
                )
            }
        }
    }

    @Test
    fun boxBlur_preservesUniformColor() {
        val color = (0xFF shl 24) or (123 shl 16) or (45 shl 8) or 210
        val src = IntArray(12 * 8) { color }
        val tmp = IntArray(src.size)
        val dst = IntArray(src.size)

        boxBlur(src, tmp, 12, 8, radius = 6, horizontal = true)
        boxBlur(tmp, dst, 12, 8, radius = 6, horizontal = false)

        assertArrayEquals(src, dst)
    }

    private fun naiveBoxBlur(
        src: IntArray,
        dst: IntArray,
        width: Int,
        height: Int,
        radius: Int,
        horizontal: Boolean,
    ) {
        val lines = if (horizontal) height else width
        val length = if (horizontal) width else height
        for (line in 0 until lines) {
            for (i in 0 until length) {
                var r = 0
                var g = 0
                var b = 0
                var count = 0
                for (k in -radius..radius) {
                    val j = (i + k).coerceIn(0, length - 1)
                    val pixel = if (horizontal) src[line * width + j] else src[j * width + line]
                    r += (pixel ushr 16) and 0xFF
                    g += (pixel ushr 8) and 0xFF
                    b += pixel and 0xFF
                    count++
                }
                val out = (0xFF shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
                if (horizontal) dst[line * width + i] = out else dst[i * width + line] = out
            }
        }
    }
}
