package com.repdf.core

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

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
}
