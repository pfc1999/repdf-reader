package com.repdf.app.render

import android.graphics.Bitmap
import com.repdf.core.BinaryFilter
import com.repdf.core.PageProcessPlan
import com.repdf.core.toPixelCrop

/**
 * Applies the per-page crop and optional global-threshold binarization to a
 * rendered PDF bitmap. All coordinates used by OCR/layout after this point
 * are relative to the returned bitmap, so preview and analysis are pixel-for-
 * pixel the same processing path.
 */
object PageImageProcessor {

    fun apply(raw: Bitmap, plan: PageProcessPlan?): Bitmap {
        if (plan == null || !plan.changesImage) return raw
        var current = raw
        if (plan.hasCrop) {
            val crop = plan.margins.toPixelCrop(raw.width, raw.height)
            if (crop.left != 0 || crop.top != 0 || crop.right != raw.width || crop.bottom != raw.height) {
                current = Bitmap.createBitmap(raw, crop.left, crop.top, crop.width, crop.height)
            }
        }
        if (!plan.binarize) return current

        val width = current.width
        val height = current.height
        if (width <= 0 || height <= 0) return current
        val pixels = IntArray(width * height)
        current.getPixels(pixels, 0, width, 0, 0, width, height)
        val luma = IntArray(pixels.size)
        for (index in pixels.indices) {
            val color = pixels[index]
            val r = (color ushr 16) and 0xff
            val g = (color ushr 8) and 0xff
            val b = color and 0xff
            luma[index] = (r * 299 + g * 587 + b * 114) / 1000
        }
        val ink = BinaryFilter.inkMask(
            luma = luma,
            width = width,
            height = height,
            threshold = plan.threshold,
            minSpecklePixels = plan.minSpecklePixels,
        )
        for (index in pixels.indices) {
            pixels[index] = if (ink[index]) BLACK else WHITE
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
}
