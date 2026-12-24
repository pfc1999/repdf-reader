package com.repdf.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.abs
import kotlin.math.roundToInt
import java.io.Serializable

/** Which page numbers of a range a crop rule applies to (page numbers are 1-based). */
enum class PageScope { ALL, ODD, EVEN }

/** What a matched range does to its pages. First matching rule still owns the page. */
enum class PageRangeAction { PROCESS, REMOVE }

/** How native-text standard PDF pages are handled by analysis. */
enum class StandardPdfMode { SOURCE_TEXT, RENDERED_IMAGE }

/** Which page pixels are used for scanned/OCR glyph-crop concatenation in the reader. */
enum class GlyphDisplayMode { ORIGINAL_IMAGE, BINARY }

/** Crop margins as integer percentages (0..100) of the rendered page size. */
data class CropMargins(
    val topPercent: Int = 0,
    val bottomPercent: Int = 0,
    val leftPercent: Int = 0,
    val rightPercent: Int = 0,
) : Serializable

enum class RotationCorrectionMode { OFF, AUTO, MANUAL }

/**
 * Page deskew settings attached to a crop range. Positive manual degrees
 * rotate clockwise (Android Canvas convention); AUTO estimates the correction
 * needed inside -45..45 degrees.
 */
data class RotationCorrection(
    val mode: RotationCorrectionMode = RotationCorrectionMode.OFF,
    val manualDegrees: Float = 0f,
) : Serializable {
    val normalizedManualDegrees: Float
        get() = manualDegrees.coerceIn(-MAX_ANGLE, MAX_ANGLE)

    val isActive: Boolean
        get() = mode == RotationCorrectionMode.AUTO ||
            (mode == RotationCorrectionMode.MANUAL && abs(normalizedManualDegrees) >= 0.05f)

    companion object {
        const val MAX_ANGLE = 45f
    }
}

data class PageRangeRule(
    val id: Long,
    val startPage: Int,
    val endPage: Int,
    val scope: PageScope = PageScope.ALL,
    val margins: CropMargins = CropMargins(),
    val rotation: RotationCorrection = RotationCorrection(),
    val action: PageRangeAction = PageRangeAction.PROCESS,
) : Serializable {
    fun matches(pageNumber: Int): Boolean {
        if (pageNumber < min(startPage, endPage) || pageNumber > max(startPage, endPage)) return false
        return when (scope) {
            PageScope.ALL -> true
            PageScope.ODD -> pageNumber % 2 == 1
            PageScope.EVEN -> pageNumber % 2 == 0
        }
    }
}

data class BinarizationConfig(
    val enabled: Boolean = false,
    /** Pixels with luminance <= threshold become black ink. */
    val threshold: Int = 200,
    /** Ink components with fewer pixels than this are cleared as isolated speckles. */
    val minSpecklePixels: Int = 4,
) : Serializable

data class PagePreprocessSettings(
    val rules: List<PageRangeRule> = emptyList(),
    val binarization: BinarizationConfig = BinarizationConfig(),
    val standardPdfMode: StandardPdfMode = StandardPdfMode.SOURCE_TEXT,
) : Serializable

/** Resolved settings for one page after first-matching-rule precedence. */
data class PageProcessPlan(
    val ruleId: Long?,
    val margins: CropMargins,
    val binarize: Boolean,
    val threshold: Int,
    val minSpecklePixels: Int,
    val rotation: RotationCorrection = RotationCorrection(),
    val removePage: Boolean = false,
) {
    val hasCrop: Boolean
        get() = margins.topPercent > 0 || margins.bottomPercent > 0 ||
            margins.leftPercent > 0 || margins.rightPercent > 0

    val changesImage: Boolean
        get() = !removePage && (hasCrop || binarize || rotation.isActive)
}

/**
 * Rules are evaluated in the order they were added. The first matching rule
 * owns the page; later overlapping rules are ignored for that page.
 * Binarization is an independent global option and can be enabled even when
 * no crop range matches.
 */
