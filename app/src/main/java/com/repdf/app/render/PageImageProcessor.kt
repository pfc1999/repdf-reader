package com.repdf.app.render

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import com.repdf.core.BinaryFilter
import com.repdf.core.PageProcessPlan
import com.repdf.core.RotationCorrectionMode
import com.repdf.core.SkewEstimator
import com.repdf.core.toPixelCrop
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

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
        if (plan.rotation.isActive) {
            val angle = when (plan.rotation.mode) {
                RotationCorrectionMode.MANUAL -> plan.rotation.normalizedManualDegrees
                RotationCorrectionMode.AUTO -> {
                    val detected = SkewEstimator.estimate(lumaOf(current), current.width, current.height)
                    Log.d("RepdfPreprocess", "auto deskew page=${plan.ruleId}: ${"%.2f".format(java.util.Locale.US, detected)} deg")
                    detected
                }
                RotationCorrectionMode.OFF -> 0f
            }
            if (abs(angle) >= 0.05f) current = rotate(current, angle)
        }
        if (plan.hasCrop) {
            val crop = plan.margins.toPixelCrop(current.width, current.height)
            if (crop.left != 0 || crop.top != 0 || crop.right != current.width || crop.bottom != current.height) {
                current = Bitmap.createBitmap(current, crop.left, crop.top, crop.width, crop.height)
            }
        }
        if (!plan.binarize) return current

        val width = current.width
        val height = current.height
        if (width <= 0 || height <= 0) return current
        val luma = lumaOf(current)
        val ink = BinaryFilter.inkMask(
            luma = luma,
            width = width,
            height = height,
            threshold = plan.threshold,
            minSpecklePixels = plan.minSpecklePixels,
        )
        val pixels = IntArray(width * height) { index -> if (ink[index]) BLACK else WHITE }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    /**
     * Rotate clockwise by [degrees] around the page centre and expand the
     * canvas so no corner of the source is lost. Exposed white corners are
     * deliberate so a following percentage crop can still trim them.
     */
    private fun rotate(src: Bitmap, degrees: Float): Bitmap {
        val width = src.width.toFloat()
        val height = src.height.toFloat()
        val radians = Math.toRadians(degrees.toDouble())
        val c = cos(radians).toFloat()
        val s = sin(radians).toFloat()
        val outWidth = ceil(abs(width * c) + abs(height * s)).toInt().coerceAtLeast(1)
        val outHeight = ceil(abs(width * s) + abs(height * c)).toInt().coerceAtLeast(1)
        val output = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.drawColor(Color.WHITE)
        val matrix = Matrix()
        matrix.postTranslate(-width / 2f, -height / 2f)
        matrix.postRotate(degrees)
        matrix.postTranslate(outWidth / 2f, outHeight / 2f)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(src, matrix, paint)
        return output
    }

    private fun lumaOf(bitmap: Bitmap): IntArray {
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        for (index in pixels.indices) {
            val color = pixels[index]
            val r = (color ushr 16) and 0xff
            val g = (color ushr 8) and 0xff
            val b = color and 0xff
            pixels[index] = (r * 299 + g * 587 + b * 114) / 1000
        }
        return pixels
    }

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
}
