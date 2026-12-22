package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ReadingOrderTest {

    private fun order(items: List<Pair<String, RectF>>): List<String> =
        ReadingOrder.order(items.map { (name, bbox) -> ReadingOrder.OrderItem(name, bbox, true, false) }, 600f, 800f)
            .flatten()
            .map { it.item }

    @Test
    fun `two columns are read down left then down right even with aligned paragraph gaps`() {
        val items = listOf(
            "L1" to RectF(50f, 100f, 250f, 110f),
            "R1" to RectF(320f, 100f, 520f, 110f),
            "L2" to RectF(50f, 115f, 250f, 125f),
            "R2" to RectF(320f, 115f, 520f, 125f),
            // aligned paragraph gap on both columns
            "L3" to RectF(50f, 160f, 250f, 170f),
            "R3" to RectF(320f, 160f, 520f, 170f),
            "L4" to RectF(50f, 175f, 250f, 185f),
            "R4" to RectF(320f, 175f, 520f, 185f),
        )
        assertEquals(listOf("L1", "L2", "L3", "L4", "R1", "R2", "R3", "R4"), order(items))
    }

    @Test
    fun `full width title comes before two columns`() {
        val items = listOf(
            "title" to RectF(50f, 30f, 550f, 55f),
            "L1" to RectF(50f, 100f, 250f, 110f),
            "R1" to RectF(320f, 100f, 520f, 110f),
            "L2" to RectF(50f, 115f, 250f, 125f),
            "R2" to RectF(320f, 115f, 520f, 125f),
        )
        assertEquals(listOf("title", "L1", "L2", "R1", "R2"), order(items))
    }

    @Test
    fun `spanning figure splits page into bands then columns`() {
        val items = listOf(
            "L1" to RectF(50f, 100f, 250f, 110f),
            "R1" to RectF(320f, 100f, 520f, 110f),
            "L2" to RectF(50f, 115f, 250f, 125f),
            "R2" to RectF(320f, 115f, 520f, 125f),
            "figure" to RectF(50f, 160f, 550f, 320f),
            "L3" to RectF(50f, 360f, 250f, 370f),
            "R3" to RectF(320f, 360f, 520f, 370f),
            "L4" to RectF(50f, 375f, 250f, 385f),
            "R4" to RectF(320f, 375f, 520f, 385f),
        )
        assertEquals(
            listOf("L1", "L2", "R1", "R2", "figure", "L3", "L4", "R3", "R4"),
            order(items),
        )
    }
}