fun PagePreprocessSettings.planFor(pageNumber: Int): PageProcessPlan? {
    val rule = rules.firstOrNull { it.matches(pageNumber) }
    val bin = binarization
    if (rule?.action == PageRangeAction.REMOVE) {
        return PageProcessPlan(
            ruleId = rule.id,
            margins = CropMargins(),
            binarize = false,
            threshold = bin.threshold.coerceIn(0, 255),
            minSpecklePixels = bin.minSpecklePixels.coerceAtLeast(0),
            removePage = true,
        )
    }
    if (rule == null && !bin.enabled) return null
    return PageProcessPlan(
        ruleId = rule?.id,
        margins = rule?.margins ?: CropMargins(),
        binarize = bin.enabled,
        threshold = bin.threshold.coerceIn(0, 255),
        minSpecklePixels = bin.minSpecklePixels.coerceAtLeast(0),
        rotation = rule?.rotation ?: RotationCorrection(),
    )
}

data class PixelCrop(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** Resolve percentage margins to an in-bounds pixel crop; at least a 1x1 page remains. */
fun CropMargins.toPixelCrop(width: Int, height: Int): PixelCrop {
    val left = (width * leftPercent.coerceIn(0, 100) / 100f).roundToInt().coerceIn(0, max(0, width - 1))
    val right = width - (width * rightPercent.coerceIn(0, 100) / 100f).roundToInt().coerceIn(0, max(0, width - 1))
    val top = (height * topPercent.coerceIn(0, 100) / 100f).roundToInt().coerceIn(0, max(0, height - 1))
    val bottom = height - (height * bottomPercent.coerceIn(0, 100) / 100f).roundToInt().coerceIn(0, max(0, height - 1))
    val safeLeft = left.coerceAtMost(max(0, right - 1))
    val safeTop = top.coerceAtMost(max(0, bottom - 1))
    return PixelCrop(safeLeft, safeTop, max(safeLeft + 1, right), max(safeTop + 1, bottom))
}

/**
 * Pure thresholding and connected-speckle removal, kept free of Android types
 * so it can be exercised by fast JVM tests.
 */
object BinaryFilter {
    /**
     * @param luma luminance values 0..255, row-major.
     * @return true for black ink, false for white paper.
     * Speckle size uses 8-connected components; a component is removed when
     * its pixel count is strictly smaller than [minSpecklePixels].
     */
    fun inkMask(luma: IntArray, width: Int, height: Int, threshold: Int, minSpecklePixels: Int): BooleanArray {
        require(width >= 0 && height >= 0 && luma.size >= width * height) { "invalid image dimensions" }
        val count = width * height
        val limit = threshold.coerceIn(0, 255)
        val ink = BooleanArray(count) { index -> luma[index] <= limit }
        val minimumArea = minSpecklePixels.coerceAtLeast(1)
        if (minimumArea <= 1 || width == 0 || height == 0) return ink

        val visited = BooleanArray(count)
        val members = IntArray(count)
        for (seed in 0 until count) {
            if (!ink[seed] || visited[seed]) continue
            var head = 0
            var tail = 0
            visited[seed] = true
            members[tail++] = seed
            while (head < tail) {
                val current = members[head++]
                val x = current % width
                val y = current / width
                val y0 = max(0, y - 1)
                val y1 = min(height - 1, y + 1)
                val x0 = max(0, x - 1)
                val x1 = min(width - 1, x + 1)
                for (ny in y0..y1) {
                    val row = ny * width
                    for (nx in x0..x1) {
                        val neighbour = row + nx
                        if (!visited[neighbour] && ink[neighbour]) {
                            visited[neighbour] = true
                            members[tail++] = neighbour
                        }
                    }
                }
            }
            if (tail < minimumArea) {
                for (i in 0 until tail) ink[members[i]] = false
            }
        }
        return ink
    }
}
