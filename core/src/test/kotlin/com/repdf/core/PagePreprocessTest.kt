package com.repdf.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class PagePreprocessTest {

    @Test
    fun `overlapping page rules use the first matching rule for each page`() {
        val first = PageRangeRule(
            id = 1, startPage = 2, endPage = 7, scope = PageScope.ODD,
            margins = CropMargins(topPercent = 3, bottomPercent = 4, leftPercent = 5, rightPercent = 6),
        )
        val second = PageRangeRule(
            id = 2, startPage = 1, endPage = 8,
            margins = CropMargins(topPercent = 10, bottomPercent = 10),
        )
        val settings = PagePreprocessSettings(rules = listOf(first, second))
        val appliedIds = (1..8).map { page -> settings.planFor(page)?.ruleId }
        assertEquals(listOf(2L, 2L, 1L, 2L, 1L, 2L, 1L, 2L), appliedIds)
        assertEquals(3, settings.planFor(3)?.margins?.topPercent)
        assertEquals(10, settings.planFor(4)?.margins?.topPercent)
    }

    @Test
    fun `even and all scopes filter by one based page number`() {
        val even = PageRangeRule(id = 7, startPage = 3, endPage = 6, scope = PageScope.EVEN)
        val settings = PagePreprocessSettings(rules = listOf(even))
        assertNull(settings.planFor(3))
        assertEquals(7L, settings.planFor(4)?.ruleId)
        assertNull(settings.planFor(5))
        assertEquals(7L, settings.planFor(6)?.ruleId)
        assertFalse(even.matches(2))
    }

    @Test
    fun `first matching zero crop rule still wins over a later crop`() {
        val first = PageRangeRule(id = 1, startPage = 1, endPage = 3)
        val second = PageRangeRule(
            id = 2, startPage = 1, endPage = 3,
            margins = CropMargins(leftPercent = 12),
        )
        val settings = PagePreprocessSettings(rules = listOf(first, second))
        val plan = settings.planFor(2)!!
        assertEquals(1L, plan.ruleId)
        assertFalse(plan.hasCrop)
        assertFalse(plan.changesImage)
    }

    @Test
    fun `binarization can run without a range rule and defaults to disabled`() {
        val off = PagePreprocessSettings()
        assertNull(off.planFor(1))
        val on = PagePreprocessSettings(
            binarization = BinarizationConfig(enabled = true, threshold = 999, minSpecklePixels = -4),
        )
        val plan = on.planFor(3)!!
        assertNull(plan.ruleId)
        assertEquals(255, plan.threshold)
        assertEquals(0, plan.minSpecklePixels)
        assertTrue(plan.changesImage)
    }

    @Test
    fun `percentage margins resolve to pixel crop with off by one rounding`() {
        val crop = CropMargins(topPercent = 10, bottomPercent = 20, leftPercent = 5, rightPercent = 15)
            .toPixelCrop(1000, 2000)
        assertEquals(PixelCrop(left = 50, top = 200, right = 850, bottom = 1600), crop)
        // Extreme margins never invert or produce an empty crop.
        val safe = CropMargins(95, 95, 95, 95).toPixelCrop(10, 10)
        assertTrue(safe.width >= 1 && safe.height >= 1)
        assertTrue(safe.left >= 0 && safe.top >= 0 && safe.right <= 10 && safe.bottom <= 10)
    }

    @Test
    fun `margins accept the full zero to one hundred percent range and retain one pixel`() {
        val leftOnly = CropMargins(leftPercent = 100).toPixelCrop(100, 50)
        assertEquals(PixelCrop(left = 99, top = 0, right = 100, bottom = 50), leftOnly)
        val topOnly = CropMargins(topPercent = 100).toPixelCrop(100, 50)
        assertEquals(PixelCrop(left = 0, top = 49, right = 100, bottom = 50), topOnly)
        val conflicting = CropMargins(topPercent = 100, bottomPercent = 100, leftPercent = 100, rightPercent = 100)
            .toPixelCrop(100, 50)
        assertEquals(1, conflicting.width)
        assertEquals(1, conflicting.height)
        assertTrue(conflicting.left >= 0 && conflicting.top >= 0)
        assertTrue(conflicting.right <= 100 && conflicting.bottom <= 50)
    }

    @Test
    fun `remove rule wins before later rules and binarization and never changes pixels`() {
        val remove = PageRangeRule(
            id = 11, startPage = 2, endPage = 6, scope = PageScope.EVEN,
            action = PageRangeAction.REMOVE, margins = CropMargins(topPercent = 100),
        )
        val later = PageRangeRule(id = 12, startPage = 1, endPage = 8)
        val settings = PagePreprocessSettings(
            rules = listOf(remove, later),
            binarization = BinarizationConfig(enabled = true),
        )
        assertFalse(settings.planFor(1)!!.removePage)
        val removed = settings.planFor(4)!!
        assertEquals(11L, removed.ruleId)
        assertTrue(removed.removePage)
        assertFalse(removed.hasCrop)
        assertFalse(removed.changesImage)
        assertEquals(12L, settings.planFor(3)!!.ruleId)
        assertFalse(settings.planFor(3)!!.removePage)
    }

    @Test
    fun `standard PDF defaults to source text and can opt into rendered image processing`() {
        assertEquals(StandardPdfMode.SOURCE_TEXT, PagePreprocessSettings().standardPdfMode)
        assertEquals(
            StandardPdfMode.RENDERED_IMAGE,
            PagePreprocessSettings(standardPdfMode = StandardPdfMode.RENDERED_IMAGE).standardPdfMode,
        )
        assertEquals(GlyphDisplayMode.ORIGINAL_IMAGE, GlyphDisplayMode.entries.first())
    }

    @Test
    fun `binary threshold separates ink from paper and removes small components`() {
        // 9x5 image: one 4-pixel component, one isolated 1-pixel speck, one 5-pixel bar.
        val luma = IntArray(9 * 5) { 230 }
        fun set(x: Int, y: Int, value: Int) { luma[y * 9 + x] = value }
        // 2x2 ink block: 4 pixels.
        for (y in 0..1) for (x in 0..0) set(x, y, 40)
        set(1, 0, 35); set(1, 1, 40)
        // Single isolated dark pixel.
        set(4, 3, 10)
        // Five pixels in a row.
        for (x in 4..8) set(x, 0, 100)
        val masked = BinaryFilter.inkMask(luma, 9, 5, threshold = 160, minSpecklePixels = 4)
        assertEquals(4 + 5, masked.count { it })
        assertTrue(masked[0] && masked[1] && masked[9] && masked[10])
        assertFalse(masked[3 * 9 + 4]) // 1px speck removed
        assertTrue(masked[4] && masked[5] && masked[8]) // 5px bar retained
    }

    @Test
    fun `speckle filter uses eight connectivity and strict threshold`() {
        // Two diagonal ink pixels are one 8-connected component of area 2.
        val luma = intArrayOf(
            10, 250, 250,
            250, 10, 250,
            250, 250, 250,
        )
        val keepTwo = BinaryFilter.inkMask(luma, 3, 3, threshold = 128, minSpecklePixels = 2)
        assertEquals(2, keepTwo.count { it })
        val dropBelowThree = BinaryFilter.inkMask(luma, 3, 3, threshold = 128, minSpecklePixels = 3)
        assertEquals(0, dropBelowThree.count { it })
        val noSpeckleFilter = BinaryFilter.inkMask(luma, 3, 3, threshold = 128, minSpecklePixels = 1)
        assertArrayEquals(BooleanArray(9) { it == 0 || it == 4 }, noSpeckleFilter)
    }

    @Test
    fun `rotation settings come from the winning rule within plus minus 45 degrees`() {
        val first = PageRangeRule(
            id = 1, startPage = 1, endPage = 2, scope = PageScope.ODD,
            rotation = RotationCorrection(RotationCorrectionMode.MANUAL, 12.5f),
        )
        val second = PageRangeRule(
            id = 2, startPage = 1, endPage = 2,
            rotation = RotationCorrection(RotationCorrectionMode.AUTO, manualDegrees = 45f),
        )
        val settings = PagePreprocessSettings(rules = listOf(first, second))
        assertEquals(RotationCorrectionMode.MANUAL, settings.planFor(1)?.rotation?.mode)
        assertEquals(12.5f, settings.planFor(1)?.rotation?.manualDegrees)
        assertEquals(RotationCorrectionMode.AUTO, settings.planFor(2)?.rotation?.mode)
        assertTrue(settings.planFor(2)!!.changesImage)
        assertFalse(RotationCorrection(manualDegrees = 50f).normalizedManualDegrees > 45f)
        assertEquals(-45f, RotationCorrection(manualDegrees = -60f).normalizedManualDegrees)
        assertFalse(RotationCorrection(RotationCorrectionMode.MANUAL, 0f).isActive)
        assertTrue(RotationCorrection(RotationCorrectionMode.MANUAL, -0.2f).isActive)
        assertNull(PagePreprocessSettings().planFor(1))
    }

    @Test
    fun `skew estimator leaves upright page at zero`() {
        val page = syntheticTextPage(angle = 0f)
        assertEquals(0f, SkewEstimator.estimate(page.luma, page.width, page.height), 0.3f)
    }

    @Test
    fun `skew estimator returns signed correction for clockwise and counterclockwise tilt`() {
        val clockwise = syntheticTextPage(angle = 8f)
        val correction = SkewEstimator.estimate(clockwise.luma, clockwise.width, clockwise.height)
        assertEquals(-8f, correction, 1.2f)
        val counterClockwise = syntheticTextPage(angle = -6f)
        val opposite = SkewEstimator.estimate(counterClockwise.luma, counterClockwise.width, counterClockwise.height)
        assertEquals(6f, opposite, 1.2f)
        assertTrue(SkewEstimator.estimate(clockwise.luma.take(100).toIntArray(), 10, 10) == 0f)
    }

    private data class SyntheticPage(val luma: IntArray, val width: Int, val height: Int)

    /**
     * Draws rows of word-like dark blocks then rotates the raster clockwise by
     * [angle] degrees using an inverse mapping. A correction of -angle should
     * make baselines horizontal again.
     */
    private fun syntheticTextPage(angle: Float, width: Int = 300, height: Int = 220): SyntheticPage {
        val luma = IntArray(width * height) { 235 }
        val s = sin(Math.toRadians(angle.toDouble())).toFloat()
        val c = cos(Math.toRadians(angle.toDouble())).toFloat()
        for (y in 0 until height) for (x in 0 until width) {
            val dx = x - width / 2f
            val dy = y - height / 2f
            // Inverse of clockwise forward rotation: source coords of this pixel.
            val sx = (c * dx + s * dy + width / 2f).roundToInt()
            val sy = (-s * dx + c * dy + height / 2f).roundToInt()
            if (sx !in 12 until width - 12 || sy !in 0 until height) continue
            val textRow = sy % 26
            val inGlyphRow = textRow in 5..16
            val columnBlock = (sx - 12) % 46
            val inWord = sx in 12 until width - 12 && columnBlock < 32
            if (inGlyphRow && inWord && (sx / 3 + textRow) % 4 != 0) luma[y * width + x] = 25
        }
        return SyntheticPage(luma, width, height)
    }
}
