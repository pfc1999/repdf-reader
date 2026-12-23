package com.repdf.core

import kotlin.math.max
import kotlin.math.roundToInt

data class VerticalInkBounds(val top: Int, val bottom: Int)

/**
 * Pixel-level helpers for scanned text lines. Horizontal glyph segmentation
 * deliberately ignores long near-baseline ruler strokes (underlines), while
 * vertical crop bounds may extend beyond ML Kit's line box to keep raised /
 * lowered letters and underline ink instead of truncating them.
 */
object InkGeometry {

    fun columnInkCounts(
        luma: IntArray,
        bitmapWidth: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        threshold: Int,
        excludeHorizontalRules: Boolean = true,
    ): IntArray {
        val width = max(0, right - left)
        val counts = IntArray(width)
        if (width == 0 || bottom <= top) return counts
        val height = bottom - top
        val minRuleRun = max(8, (height * 0.85f).roundToInt())
        val ruleZoneTop = top + (height * 0.64f).roundToInt()
        for (y in top until bottom) {
            val row = y * bitmapWidth
            var run = 0
            var longest = 0
            var darkColumns = 0
            for (x in left until right) {
                if (luma[row + x] <= threshold) {
                    run++
                    darkColumns++
                } else {
                    if (run > longest) longest = run
                    run = 0
                }
            }
            if (run > longest) longest = run
            if (darkColumns == 0) continue
            if (excludeHorizontalRules && y >= ruleZoneTop && longest >= minRuleRun) {
                // A long horizontal rule near the baseline connects otherwise
                // separate glyph columns (underlined words). Keep it for the
                // crop pixels/vertical extent, but not for horizontal splits.
                continue
            }
            for (x in left until right) {
                if (luma[row + x] <= threshold) counts[x - left]++
            }
        }
        return counts
    }

    /**
     * Extend [lineTop,lineBottom) upward/downward only while ink in the token's
     * columns remains adjacent (allowing a small blank gap for an underline or
     * separated superscript) to the original OCR line box. The extension is
     * bounded so a neighboring text line is not pulled into the crop.
     */
    fun extendVerticalBounds(
        luma: IntArray,
        bitmapWidth: Int,
        bitmapHeight: Int,
        threshold: Int,
        left: Int,
        right: Int,
        lineTop: Int,
        lineBottom: Int,
        maxExtension: Int,
        gapTolerance: Int,
    ): VerticalInkBounds {
        val x0 = left.coerceIn(0, max(0, bitmapWidth - 1))
        val x1 = right.coerceIn(x0 + 1, bitmapWidth)
        var top = lineTop
        var bottom = lineBottom
        fun rowHasInk(y: Int): Boolean {
            val row = y * bitmapWidth
            for (x in x0 until x1) {
                if (luma[row + x] <= threshold) return true
            }
            return false
        }
        var blank = 0
        var y = lineTop - 1
        while (y >= 0 && lineTop - y <= maxExtension && blank <= gapTolerance) {
            if (rowHasInk(y)) {
                top = y
                blank = 0
            } else {
                blank++
            }
            y--
        }
        blank = 0
        y = lineBottom
        while (y < bitmapHeight && y - lineBottom < maxExtension && blank <= gapTolerance) {
            if (rowHasInk(y)) {
                bottom = y + 1
                blank = 0
            } else {
                blank++
            }
            y++
        }
        return VerticalInkBounds(top, bottom)
    }

    fun maxVerticalExtension(lineHeight: Int): Int = max(3, (lineHeight * 0.38f).roundToInt())

    fun verticalGapTolerance(lineHeight: Int): Int = max(2, (lineHeight * 0.16f).roundToInt())
}
