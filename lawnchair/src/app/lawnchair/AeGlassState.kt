package app.lawnchair

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.exp
import kotlin.math.roundToInt

internal object AeGlassState {
    var status = "Матовое стекло · недоступен слой обоев"

    // A Gaussian with sigma 10 design pixels, sampled at 1/5 design resolution.
    // Work on a worker thread once per capture, never in the animation loop.
    fun blur(source: Bitmap): Bitmap {
        val width = 180
        val height = (source.height * width.toFloat() / source.width).roundToInt().coerceAtLeast(1)
        val half = Bitmap.createScaledBitmap(source, width * 2, height * 2, true)
        val small = Bitmap.createScaledBitmap(half, width, height, true)
        val pixels = IntArray(width * height)
        val temp = IntArray(pixels.size)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        val weights = FloatArray(13) { val d = it - 6; exp(-d * d / 8f) }
        val sum = weights.sum()
        for (i in weights.indices) weights[i] /= sum

        fun pass(input: IntArray, output: IntArray, columns: Int, rows: Int) {
            for (row in 0 until rows) {
                for (col in 0 until columns) {
                    var r = 0f
                    var g = 0f
                    var b = 0f
                    for (i in weights.indices) {
                        val color = input[row * columns + (col + i - 6).coerceIn(0, columns - 1)]
                        r += Color.red(color) * weights[i]
                        g += Color.green(color) * weights[i]
                        b += Color.blue(color) * weights[i]
                    }
                    output[col * rows + row] = Color.rgb(r.roundToInt(), g.roundToInt(), b.roundToInt())
                }
            }
        }
        pass(pixels, temp, width, height)
        pass(temp, pixels, height, width)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
