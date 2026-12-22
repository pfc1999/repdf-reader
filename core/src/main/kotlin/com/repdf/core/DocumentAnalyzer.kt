package com.repdf.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Document-level analysis:
 *  1. remove repeated headers/footers and page numbers,
 *  2. analyze every page,
 *  3. bind captions to figures/tables,
 *  4. link paragraphs that cite a figure/table into keep-together groups.
 */
object DocumentAnalyzer {

    private const val TOP_ZONE = 0.085f
    private const val BOTTOM_ZONE = 0.90f
    private const val MAX_REFERENCE_BLOCK_DISTANCE = 8

    fun analyze(pages: List<PageContent>): DocumentLayout {
        if (pages.isEmpty()) return DocumentLayout(emptyList(), emptyList(), emptyList())

        val bodyFont = weightedFontMode(pages.flatMap { it.lines }) ?: 12f

        data class Candidate(val pageIndex: Int, val lineIndex: Int, val line: SourceLine, val zone: Int)
        val candidates = ArrayList<Candidate>()
        for (page in pages) {
            for ((index, line) in page.lines.withIndex()) {
                val inTop = line.bbox.bottom <= page.height * TOP_ZONE
                val inBottom = line.bbox.top >= page.height * BOTTOM_ZONE
                if (inTop || inBottom) candidates.add(Candidate(page.pageIndex, index, line, if (inTop) 0 else 1))
            }
        }

        val pageCounts = candidates.groupBy { it.zone to TextUtil.normalizeForRepeat(it.line.text) }
            .mapValues { (_, value) -> value.map { it.pageIndex }.distinct().size }

        val excludedByPage = HashMap<Int, MutableList<ExcludedLine>>()
        val excludedKeys = HashMap<Int, HashSet<Int>>()
        for (c in candidates) {
            val text = TextUtil.normalizeLine(c.line.text)
            val repeated = pageCounts[c.zone to TextUtil.normalizeForRepeat(c.line.text)] ?: 0
            val small = c.line.fontSize <= bodyFont * 1.15f && c.line.bbox.height <= bodyFont * 1.7f
            val reason = when {
                TextUtil.looksLikePageNumber(text) -> "page-number"
                repeated >= 2 && small && text.length <= 60 -> "running-header/footer"
                else -> null
            }
            if (reason != null) {
                excludedByPage.getOrPut(c.pageIndex) { ArrayList() }.add(ExcludedLine(c.lineIndex, reason, text, c.line.bbox))
                excludedKeys.getOrPut(c.pageIndex) { HashSet() }.add(c.lineIndex)
            }
        }
        excludedByPage.values.forEach { list -> list.sortBy { it.lineIndex } }

        val filteredPages = pages.map { page ->
            val excluded = excludedKeys[page.pageIndex] ?: emptySet()
            page.copy(lines = page.lines.filterIndexed { index, _ -> index !in excluded })
        }

        val pageLayouts = filteredPages.map { page ->
            val layout = PageAnalyzer(page, bodyFont).analyze()
            layout.copy(excludedLines = excludedByPage[layout.pageIndex]?.toList() ?: emptyList())
        }

        val blocks = pageLayouts.flatMap { it.blocks }.toMutableList()

        // ---- group construction -----------------------------------------
        val dsu = DSU(blocks.size)
        val objectIndices = blocks.indices.filter {
            blocks[it].type == BlockType.FIGURE || blocks[it].type == BlockType.TABLE || blocks[it].type == BlockType.FORMULA
        }
        val captionIndices = blocks.indices.filter { blocks[it].type == BlockType.CAPTION }
        val captionRefsByObject = HashMap<Int, MutableList<TextUtil.CaptionRef>>()

        for (ci in captionIndices) {
            val caption = blocks[ci]
            var bestObject = -1
            var bestDistance = Float.MAX_VALUE
            for (oi in objectIndices) {
                // Captions and their object must live on the same page; raw
                // page coordinates are not comparable across pages.
                if (blocks[oi].pageIndex != caption.pageIndex) continue
                if (abs(oi - ci) > 4) continue
                val obj = blocks[oi]
                val overlap = max(0f, min(obj.bbox.right, caption.bbox.right) - max(obj.bbox.left, caption.bbox.left))
                val overlapRatio = overlap / max(1f, min(obj.bbox.width, caption.bbox.width))
                val centerAligned = abs(obj.bbox.centerX - caption.bbox.centerX) <= 0.35f * max(obj.bbox.width, caption.bbox.width)
                if (overlapRatio < 0.25f && !centerAligned) continue
                val distance = when {
                    caption.bbox.top >= obj.bbox.bottom -> caption.bbox.top - obj.bbox.bottom
                    caption.bbox.bottom <= obj.bbox.top -> obj.bbox.top - caption.bbox.bottom
                    else -> 0f
                }
                if (distance <= max(6f * bodyFont, 100f) && distance < bestDistance) {
                    bestDistance = distance
                    bestObject = oi
                }
            }
            if (bestObject >= 0) {
                dsu.union(ci, bestObject)
                val ref = TextUtil.captionRef(caption.text)
                if (ref != null) {
                    captionRefsByObject.getOrPut(bestObject) { ArrayList() }.add(ref)
                    // A "表 N" caption turns an image region into a TABLE block.
                    if (ref.kind == "table" && blocks[bestObject].type != BlockType.TABLE) {
                        blocks[bestObject] = blocks[bestObject].copy(type = BlockType.TABLE)
                    }
                }
            }
        }

        // Reference linking: each citing paragraph is attached to exactly one
        // nearest figure/table base group, so groups never chain transitively
        // across pages through paragraphs that cite several figures.
        data class BaseGroup(val objectIndex: Int, val members: List<Int>)
        val baseByRoot = HashMap<Int, MutableList<Int>>()
        for (i in blocks.indices) baseByRoot.getOrPut(dsu.find(i)) { ArrayList() }.add(i)
        val baseGroups = baseByRoot.values.mapNotNull { members ->
            val objectIndex = members.firstOrNull {
                blocks[it].type == BlockType.FIGURE || blocks[it].type == BlockType.TABLE || blocks[it].type == BlockType.FORMULA
            } ?: return@mapNotNull null
            if (members.none { blocks[it].type == BlockType.CAPTION }) return@mapNotNull null
            BaseGroup(objectIndex, members.sorted())
        }

        for (bi in blocks.indices) {
            val block = blocks[bi]
            if (block.type != BlockType.PARAGRAPH && block.type != BlockType.LIST) continue
            var bestGroup: BaseGroup? = null
            var bestDistance = Int.MAX_VALUE
            for (group in baseGroups) {
                val refs = captionRefsByObject[group.objectIndex] ?: continue
                val distance = group.members.minOf { abs(bi - it) }
                if (distance > MAX_REFERENCE_BLOCK_DISTANCE) continue
                if (distance >= bestDistance) continue
                val cited = refs.any { ref -> referenceRegex(ref).containsMatchIn(block.text) }
                if (cited) {
                    bestGroup = group
                    bestDistance = distance
                }
            }
            if (bestGroup != null) dsu.union(bi, bestGroup.objectIndex)
        }

        val components = HashMap<Int, MutableList<Int>>()
        for (i in blocks.indices) components.getOrPut(dsu.find(i)) { ArrayList() }.add(i)

        val groups = ArrayList<KeepGroup>()
        val groupIdByBlock = HashMap<Int, Int>()
        var nextGroupId = 0
        for (component in components.values) {
            if (component.size < 2) continue
            val sorted = component.sorted()
            val span = sorted.last() - sorted.first() + 1
            val id = nextGroupId++
            sorted.forEach { groupIdByBlock[it] = id }
            groups.add(
                KeepGroup(
                    id = id,
                    blockIds = sorted.map { blocks[it].id },
                    reason = "figure/table + caption + citing paragraph",
                    contiguous = span == sorted.size,
                ),
            )
        }

        val groupedBlocks = blocks.mapIndexed { i, b -> b.copy(groupId = groupIdByBlock[i]) }
        val typeById = groupedBlocks.associate { it.id to it.type }
        val updatedPages = pageLayouts.map { pageLayout ->
            pageLayout.copy(
                blocks = pageLayout.blocks.map { block ->
                    val newType = typeById[block.id]
                    if (newType != null && newType != block.type) block.copy(type = newType) else block
                },
            )
        }
        return DocumentLayout(pages = updatedPages, blocks = groupedBlocks, groups = groups)
    }

    fun referenceRegex(ref: TextUtil.CaptionRef): Regex {
        val kindPattern = if (ref.kind == "figure") {
            "(?:图|圖|Fig(?:ure)?\\.?|FIG(?:URE)?\\.?)"
        } else {
            "(?:表|Table|Tab\\.?|TABLE)"
        }
        val numberPattern = ref.number
            .replace("\\", "\\\\")
            .replace("-", "[-–—.．]")
            .replace(".", "[.．]")
        return Regex("$kindPattern\\s*$numberPattern(?!\\d)", RegexOption.IGNORE_CASE)
    }

    private class DSU(size: Int) {
        private val parent = IntArray(size) { it }
        private val rank = IntArray(size)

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
    }
}
