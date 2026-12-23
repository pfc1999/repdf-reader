package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LineHeightEstimatorTest {
    private fun obs(
        left: Float,
        right: Float,
        top: Float,
        bottom: Float,
        heights: List<Int> = emptyList(),
        group: Int = 0,
    ) = LineHeightObservation(left, right, top, bottom, heights, group)

    @Test
    fun `full line uses smoothed mode of Han ink heights and rejects small outliers`() {
        val observation = obs(
            50f, 350f, 100f, 124f,
            heights = listOf(20, 20, 20, 20, 21, 22, 8, 42),
        )
        val result = LineHeightEstimator.estimate(listOf(observation), pageWidthPx = 600f).single()
        assertEquals(20f, result.heightPx)
        assertEquals(LineHeightSource.LONG_MODE, result.source)
        // The 42px outlier is rejected by the box-height sanity bound; the
        // tiny 8px sample stays in the population but is outvoted by the mode.
        assertEquals(7, result.sampleCount)
        assertEquals(0.857f, result.confidence, 0.001f)
    }

    @Test
    fun `short line ignores its own samples and averages two reliable neighbours`() {
        val previous = obs(40f, 340f, 0f, 24f, List(6) { 20 }, group = 0)
        val short = obs(40f, 140f, 30f, 54f, List(8) { 15 }, group = 0)
        val next = obs(40f, 340f, 60f, 84f, List(6) { 22 }, group = 0)
        val result = LineHeightEstimator.estimate(listOf(previous, short, next), pageWidthPx = 600f)
        assertEquals(LineHeightSource.NEIGHBOR_MEAN, result[1].source)
        assertEquals(21f, result[1].heightPx)
        assertEquals(2, result[1].sampleCount)
        assertEquals(20f, result[0].heightPx)
        assertEquals(22f, result[2].heightPx)
    }

    @Test
    fun `short line at boundary uses the only compatible neighbour`() {
        val previous = obs(40f, 340f, 0f, 24f, List(6) { 20 }, group = 1)
        val short = obs(40f, 120f, 30f, 54f, group = 1)
        val result = LineHeightEstimator.estimate(listOf(previous, short), pageWidthPx = 600f)
        assertEquals(20f, result[1].heightPx)
        assertEquals(LineHeightSource.NEIGHBOR_FALLBACK, result[1].source)
        assertEquals(0.7f, result[1].confidence, 0.001f)
    }

    @Test
    fun `short line does not borrow from a clearly different style`() {
        val previous = obs(40f, 340f, 0f, 24f, List(6) { 20 }, group = 2)
        val shortLargeBox = obs(40f, 140f, 30f, 70f, group = 2)
        val result = LineHeightEstimator.estimate(listOf(previous, shortLargeBox), pageWidthPx = 600f)
        assertNull(result[1].heightPx)
        assertEquals(LineHeightSource.UNRESOLVED, result[1].source)
    }

    @Test
    fun `long line with too few Han samples falls back instead of trusting mode`() {
        val latinHeavy = obs(20f, 360f, 10f, 34f, heights = listOf(20, 20, 20), group = 3)
        val result = LineHeightEstimator.estimate(listOf(latinHeavy), pageWidthPx = 600f).single()
        assertNull(result.heightPx)
        assertEquals(LineHeightSource.UNRESOLVED, result.source)
        assertTrue(LineHeightEstimator.isHanHeightCandidate('汉'))
        assertFalse(LineHeightEstimator.isHanHeightCandidate('，'))
        assertFalse(LineHeightEstimator.isHanHeightCandidate('A'))
    }

    @Test
    fun `ink references calibrate to equivalent OCR line-box height using page median ratio`() {
        val first = obs(40f, 340f, 0f, 25f, List(6) { 20 }, group = 0)
        val second = obs(40f, 340f, 40f, 80f, List(6) { 30 }, group = 1)
        val observations = listOf(first, second)
        val estimates = LineHeightEstimator.estimate(observations, pageWidthPx = 600f)
        val calibration = LineHeightEstimator.lineBoxCalibration(observations, estimates)!!
        assertEquals(0.775f, calibration, 0.0001f)
        // 20px ink / 0.775 = 25.81px equivalent box, close to the real 25px box.
        assertEquals(25.806f, estimates[0].heightPx!! / calibration, 0.01f)
        assertEquals(38.710f, estimates[1].heightPx!! / calibration, 0.01f)
    }
}
