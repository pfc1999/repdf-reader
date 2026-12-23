package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InkGeometryTest {
    private val width = 120
    private val height = 50
    private val background = 240
    private val ink = 20
    private val threshold = 128

    private fun blank(): IntArray = IntArray(width * height) { background }
    private fun IntArray.dark(x: Int, y: Int) { this[y * width + x] = ink }
    private fun IntArray.rect(x0: Int, y0: Int, x1: Int, y1: Int) {
        for (y in y0 until y1) for (x in x0 until x1) dark(x, y)
    }

    @Test
    fun `underline rule is kept in pixels but excluded from glyph column splitting`() {
        val luma = blank()
        luma.rect(10, 14, 14, 29) // first stem
        luma.rect(26, 14, 30, 29) // second stem, separate without underline
        luma.rect(8, 31, 33, 33) // decorative underline through both stems/gap
        val lineTop = 10
        val lineBottom = 34
        val plain = InkGeometry.columnInkCounts(
            luma, width, 5, lineTop, 40, lineBottom, threshold, excludeHorizontalRules = false,
        )
        val filtered = InkGeometry.columnInkCounts(
            luma, width, 5, lineTop, 40, lineBottom, threshold, excludeHorizontalRules = true,
        )
        assertTrue(plain[20 - 5] > 0, "underline fills the gap before filtering")
        assertEquals(0, filtered[20 - 5], "gap remains a gap after removing the rule row")
        assertTrue(filtered[10 - 5] > 0, "actual glyph columns survive")
        assertTrue(filtered[26 - 5] > 0)
    }

    @Test
    fun `vertical bounds include underline and raised and lowered letters outside line box`() {
        val luma = blank()
        luma.rect(10, 14, 14, 29) // body glyph
        luma.rect(8, 33, 33, 34) // underline outside OCR line bottom (30)
        luma.rect(50, 5, 57, 9) // raised superscript top above OCR line top (10)
        luma.rect(70, 32, 76, 36) // lowered subscript below OCR line bottom (30)
        fun bounds(x0: Int, x1: Int): VerticalInkBounds = InkGeometry.extendVerticalBounds(
            luma, width, height, threshold, x0, x1, 10, 30,
            maxExtension = InkGeometry.maxVerticalExtension(20),
            gapTolerance = InkGeometry.verticalGapTolerance(20),
        )
        val underline = bounds(10, 30)
        assertEquals(10, underline.top)
        assertEquals(34, underline.bottom, "underline rows through 33 stay inside the crop")
        val raised = bounds(50, 57)
        assertEquals(5, raised.top, "raised glyph remains above the line box")
        val lowered = bounds(70, 76)
        assertEquals(36, lowered.bottom, "lowered glyph descent is retained")
        assertEquals(10, lowered.top)
    }
}
