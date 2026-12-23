package com.repdf.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Estimates a page deskew angle within ±45° from horizontal projection
 * sharpness of dark ink pixels. The returned value is the signed clockwise
 * correction to pass to Canvas/Matrix rotation, so a page photographed
 * clockwise gets a negative angle and vice versa.
 *
 * This is a small, dependency-free estimator intended for text pages. It is
 * deliberately run on a sampled copy; callers render/composite at full quality
 * with the returned angle on the real bitmap.
 */
object SkewEstimator {
    const val DEFAULT_MAX_ANGLE = 45f

    fun estimate(
        luma: IntArray,
        width: Int,
        height: Int,
        maxAngle: Float = DEFAULT_MAX_ANGLE,
    ): Float {
        if (width < 24 || height < 24 || luma.size < width * height) return 0f
        val limit = maxAngle.coerceIn(0.5f, 45f)
        val threshold = otsu(luma, width, height)
        if (threshold <= 0) return 0f

        val area = width.toDouble() * height.toDouble()
        val stride = ceil(sqrt(area / 150000.0)).toInt().coerceAtLeast(1)
        val gridWidth = (width + stride - 1) / stride
        val gridHeight = (height + stride - 1) / stride
        val xs = FloatArray(gridWidth * gridHeight)
        val ys = FloatArray(gridWidth * gridHeight)
        var count = 0
        val halfW = width / 2f
        val halfH = height / 2f
        var y = stride / 2
        while (y < height) {
            val row = y * width
            var x = stride / 2
            while (x < width) {
                if (luma[row + x] <= threshold) {
                    xs[count] = x - halfW
                    ys[count] = y - halfH
                    count++
                }
                x += stride
            }
            y += stride
        }
        if (count < 32) return 0f

        val histSize = 2 * (width + height) + 8
        val offset = width + height
        val histogram = IntArray(histSize)

        fun score(angle: Float): Double {
            val radians = Math.toRadians(angle.toDouble())
            val s = sin(radians).toFloat()
            val c = cos(radians).toFloat()
            histogram.fill(0)
            for (index in 0 until count) {
                val projected = s * xs[index] + c * ys[index]
                val bin = (projected + offset).roundToInt()
                if (bin in 0 until histSize) histogram[bin]++
            }
            var sum = 0.0
            for (bin in histogram) {
                if (bin > 1) sum += bin.toDouble() * bin
            }
            return sum
        }

        var bestAngle = 0f
        var bestScore = score(0f)
        val zeroScore = bestScore
        var angle = -limit
        while (angle <= limit + 0.001f) {
            val value = score(angle)
            if (value > bestScore) {
                bestScore = value
                bestAngle = angle
            }
            angle += 1f
        }

        // Two refinement passes: quarter degrees around the coarse winner,
        // then five-hundredths of a degree for a stable crop.
        var center = bestAngle
        for (step in listOf(0.25f, 0.05f)) {
            var fineAngle = center - step * 5
            val fineEnd = center + step * 5
            while (fineAngle <= fineEnd + 0.0001f) {
                val candidate = fineAngle.coerceIn(-limit, limit)
                val value = score(candidate)
                if (value > bestScore) {
                    bestScore = value
                    bestAngle = candidate
                }
                fineAngle += step
            }
            center = bestAngle
        }
        // Ignore sub-visible jitter on already straight pages.
        if (abs(bestAngle) < 0.12f || bestScore <= zeroScore * 1.01) return 0f
        return bestAngle.coerceIn(-limit, limit)
    }

    private fun otsu(luma: IntArray, width: Int, height: Int): Int {
        val histogram = IntArray(256)
        val step = ((width.toLong() * height / 800000L).coerceAtLeast(1L)).toInt()
        var total = 0
        var index = 0
        val count = width * height
        while (index < count) {
            histogram[luma[index].coerceIn(0, 255)]++
            total++
            index += step
        }
        if (total == 0) return 0
        var sum = 0.0
        for (level in 0..255) sum += level.toDouble() * histogram[level]
        var weightBackground = 0
        var sumBackground = 0.0
        var bestVariance = -1.0
        var bestThreshold = -1
        for (level in 0..255) {
            weightBackground += histogram[level]
            if (weightBackground == 0) continue
            val weightForeground = total - weightBackground
            if (weightForeground == 0) break
            sumBackground += level.toDouble() * histogram[level]
            val meanBackground = sumBackground / weightBackground
            val meanForeground = (sum - sumBackground) / weightForeground
            val delta = meanBackground - meanForeground
            val between = weightBackground.toDouble() * weightForeground * delta * delta
            if (between > bestVariance) {
                bestVariance = between
                bestThreshold = level
            }
        }
        return if (bestVariance > 0.0 && bestThreshold in 1..251) bestThreshold else 0
    }
}
