package com.repdf.app.render

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Turns a cropped text bitmap (scanned paper or rendered outline text) into
 * transparent RGBA ink. The background tone is estimated from the crop itself,
 * then a smoothstep alpha suppresses paper grain and light bleed-through from
 * the reverse side of a scanned page. Colored ink (e.g. orange headings) is
 * preserved because the ink test uses the darkest channel.
 */
object InkMatte {

    fun apply(src: Bitmap, invert: Boolean = false): Bitmap {
        val width = src.width
        val height = src.height
        if (width <= 0 || height <= 0) return src
        val pixels = IntArray(width * height)
        src.getPixels(pixels, 0, width, 0, 0, width, height)

        val histogram = IntArray(256)
        var brightCount = 0
        for (p in pixels) {
            val r = (p ushr 16) and 0xff
            val g = (p ushr 8) and 0xff
            val b = p and 0xff
            val lum = (r * 77 + g * 150 + b * 29) ushr 8
            if (lum >= 90) {
                histogram[lum]++
                brightCount++
            }
        }
        if (brightCount == 0) return if (invert) invertBitmap(src) else src

        var background = 255
        var best = 0
        for (l in 255 downTo 90) {
            if (histogram[l] > best) {
                best = histogram[l]
                background = l
            }
        }
        val bg = background.toFloat()
        // A mostly dark crop is not a paper crop; leave it untouched.
        if (bg < 110f) return if (invert) invertBitmap(src) else src

        val denominator = max(1f, bg - 30f)
        val out = IntArray(pixels.size)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p ushr 16) and 0xff
            val g = (p ushr 8) and 0xff
            val b = p and 0xff
            val darkest = min(r, min(g, b))
            val raw = ((bg - darkest) / denominator).coerceIn(0f, 1f)
            val t = ((raw - 0.28f) / 0.55f).coerceIn(0f, 1f)
            val alpha = (t * t * (3f - 2f * t) * 255f).roundToInt()
            val rr = if (invert) 255 - r else r
            val gg = if (invert) 255 - g else g
            val bb = if (invert) 255 - b else b
            out[i] = (alpha shl 24) or (rr shl 16) or (gg shl 8) or bb
        }
        return Bitmap.createBitmap(out, width, height, Bitmap.Config.ARGB_8888)
    }

    private fun invertBitmap(src: Bitmap): Bitmap {
        val width = src.width
        val height = src.height
        val pixels = IntArray(width * height)
        src.getPixels(pixels, 0, width, 0, 0, width, height)
        for (i in pixels.indices) {
            val p = pixels[i]
            val a = (p ushr 24) and 0xff
            val r = 255 - ((p ushr 16) and 0xff)
            val g = 255 - ((p ushr 8) and 0xff)
            val b = 255 - (p and 0xff)
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}
