package com.repdf.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class LineHeightSource { LONG_MODE, NEIGHBOR_MEAN, NEIGHBOR_FALLBACK, UNRESOLVED }

/**
 * One OCR line's ink-height observations. Geometry is in rendered-page pixels;
 * the Android OCR layer converts the resolved value back to page points.
 */
data class LineHeightObservation(
    val leftPx: Float,
    val rightPx: Float,
    val topPx: Float,
    val bottomPx: Float,
    val hanHeightsPx: List<Int> = emptyList(),
    val group: Int = 0,
) {
    val widthPx: Float get() = max(0f, rightPx - leftPx)
    val boxHeightPx: Float get() = max(1f, bottomPx - topPx)
}

data class LineHeightEstimate(
    val heightPx: Float?,
    val source: LineHeightSource,
    val sampleCount: Int = 0,
    val confidence: Float = 0f,
)

/**
 * Per-line glyph-height reference:
 *  - a full-width line with enough reliable Han samples uses the robust mode
 *    of its per-character ink heights;
 *  - a short / low-sample line takes the mean of nearby reliable lines of the
 *    same OCR text block and compatible style; one neighbour is enough;
 *  - unresolved lines leave the final fallback to PageAnalyzer's paragraph
 *    median of OCR line boxes.
 */
object LineHeightEstimator {
    const val LONG_LINE_FRACTION = 1f / 3f
    const val MIN_HAN_SAMPLES = 6
    private const val MIN_MODE_CONFIDENCE = 0.34f

    fun isHanHeightCandidate(c: Char): Boolean =
        c.code in 0x3400..0x4DBF ||
            c.code in 0x4E00..0x9FFF ||
            c.code in 0xF900..0xFAFF ||
            c.code in 0x20000..0x2FA1F && c.isHighSurrogate()

    fun estimate(observations: List<LineHeightObservation>, pageWidthPx: Float): List<LineHeightEstimate> {
        if (observations.isEmpty()) return emptyList()
        val widthThreshold = max(1f, pageWidthPx) * LONG_LINE_FRACTION
        val own = arrayOfNulls<Pair<Float, LineHeightEstimate>>(observations.size)
        for ((index, observation) in observations.withIndex()) {
            if (observation.widthPx < widthThreshold) continue
            val heights = observation.hanHeightsPx.filter {
                it >= 2 && it <= observation.boxHeightPx * 1.10f + 1f
            }
            if (heights.size < MIN_HAN_SAMPLES) continue
            val (mode, confidence) = robustMode(heights) ?: continue
            if (confidence < MIN_MODE_CONFIDENCE) continue
            own[index] = mode.toFloat() to LineHeightEstimate(
                heightPx = mode.toFloat(),
                source = LineHeightSource.LONG_MODE,
                sampleCount = heights.size,
                confidence = confidence,
            )
        }
        val result = ArrayList<LineHeightEstimate>(observations.size)
        for ((index, observation) in observations.withIndex()) {
            val measured = own[index]
            if (measured != null) {
                result.add(measured.second)
                continue
            }
            fun findNeighbor(direction: Int): Float? {
                var i = index + direction
                while (i in observations.indices) {
                    val candidateOwn = own[i]?.first
                    if (candidateOwn != null && compatible(observation, observations[i], sameGroupOnly = true)) {
                        return candidateOwn
                    }
                    i += direction
                }
                return null
            }
            var previous = findNeighbor(-1)
            var next = findNeighbor(1)
            if (previous == null && next == null) {
                // Fallback: a one-line OCR block still benefits from a nearby
                // same-style full line when geometry (not the model's block
                // grouping) is compatible.
                var i = index - 1
                while (i >= 0 && previous == null) {
                    val candidateOwn = own[i]?.first
                    if (candidateOwn != null && compatible(observation, observations[i], sameGroupOnly = false)) {
                        previous = candidateOwn
                    }
                    i--
                }
                i = index + 1
                while (i < observations.size && next == null) {
                    val candidateOwn = own[i]?.first
                    if (candidateOwn != null && compatible(observation, observations[i], sameGroupOnly = false)) {
                        next = candidateOwn
                    }
                    i++
                }
            }
            when {
                previous != null && next != null -> {
                    val tolerance = max(2f, 0.18f * max(previous, next))
                    if (abs(previous - next) <= tolerance) {
                        result.add(
                            LineHeightEstimate(
                                heightPx = (previous + next) / 2f,
                                source = LineHeightSource.NEIGHBOR_MEAN,
                                sampleCount = 2,
                                confidence = 1f - abs(previous - next) / max(previous, next),
                            ),
                        )
                    } else {
                        val choosePrevious = abs(previous - observation.boxHeightPx) <=
                            abs(next - observation.boxHeightPx)
                        result.add(
                            LineHeightEstimate(
                                heightPx = if (choosePrevious) previous else next,
                                source = LineHeightSource.NEIGHBOR_FALLBACK,
                                sampleCount = 2,
                                confidence = 0.5f,
                            ),
                        )
                    }
                }
                previous != null -> result.add(
                    LineHeightEstimate(previous, LineHeightSource.NEIGHBOR_FALLBACK, 1, 0.7f),
                )
                next != null -> result.add(
                    LineHeightEstimate(next, LineHeightSource.NEIGHBOR_FALLBACK, 1, 0.7f),
                )
                else -> result.add(LineHeightEstimate(null, LineHeightSource.UNRESOLVED))
            }
        }
        return result
    }

