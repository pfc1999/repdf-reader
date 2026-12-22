package com.repdf.core

import kotlin.math.floor
import kotlin.math.max

/**
 * Groups many small vector drawings (chart strokes, table rules) into figure
 * regions. Only used on pages that DO have a real text layer; on outlined /
 * scanned pages vector paths are usually text outlines and must not be
 * mistaken for figures.
 */
object VectorRegionBuilder {

    fun build(
        boxes: List<RectF>,
        pageWidth: Float,
        pageHeight: Float,
        medianLineHeight: Float,
        tolerance: Float = 2.5f,
    ): List<RectF> {
        val valid = boxes.filter { it.isValid() && it.right > 0f && it.bottom > 0f && it.left < pageWidth && it.top < pageHeight }
        if (valid.isEmpty()) return emptyList()
        val pageArea = pageWidth * pageHeight
        if (pageArea <= 0f) return emptyList()

        val cell = max(8f, tolerance * 4f)
        val grid = HashMap<Long, MutableList<Int>>()
        val parent = IntArray(valid.size) { it }
        val rank = IntArray(valid.size)

        fun find(x: Int): Int {
            var p = x
            while (parent[p] != p) p = parent[p]
            var c = x
            while (parent[c] != c) {
                val next = parent[c]
                parent[c] = p
                c = next
            }
            return p
        }

        fun union(a: Int, b: Int) {
            var ra = find(a)
            var rb = find(b)
            if (ra == rb) return
            if (rank[ra] < rank[rb]) {
                val t = ra
                ra = rb
                rb = t
            }
            parent[rb] = ra
            if (rank[ra] == rank[rb]) rank[ra]++
        }

        fun gridKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)

        fun addToGrid(index: Int, rect: RectF, expanded: Boolean) {
            val r = if (expanded) rect.expandBy(tolerance) else rect
            val cx0 = floor(r.left / cell).toInt()
            val cy0 = floor(r.top / cell).toInt()
            val cx1 = floor(r.right / cell).toInt()
            val cy1 = floor(r.bottom / cell).toInt()
            for (cy in cy0..cy1) for (cx in cx0..cx1) {
                grid.getOrPut(gridKey(cx, cy)) { ArrayList() }.add(index)
            }
        }

        for (i in valid.indices) {
            val expanded = valid[i].expandBy(tolerance)
            val cx0 = floor(expanded.left / cell).toInt()
            val cy0 = floor(expanded.top / cell).toInt()
            val cx1 = floor(expanded.right / cell).toInt()
            val cy1 = floor(expanded.bottom / cell).toInt()
            for (cy in cy0..cy1) for (cx in cx0..cx1) {
                grid[gridKey(cx, cy)]?.forEach { other ->
                    if (expanded.intersects(valid[other].expandBy(tolerance))) union(i, other)
                }
            }
            addToGrid(i, valid[i], expanded = true)
        }

        val groups = HashMap<Int, MutableList<Int>>()
        for (i in valid.indices) groups.getOrPut(find(i)) { ArrayList() }.add(i)

        val regions = ArrayList<RectF>()
        for (members in groups.values) {
            val bbox = members.map { valid[it] }.unionAll()
            val area = bbox.area
            // Whole-page backgrounds and borders are not figures.
            if (area > 0.85f * pageArea) continue
            val bigEnough = area >= pageArea * 0.012f ||
                (bbox.height >= 2.5f * medianLineHeight && bbox.width >= 20f)
            if (!bigEnough) continue
            regions.add(bbox.expandBy(1f).clampTo(pageWidth, pageHeight))
        }
        // Merge overlapping regions (e.g. two halves of one chart cluster).
        val merged = ArrayList<RectF>()
        for (r in regions.sortedBy { it.top }) {
            var current = r
            var mergedAny = true
            while (mergedAny) {
                mergedAny = false
                val iterator = merged.iterator()
                while (iterator.hasNext()) {
                    val other = iterator.next()
                    if (current.expandBy(4f).intersects(other)) {
                        current = current.union(other)
                        iterator.remove()
                        mergedAny = true
                    }
                }
            }
            merged.add(current)
        }
        return merged.sortedBy { it.top }
    }
}
