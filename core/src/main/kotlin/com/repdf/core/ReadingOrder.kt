package com.repdf.core

import kotlin.math.max

/**
 * Column-aware reading order via recursive XY-cut on line/object boxes.
 *
 * Vertical cuts are tried before horizontal cuts. That is the important detail
 * for multi-column pages: a two-column page with aligned paragraph gaps must be
 * read down the whole left column and then down the right column, not band by
 * band. Full-width elements (titles, spanning figures) block a vertical cut, so
 * they naturally produce a horizontal split first.
 */
object ReadingOrder {

    data class OrderItem<T>(
        val item: T,
        val bbox: RectF,
        val isText: Boolean = true,
        val isAtomic: Boolean = false,
    )

    /**
     * Returns leaves in reading order. Each leaf is a group of items that share
     * a column segment; items inside a leaf are sorted top-to-bottom.
     */
    fun <T> order(
        items: List<OrderItem<T>>,
        pageWidth: Float,
        pageHeight: Float,
    ): List<List<OrderItem<T>>> {
        if (items.isEmpty()) return emptyList()
        val heights = items.filter { it.isText && it.bbox.height > 0f }.map { it.bbox.height }.sorted()
        val medianLineHeight = if (heights.isEmpty()) pageHeight * 0.02f else heights[heights.size / 2]
        val minVerticalGap = max(medianLineHeight * 0.8f, pageWidth * 0.012f)
        val minHorizontalGap = max(medianLineHeight * 1.0f, pageHeight * 0.006f)
        return split(items, minVerticalGap, minHorizontalGap, 0)
    }

    private fun <T> split(
        items: List<OrderItem<T>>,
        minVGap: Float,
        minHGap: Float,
        depth: Int,
    ): List<List<OrderItem<T>>> {
        if (items.size <= 1 || depth > 64) return listOf(items)

        val columns = clusters(items, byX = true, minGap = minVGap)
        if (columns.size > 1) {
            return columns.flatMap { split(it, minVGap, minHGap, depth + 1) }
        }

        val bands = clusters(items, byX = false, minGap = minHGap)
        if (bands.size > 1) {
            return bands.flatMap { split(it, minVGap, minHGap, depth + 1) }
        }

        return listOf(items.sortedWith(compareBy({ it.bbox.top }, { it.bbox.left })))
    }

    /** Split items into clusters separated by a gap of at least [minGap]. */
    private fun <T> clusters(
        items: List<OrderItem<T>>,
        byX: Boolean,
        minGap: Float,
    ): List<List<OrderItem<T>>> {
        val sorted = items.sortedBy { if (byX) it.bbox.left else it.bbox.top }
        val result = ArrayList<MutableList<OrderItem<T>>>()
        var current = ArrayList<OrderItem<T>>()
        var currentEnd = Float.NEGATIVE_INFINITY
        for (item in sorted) {
            val start = if (byX) item.bbox.left else item.bbox.top
            val end = if (byX) item.bbox.right else item.bbox.bottom
            if (current.isNotEmpty() && start - currentEnd >= minGap) {
                result.add(current)
                current = ArrayList()
                currentEnd = end
            } else {
                currentEnd = max(currentEnd, end)
            }
            current.add(item)
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }
}