    /**
     * Convert measured ink heights to the equivalent OCR-box reference used by
     * the renderer's existing target size. The page median ratio calibrates
     * fonts/anti-aliasing/OCR padding without copying noisy individual boxes.
     */
    fun lineBoxCalibration(
        observations: List<LineHeightObservation>,
        estimates: List<LineHeightEstimate>,
    ): Float? {
        val ratios = ArrayList<Float>()
        for (index in observations.indices) {
            val estimate = estimates.getOrNull(index) ?: continue
            if (estimate.source != LineHeightSource.LONG_MODE) continue
            val height = estimate.heightPx ?: continue
            val box = observations[index].boxHeightPx
            val ratio = height / box
            if (ratio.isFinite() && ratio in 0.20f..1.25f) ratios.add(ratio)
        }
        if (ratios.isEmpty()) return null
        ratios.sort()
        val mid = ratios.size / 2
        return if (ratios.size % 2 == 0) (ratios[mid - 1] + ratios[mid]) / 2f else ratios[mid]
    }

    /** Smoothed mode: neighbouring integer buckets share one-pixel edge jitter. */
    private fun robustMode(samples: List<Int>): Pair<Int, Float>? {
        if (samples.isEmpty()) return null
        val low = samples.min()
        val high = samples.max()
        val histogram = IntArray(high - low + 1)
        for (sample in samples) histogram[sample - low]++
        var bestHeight = low
        var bestScore = -1
        var bestExact = -1
        for (index in histogram.indices) {
            val exact = histogram[index]
            if (exact == 0) continue
            val left = if (index > 0) histogram[index - 1] else 0
            val right = if (index + 1 < histogram.size) histogram[index + 1] else 0
            val score = exact * 2 + left + right
            if (score > bestScore || score == bestScore && exact > bestExact) {
                bestScore = score
                bestExact = exact
                bestHeight = low + index
            }
        }
        if (bestScore <= 0) return null
        val margin = max(1, (bestHeight * 0.08f).roundToInt())
        var support = 0
        for (sample in samples) if (abs(sample - bestHeight) <= margin) support++
        return bestHeight to support.toFloat() / samples.size
    }

    private fun compatible(a: LineHeightObservation, b: LineHeightObservation, sameGroupOnly: Boolean): Boolean {
        if (sameGroupOnly && a.group != b.group) return false
        val maxBox = max(a.boxHeightPx, b.boxHeightPx)
        if (abs(a.boxHeightPx - b.boxHeightPx) > max(3f, maxBox * 0.24f)) return false
        val overlap = min(a.rightPx, b.rightPx) - max(a.leftPx, b.leftPx)
        val minWidth = min(a.widthPx, b.widthPx)
        return minWidth > 0f && overlap >= 0.45f * minWidth
    }
}
