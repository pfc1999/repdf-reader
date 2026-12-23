package com.repdf.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Converts one page of source lines/objects into ordered semantic blocks.
 *
 * The analyzer is deliberately deterministic and geometry-driven: it is the
 * on-device fallback layout engine and the ground truth for the debug overlay.
 * It never trusts the content-stream order of PDF text.
 */
class PageAnalyzer(
    private val page: PageContent,
    private val bodyFontSize: Float,
) {
    private data class LineRef(val index: Int, val line: SourceLine)

    private sealed interface FlowItem {
        val bbox: RectF
        data class Text(val ref: LineRef) : FlowItem {
            override val bbox: RectF get() = ref.line.bbox
        }
        data class Obj(val obj: SourceObject) : FlowItem {
            override val bbox: RectF get() = obj.bbox
        }
    }

    private data class ParaLine(
        val ref: LineRef,
        val regionLeft: Float,
        val regionRight: Float,
        val leafIndex: Int,
    )

    private class ParagraphBuilder {
        val lines = ArrayList<ParaLine>()
        var spaceBeforeEm = 0f
        var isList = false
    }

    private val blocks = ArrayList<LayoutBlock>()
    private var openParagraph: ParagraphBuilder? = null
    private var lastBlockBottom = Float.NaN
    private var lastBlockLeafIndex = -1
    private var flowObjects: List<SourceObject> = emptyList()
    private var bodyMostlyBold = false
    private var pageContentTop = Float.MAX_VALUE
    private var hintedCaptionLines: Set<Int> = emptySet()
    private var hintedHeadingLevels: Map<Int, Int> = emptyMap()
    private val pageArea = page.width * page.height

    fun analyze(): PageLayout {
        val bodyFont = if (bodyFontSize > 0f) bodyFontSize else estimateBodyFont(page.lines)
        var sourceLines = page.lines.filter { it.text.isNotBlank() || it.elements.any { e -> e.isImage } }
        if (page.kind == PageKind.SCANNED) {
            sourceLines = mergeOcrLineFragments(sourceLines)
        }
        // Optional neural layout hints (PP-DocLayout-S). They are advisory:
        // geometry/OCR rules remain the fallback when no model is attached.
        val activeHints = page.layoutHints.filter { it.score >= 0.30f && it.bbox.isValid() }
        val captionLines = HashSet<Int>()
        val headingLevels = HashMap<Int, Int>()
        val formulaNumberLines = HashSet<Int>()
        for ((index, line) in sourceLines.withIndex()) {
            var caption = false
            var heading: Int? = null
            var number = false
            for (hint in activeHints) {
                val overlaps = hint.bbox.intersectionArea(line.bbox) >= 0.45f * line.bbox.area ||
                    hint.bbox.containsPoint(line.bbox.centerX, line.bbox.centerY)
                if (!overlaps) continue
                when (hint.type) {
                    LayoutHintType.FIGURE_TITLE, LayoutHintType.TABLE_TITLE, LayoutHintType.CHART_TITLE ->
                        if (hint.score >= 0.45f) caption = true
                    LayoutHintType.DOC_TITLE -> if (hint.score >= 0.50f) heading = 1
                    LayoutHintType.PARAGRAPH_TITLE ->
                        if (hint.score >= 0.45f && heading == null) heading = 2
                    LayoutHintType.FORMULA_NUMBER -> if (hint.score >= 0.40f) number = true
                    else -> {}
                }
            }
            if (caption) captionLines.add(index)
            if (heading != null && !caption) headingLevels[index] = heading
            if (number) formulaNumberLines.add(index)
        }
        hintedCaptionLines = captionLines
        hintedHeadingLevels = headingLevels
        val atomicClusters = clusterAtomicHints(activeHints)
        bodyMostlyBold = isBodyMostlyBold(sourceLines, bodyFont)

        // Tiny OCR fragments inside formulas/figures must not drag down the
        // typical line height used for geometry decisions.
        val smallObjectsForHeight = page.objects.filter { it.bbox.area > 0f && it.bbox.area <= 0.75f * pageArea }
        val heightSamples = sourceLines
            .filter { l -> smallObjectsForHeight.none { o -> l.bbox.area > 0f && l.bbox.intersectionArea(o.bbox) >= 0.5f * l.bbox.area } }
            .map { it.bbox.height }
            .filter { it > 0f && it >= bodyFont * 0.9f && it <= bodyFont * 2.2f }
        val medianLineHeight = medianOrNull(heightSamples)
            ?: medianOrNull(sourceLines.map { it.bbox.height }.filter { it > 0f })
            ?: (page.height * 0.016f)
        // Small model-detected formula regions that sit inside a wider OCR text
        // line are inline math: ignore them as atomic blocks so they do not cut
        // the paragraph into interleaved items.
        val flowClusters = atomicClusters.filterNot { cluster ->
            cluster.bbox.height <= 2.4f * medianLineHeight &&
                cluster.bbox.width <= 0.45f * page.width &&
                sourceLines.any { l ->
                    l.bbox.width > cluster.bbox.width * 1.5f &&
                        l.bbox.intersectionArea(cluster.bbox) >= 0.40f * cluster.bbox.area
                }
        }
        val lineCopies = sourceLines.toMutableList()
        var objects = ArrayList<SourceObject>()

        // 1. Attach small inline images (e.g. inline formula bitmaps) to the
        //    OCR line they sit on; keep larger objects as atomic figure blocks.
        for (obj in page.objects) {
            if (obj.bbox.area <= 0f) continue
            // On scanned pages a page-sized image is the paper background, not
            // a figure. On native pages a page-sized image can be a real figure.
            if (page.kind == PageKind.SCANNED && obj.bbox.area > 0.75f * pageArea) continue
            // On native pages, a page-sized image with text on top of it is a
            // slide/scan background; dropping it keeps the text layer usable.
            if (page.kind == PageKind.NATIVE && obj.bbox.area > 0.75f * pageArea &&
                sourceLines.any { l -> l.bbox.area > 0f && l.bbox.intersectionArea(obj.bbox) >= 0.5f * l.bbox.area }
            ) continue
            val coveredByModelRegion = flowClusters.any { cluster ->
                obj.bbox.intersectionArea(cluster.bbox) >= 0.45f * obj.bbox.area ||
                    cluster.bbox.containsPoint(obj.bbox.centerX, obj.bbox.centerY)
            }
            if (coveredByModelRegion) {
                objects.add(obj)
                continue
            }
            if (attachInlineObject(obj, lineCopies, medianLineHeight)) continue
            objects.add(obj)
        }

        // 1a. Fold model-detected atomic regions (table/formula/figure/chart)
        //     into the object list, merging duplicates/overlaps from PDF images.
        for (cluster in flowClusters) {
            val matching = objects.filter { obj ->
                val inter = obj.bbox.intersectionArea(cluster.bbox)
                val minArea = min(obj.bbox.area, cluster.bbox.area)
                inter >= 0.30f * minArea ||
                    cluster.bbox.containsPoint(obj.bbox.centerX, obj.bbox.centerY)
            }
            // Prefer the PDF image's own bbox when the model region overlaps an
            // embedded image: model boxes are often a few points too large and
            // can swallow (and crop) the caption line above a table/figure.
            val bbox = if (matching.isNotEmpty()) {
                matching.map { it.bbox }.unionAll().expandBy(1f)
            } else {
                cluster.bbox.expandBy(1f)
            }
            objects.removeAll(matching)
            var role = cluster.role
            if (role == SourceObjectRole.FORMULA &&
                (cluster.bbox.height > 90f || matching.any { it.bbox.height > 80f || it.bbox.area > 18000f })
            ) {
                // A large figure/chart region mislabelled as formula stays a
                // figure; formulas are usually shorter than ~90pt.
                role = SourceObjectRole.FIGURE
            }
            objects.add(
                SourceObject(
                    bbox = bbox,
                    kind = matching.firstOrNull()?.kind ?: SourceObjectKind.VECTOR,
                    role = role,
                ),
            )
        }
        // Expand the nearest formula crop to include its model-detected number.
        for (numberHint in activeHints.filter { it.type == LayoutHintType.FORMULA_NUMBER }) {
            var bestIndex = -1
            var bestDistance = Float.MAX_VALUE
            for (i in objects.indices) {
                val obj = objects[i]
                if (obj.role != SourceObjectRole.FORMULA) continue
                val dx = max(0f, max(obj.bbox.left, numberHint.bbox.left) - min(obj.bbox.right, numberHint.bbox.right))
                val dy = max(0f, max(obj.bbox.top, numberHint.bbox.top) - min(obj.bbox.bottom, numberHint.bbox.bottom))
                val distance = dx + dy
                if (distance < bestDistance && distance <= 24f) {
                    bestDistance = distance
                    bestIndex = i
                }
            }
            if (bestIndex >= 0) {
                objects[bestIndex] = objects[bestIndex].copy(
                    bbox = objects[bestIndex].bbox.union(numberHint.bbox).expandBy(1f),
                )
            }
        }

        // 1b. Pair a small equation-number line ("(2)", "（3）") with the
        //     adjacent formula image so the number is cropped with the formula
        //     and does not leak into the text flow as a list item.
        val consumedLineIndices = HashSet<Int>()
        if (objects.isNotEmpty()) {
            val paired = pairEquationNumbers(lineCopies, objects, medianLineHeight, formulaNumberLines)
            objects = ArrayList(paired.objects)
            consumedLineIndices.addAll(paired.consumedLines)
        }
        flowObjects = objects

        // 2. Text lines swallowed by a figure/table image belong to the image.
        val inObject = BooleanArray(lineCopies.size) { i ->
            val l = lineCopies[i]
            i !in hintedCaptionLines && i !in hintedHeadingLevels &&
                objects.any { o -> l.bbox.area > 0f && l.bbox.intersectionArea(o.bbox) >= 0.5f * l.bbox.area }
        }

        val flowItems = ArrayList<FlowItem>()
        for (i in lineCopies.indices) {
            if (!inObject[i] && i !in consumedLineIndices && i !in formulaNumberLines) {
                flowItems.add(FlowItem.Text(LineRef(i, lineCopies[i])))
            }
        }
        for (o in objects) flowItems.add(FlowItem.Obj(o))
        pageContentTop = flowItems.minOfOrNull { it.bbox.top } ?: 0f

        if (flowItems.isEmpty()) {
            // A page that is only a picture / completely unrecognised scan.
            val bbox = RectF(0f, 0f, page.width, page.height)
            addBlock(
                type = BlockType.FIGURE,
                bbox = bbox,
                leafIndex = 0,
                sourceObject = SourceObject(bbox),
                tokens = emptyList(),
                alignment = TextAlignment.CENTER,
            )
            return buildPageLayout(bodyFont, emptyList())
        }

        val leaves = ReadingOrder.order(
            items = flowItems.map {
                ReadingOrder.OrderItem(
                    item = it,
                    bbox = it.bbox,
                    isText = it is FlowItem.Text,
                    isAtomic = it is FlowItem.Obj,
                )
            },
            pageWidth = page.width,
            pageHeight = page.height,
        )

        leaves.forEachIndexed { leafIndex, leaf ->
            processLeaf(leaf, leafIndex, bodyFont)
        }
        flushParagraph()

        mergeConservativeParagraphFragments()
        assignHeadingLevels(bodyFont)
        mergeAdjacentHeadingLines()
        return buildPageLayout(bodyFont, emptyList())
    }

    // ------------------------------------------------------------------
    // OCR line-fragment merging and equation-number pairing
    // ------------------------------------------------------------------

    /**
     * OCR often splits one visual row into several line items: a superscript
     * citation ("[12-13]"), the punctuation/text after it, or a short fragment
     * on the same baseline. Merging them before XY-Cut restores the real lines.
     */
    private fun mergeOcrLineFragments(lines: List<SourceLine>): List<SourceLine> {
        if (lines.size < 2) return lines
        val n = lines.size
        val mid = page.width / 2f
        var crossing = 0
        var leftOnly = 0
        var rightOnly = 0
        for (l in lines) {
            if (l.bbox.width < page.width * 0.25f) continue
            when {
                l.bbox.left < mid && l.bbox.right > mid -> crossing++
                l.bbox.right <= mid -> leftOnly++
                else -> rightOnly++
            }
        }
        val multiColumn = leftOnly >= 2 && rightOnly >= 2 && (leftOnly + rightOnly) > crossing
        val parent = IntArray(n) { it }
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
            val ra = find(a)
            val rb = find(b)
            if (ra != rb) parent[rb] = ra
        }

        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (isSameOcrRow(lines[i], lines[j], multiColumn)) union(i, j)
            }
        }
        val groups = HashMap<Int, MutableList<Int>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList() }.add(i)
        return groups.values.map { members ->
            if (members.size == 1) lines[members[0]] else mergeFragmentGroup(members.map { lines[it] })
        }.sortedWith(compareBy({ it.bbox.top }, { it.bbox.left }))
    }

    private fun isSameOcrRow(a: SourceLine, b: SourceLine, multiColumn: Boolean): Boolean {
        val ah = a.bbox.height
        val bh = b.bbox.height
        if (ah <= 0f || bh <= 0f) return false
        val overlap = min(a.bbox.bottom, b.bbox.bottom) - max(a.bbox.top, b.bbox.top)
        if (overlap <= 0f) return false
        val minH = min(ah, bh)
        if (overlap < 0.45f * minH) return false
        val gap = when {
            a.bbox.right <= b.bbox.left -> b.bbox.left - a.bbox.right
            b.bbox.right <= a.bbox.left -> a.bbox.left - b.bbox.right
            else -> 0f
        }
        // Single-column pages can have a gap in the middle of a visual row
        // where an unrecognised inline formula/citation sits. Two-column pages
        // must not merge across their gutter.
        val maxGap = if (multiColumn) max(0.8f * max(ah, bh), 6f) else max(3.6f * max(ah, bh), 18f)
        return gap <= maxGap
    }

    private fun mergeFragmentGroup(members: List<SourceLine>): SourceLine {
        val sorted = members.sortedBy { it.bbox.left }
        var text = ""
        val elements = ArrayList<SourceElement>()
        for (m in sorted) {
            val t = TextUtil.normalizeLine(m.text)
            text = if (text.isEmpty()) t else TextUtil.joinTwoLines(text, t)
            if (m.elements.isNotEmpty()) {
                elements.addAll(m.elements)
            } else if (t.isNotEmpty()) {
                elements.add(SourceElement(t, m.bbox))
            }
        }
        val weighted = sorted.flatMap { m -> List(max(1, m.text.length)) { m.fontSize } }.sorted()
        val fontSize = weighted[weighted.size / 2]
        val bbox = sorted.map { it.bbox }.unionAll()
        return SourceLine(
            text = text,
            bbox = bbox,
            baselineY = bbox.bottom - bbox.height * 0.2f,
            fontSize = fontSize,
            runs = emptyList(),
            elements = elements.sortedBy { it.bbox.left },
            bold = sorted.count { it.bold } > sorted.size / 2,
            italic = sorted.count { it.italic } > sorted.size / 2,
            sourceOrder = sorted.minOf { it.sourceOrder },
        )
    }

    private data class PairResult(val objects: List<SourceObject>, val consumedLines: Set<Int>)

    private data class AtomicCluster(val bbox: RectF, val role: SourceObjectRole)

    private fun clusterAtomicHints(hints: List<LayoutHint>): List<AtomicCluster> {
        val atomic = hints.filter {
            it.type == LayoutHintType.IMAGE || it.type == LayoutHintType.FORMULA ||
                it.type == LayoutHintType.TABLE || it.type == LayoutHintType.CHART
        }.filter { it.bbox.isValid() && it.bbox.area > 9f }
        if (atomic.isEmpty()) return emptyList()
        val n = atomic.size
        val parent = IntArray(n) { it }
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
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val inter = atomic[i].bbox.intersectionArea(atomic[j].bbox)
                val minArea = min(atomic[i].bbox.area, atomic[j].bbox.area)
                if (inter >= 0.30f * minArea) {
                    val ri = find(i)
                    val rj = find(j)
                    if (ri != rj) parent[rj] = ri
                }
            }
        }
        val groups = HashMap<Int, MutableList<LayoutHint>>()
        for (i in 0 until n) groups.getOrPut(find(i)) { ArrayList() }.add(atomic[i])
        return groups.values.map { members ->
            val bbox = members.map { it.bbox }.unionAll()
            val role = when {
                members.any { it.type == LayoutHintType.TABLE } -> SourceObjectRole.TABLE
                members.any { it.type == LayoutHintType.FORMULA } -> SourceObjectRole.FORMULA
                else -> SourceObjectRole.FIGURE
            }
            AtomicCluster(bbox, role)
        }
    }

    private fun isEquationNumberText(text: String): Boolean {
        val compact = TextUtil.normalizeLine(text).replace(Regex("\\s+"), "")
        if (compact.length !in 2..16) return false
        if (compact.none { it.isDigit() || it == 'O' || it == 'o' }) return false
        val match = Regex("[（(]?[0-9Oo]{1,3}[）)]").find(compact) ?: return false
        // The number must be the whole line or sit at one end of it; this also
        // catches OCR lines such as "dca（3）" where a formula fragment and the
        // equation number were merged into one box.
        return match.range.first == 0 || match.range.last == compact.lastIndex
    }

    private fun pairEquationNumbers(
        lines: List<SourceLine>,
        objects: List<SourceObject>,
        medianLineHeight: Float,
        forcedLines: Set<Int> = emptySet(),
    ): PairResult {
        val consumed = HashSet<Int>()
        val result = objects.toMutableList()
        val usedObjects = HashSet<Int>()
        for ((lineIndex, line) in lines.withIndex()) {
            if (lineIndex in consumed) continue
            if (lineIndex !in forcedLines) {
                if (line.bbox.height > max(medianLineHeight * 1.10f, 6f)) continue
                if (!isEquationNumberText(line.text)) continue
            }
            var bestObject = -1
            var bestScore = Float.MAX_VALUE
            for (objIndex in result.indices) {
                if (objIndex in usedObjects) continue
                val obj = result[objIndex]
                if (obj.role == SourceObjectRole.FORMULA) continue
                val verticalOverlap = min(obj.bbox.bottom, line.bbox.bottom) - max(obj.bbox.top, line.bbox.top)
                val centerInside = line.bbox.centerY >= obj.bbox.top - 0.5f * line.bbox.height &&
                    line.bbox.centerY <= obj.bbox.bottom + 0.5f * line.bbox.height
                if (verticalOverlap <= 0f && !centerInside) continue
                val gap = when {
                    line.bbox.left >= obj.bbox.right -> line.bbox.left - obj.bbox.right
                    obj.bbox.left >= line.bbox.right -> obj.bbox.left - line.bbox.right
                    else -> 0f
                }
                if (gap > max(4f * line.bbox.height, 24f)) continue
                val score = gap + abs(line.bbox.centerY - obj.bbox.centerY) * 0.5f
                if (score < bestScore) {
                    bestScore = score
                    bestObject = objIndex
                }
            }
            if (bestObject >= 0) {
                val obj = result[bestObject]
                result[bestObject] = obj.copy(
                    bbox = obj.bbox.union(line.bbox).expandBy(1f),
                    role = SourceObjectRole.FORMULA,
                )
                usedObjects.add(bestObject)
                consumed.add(lineIndex)
            }
        }
        return PairResult(result, consumed)
    }

    // ------------------------------------------------------------------
    // Leaf processing
    // ------------------------------------------------------------------

    private fun processLeaf(
        leaf: List<ReadingOrder.OrderItem<FlowItem>>,
        leafIndex: Int,
        bodyFont: Float,
    ) {
        val textRefs = leaf.mapNotNull { (it.item as? FlowItem.Text)?.ref }
        val regionLeft = textRefs.minOfOrNull { it.line.bbox.left } ?: 0f
        val regionRight = textRefs.maxOfOrNull { it.line.bbox.right } ?: page.width
        val isolatedLeaf = textRefs.size == 1

        val tableLines = if (page.kind == PageKind.SCANNED) detectTableRuns(textRefs) else emptyList()
        val tableCovered = HashSet<Int>()
        val tableByStart = HashMap<Int, List<LineRef>>()
        for (run in tableLines) {
            tableByStart[run.first().index] = run
            run.forEach { tableCovered.add(it.index) }
        }

        val nonTableRefs = textRefs.filter { it.index !in tableCovered }
        // When a horizontal cut isolates a single display-formula line, its
        // leaf is only as wide as the line itself. Measure such leaves against
        // the whole page so width ratio / centering remain meaningful.
        val formulaLeft = if (textRefs.size <= 1) 0f else regionLeft
        val formulaRight = if (textRefs.size <= 1) page.width else regionRight
        val formulaLines = detectFormulaRuns(nonTableRefs, formulaLeft, formulaRight)
        val formulaCovered = HashSet<Int>()
        val formulaByStart = HashMap<Int, List<LineRef>>()
        for (run in formulaLines) {
            formulaByStart[run.first().index] = run
            run.forEach { formulaCovered.add(it.index) }
        }

        for (entry in leaf) {
            when (val item = entry.item) {
                is FlowItem.Obj -> {
                    flushParagraph()
                    val type = when (item.obj.role) {
                        SourceObjectRole.FORMULA -> BlockType.FORMULA
                        SourceObjectRole.TABLE -> BlockType.TABLE
                        SourceObjectRole.FIGURE -> BlockType.FIGURE
                    }
                    addBlock(
                        type = type,
                        bbox = item.obj.bbox.expandBy(1f),
                        leafIndex = leafIndex,
                        sourceObject = item.obj,
                        tokens = emptyList(),
                        alignment = TextAlignment.CENTER,
                    )
                }

                is FlowItem.Text -> {
                    val ref = item.ref
                    val idx = ref.index
                    val line = ref.line

                    if (idx in tableCovered) {
                        tableByStart[idx]?.let { run ->
                            flushParagraph()
                            val bbox = run.map { it.line.bbox }.unionAll().expandBy(1f)
                            addBlock(
                                type = BlockType.TABLE,
                                bbox = bbox,
                                leafIndex = leafIndex,
                                sourceObject = SourceObject(bbox, SourceObjectKind.IMAGE),
                                tokens = emptyList(),
                                alignment = TextAlignment.CENTER,
                            )
                        }
                        continue
                    }

                    if (idx in formulaCovered) {
                        formulaByStart[idx]?.let { run ->
                            flushParagraph()
                            val bbox = run.map { it.line.bbox }.unionAll().expandBy(1f)
                            addBlock(
                                type = BlockType.FORMULA,
                                bbox = bbox,
                                leafIndex = leafIndex,
                                sourceObject = SourceObject(bbox, SourceObjectKind.VECTOR),
                                tokens = emptyList(),
                                alignment = TextAlignment.CENTER,
                            )
                        }
                        continue
                    }

                    val text = TextUtil.normalizeLine(line.text)
                    if (text.isEmpty()) continue

                    if (idx in hintedCaptionLines) {
                        flushParagraph()
                        addSingleLineBlock(BlockType.CAPTION, ref, leafIndex, regionLeft, regionRight)
                        continue
                    }

                    val hintedLevel = hintedHeadingLevels[idx]
                    if (hintedLevel != null) {
                        flushParagraph()
                        addSingleLineBlock(BlockType.HEADING, ref, leafIndex, regionLeft, regionRight, hintedLevel)
                        continue
                    }

                    if (isCaptionLine(line, text, regionLeft, regionRight)) {
                        flushParagraph()
                        addSingleLineBlock(BlockType.CAPTION, ref, leafIndex, regionLeft, regionRight)
                        continue
                    }

                    if (isHeadingLine(line, text, regionLeft, regionRight, bodyFont, isolatedLeaf)) {
                        flushParagraph()
                        val forceLevel = if (isolatedLeaf && line.bbox.top < page.height * 0.10f &&
                            line.bbox.top <= pageContentTop + line.bbox.height * 1.5f &&
                            line.fontSize / max(1f, bodyFont) < 1.28f
                        ) 1 else null
                        addSingleLineBlock(BlockType.HEADING, ref, leafIndex, regionLeft, regionRight, forceLevel)
                        continue
                    }

                    val current = openParagraph
                    if (current == null) {
                        startParagraph(ref, leafIndex, regionLeft, regionRight, bodyFont)
                    } else if (canContinue(current, ref, leafIndex, regionLeft, regionRight, bodyFont)) {
                        current.lines.add(ParaLine(ref, regionLeft, regionRight, leafIndex))
                    } else {
                        flushParagraph()
                        startParagraph(ref, leafIndex, regionLeft, regionRight, bodyFont)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Paragraph handling
    // ------------------------------------------------------------------

    private fun startParagraph(
        ref: LineRef,
        leafIndex: Int,
        regionLeft: Float,
        regionRight: Float,
        bodyFont: Float,
    ) {
        val builder = ParagraphBuilder()
        builder.lines.add(ParaLine(ref, regionLeft, regionRight, leafIndex))
        builder.spaceBeforeEm = spaceBeforeFor(ref.line, leafIndex, bodyFont)
        builder.isList = TextUtil.isListParagraph(ref.line.text)
        openParagraph = builder
    }

    private fun canContinue(
        para: ParagraphBuilder,
        ref: LineRef,
        leafIndex: Int,
        regionLeft: Float,
        regionRight: Float,
        bodyFont: Float,
    ): Boolean {
        val prevLineEntry = para.lines.last()
        val prev = prevLineEntry.ref.line
        val line = ref.line
        val text = TextUtil.normalizeLine(line.text)
        val prevText = TextUtil.normalizeLine(prev.text)
        val sameSize = abs(line.fontSize - prev.fontSize) <= 0.18f * max(prev.fontSize, 1f)
        if (!sameSize) return false

        val sameLeaf = leafIndex == para.lines.last().leafIndex

        // List items: each entry starts at a new list marker; wrapped lines
        // (hanging indent) continue the item.
        if (para.isList) {
            if (TextUtil.isListParagraph(text)) return false
            if (sameLeaf) {
                if (page.kind == PageKind.SCANNED) {
                    val pitch = line.bbox.top - prev.bbox.top
                    val fallbackPitch = max(prev.bbox.height, line.bbox.height) * 1.7f
                    val typicalPitch = typicalPitchInLeaf(para, leafIndex, fallbackPitch)
                    if (pitch > typicalPitch * 1.5f + 2f) return false
                } else {
                    val gap = line.bbox.top - prev.bbox.bottom
                    val typicalGap = typicalGapInLeaf(para, leafIndex)
                    if (gap > max(typicalGap * 2.4f + 0.5f, line.fontSize * 0.85f)) return false
                }
            } else {
                return canContinueAcrossLeaf(prev, prevLineEntry, line, regionLeft, regionRight, bodyFont)
            }
            return true
        }

        if (TextUtil.isListParagraph(text)) return false

        if (!sameLeaf) {
            return canContinueAcrossLeaf(prev, prevLineEntry, line, regionLeft, regionRight, bodyFont)
        }

        if (page.kind == PageKind.SCANNED) {
            // OCR line boxes hug the glyphs, so bottom-to-top gaps are large
            // even inside a paragraph. Compare baseline pitch (top-to-top)
            // instead, with a fallback pitch measured from the page's lines.
            val pitch = line.bbox.top - prev.bbox.top
            val fallbackPitch = max(prev.bbox.height, line.bbox.height) * 1.75f
            val typicalPitch = typicalPitchInLeaf(para, leafIndex, fallbackPitch)
            if (pitch > typicalPitch * 1.32f + 1.5f) return false
        } else {
            val gap = line.bbox.top - prev.bbox.bottom
            val typicalGap = typicalGapInLeaf(para, leafIndex)
            val largeGap = gap > max(typicalGap * 1.9f + 0.5f, line.fontSize * 0.45f)
            if (largeGap) return false
        }

        val currentIndent = line.bbox.left - regionLeft
        val prevIndent = prev.bbox.left - prevLineEntry.regionLeft
        val prevRegionWidth = max(1f, prevLineEntry.regionRight - prevLineEntry.regionLeft)
        val prevIsShort = prev.bbox.width < 0.74f * prevRegionWidth

        // First-line indent of a new paragraph after a normal full-width line.
        if (currentIndent > 0.65f * line.fontSize && prevIndent <= 0.45f * prev.fontSize) return false

        // A short previous line ends the paragraph.
        if (prevIsShort) {
            if (TextUtil.endsWithTerminal(prevText)) return false
            if (currentIndent > 0.55f * line.fontSize) return false
        }

        // A bold lead-in is not a paragraph boundary; a much larger line was
        // already classified as a heading.
        return true
    }

    private fun canContinueAcrossLeaf(
        prev: SourceLine,
        prevEntry: ParaLine,
        line: SourceLine,
        regionLeft: Float,
        regionRight: Float,
        bodyFont: Float,
    ): Boolean {
        val prevRegionWidth = max(1f, prevEntry.regionRight - prevEntry.regionLeft)
        val prevFillsLine = prev.bbox.width / prevRegionWidth >= 0.74f
        if (!prevFillsLine) return false
        if (TextUtil.endsWithTerminal(prev.text)) return false
        val currentIndent = line.bbox.left - regionLeft
        if (currentIndent > 0.7f * line.fontSize) return false
        return true
    }

    private fun typicalGapInLeaf(para: ParagraphBuilder, leafIndex: Int): Float {
        val sameLeaf = para.lines.filter { it.leafIndex == leafIndex }
        if (sameLeaf.size < 2) {
            val index = para.lines.indexOfLast { it.leafIndex == leafIndex }
            val start = if (index >= 1) para.lines[index - 1].leafIndex == leafIndex else false
            if (!start) return para.lines.last().ref.line.fontSize * 0.35f
        }
        val gaps = ArrayList<Float>()
        for (i in 1 until sameLeaf.size) {
            val g = sameLeaf[i].ref.line.bbox.top - sameLeaf[i - 1].ref.line.bbox.bottom
            if (g >= -2f) gaps.add(g)
        }
        return medianOrNull(gaps) ?: (para.lines.last().ref.line.fontSize * 0.35f)
    }

    private fun typicalPitchInLeaf(para: ParagraphBuilder, leafIndex: Int, fallback: Float): Float {
        val sameLeaf = para.lines.filter { it.leafIndex == leafIndex }
        if (sameLeaf.size < 2) return max(1f, fallback)
        val pitches = ArrayList<Float>()
        for (i in 1 until sameLeaf.size) {
            val p = sameLeaf[i].ref.line.bbox.top - sameLeaf[i - 1].ref.line.bbox.top
            if (p > 0f) pitches.add(p)
        }
        return medianOrNull(pitches) ?: max(1f, fallback)
    }

    private fun flushParagraph() {
        val para = openParagraph ?: return
        openParagraph = null
        if (para.lines.isEmpty()) return

        val lines = para.lines.map { it.ref.line }
        val first = para.lines.first()
        val last = para.lines.last()
        val body = max(1f, bodyFontSize)
        val firstIndent = ((first.ref.line.bbox.left - first.regionLeft) / body).coerceIn(0f, 8f)
            .let { if (it < 0.35f) 0f else it }
        var hanging = 0f
        if (para.lines.size >= 2 && firstIndent < 0.35f) {
            val rest = para.lines.drop(1)
                .map { ((it.ref.line.bbox.left - it.regionLeft) / body).coerceIn(0f, 8f) }
                .sorted()
            val med = rest[rest.size / 2]
            if (med >= 0.35f) hanging = med
        }
        val tokens = if (page.kind == PageKind.SCANNED) buildTokens(para.lines) else emptyList()
        val text = TextUtil.joinLines(lines.map { it.text })
        val type = if (para.isList) BlockType.LIST else BlockType.PARAGRAPH
        val lastRegionWidth = max(1f, last.regionRight - last.regionLeft)
        addBlock(
            type = type,
            bbox = lines.map { it.bbox }.unionAll(),
            leafIndex = last.leafIndex,
            lines = lines,
            tokens = tokens,
            text = text,
            fontSize = first.ref.line.fontSize,
            firstLineIndentEm = firstIndent,
            hangingIndentEm = hanging,
            spaceBeforeEm = para.spaceBeforeEm,
            alignment = TextAlignment.START,
            lastLineFillRatio = (last.ref.line.bbox.width / lastRegionWidth).coerceIn(0f, 1f),
        )
    }

    // ------------------------------------------------------------------
    // Single line / atomic blocks
    // ------------------------------------------------------------------

    private fun addSingleLineBlock(
        type: BlockType,
        ref: LineRef,
        leafIndex: Int,
        regionLeft: Float,
        regionRight: Float,
        forcedHeadingLevel: Int? = null,
    ) {
        val line = ref.line
        val text = TextUtil.normalizeLine(line.text)
        val tokens = if (page.kind == PageKind.SCANNED) buildTokens(listOf(ParaLine(ref, regionLeft, regionRight, leafIndex))) else emptyList()
        val centered = isCentered(line, regionLeft, regionRight) || (type == BlockType.CAPTION && isPageCentered(line))
        val alignment = if (centered) TextAlignment.CENTER else TextAlignment.START
        addBlock(
            type = type,
            bbox = line.bbox,
            leafIndex = leafIndex,
            lines = listOf(line),
            tokens = tokens,
            text = text,
            headingLevel = forcedHeadingLevel,
            fontSize = line.fontSize,
            spaceBeforeEm = spaceBeforeFor(line, leafIndex, bodyFontSize),
            alignment = alignment,
            lastLineFillRatio = (line.bbox.width / max(1f, regionRight - regionLeft)).coerceIn(0f, 1f),
        )
    }

    private fun addBlock(
        type: BlockType,
        bbox: RectF,
        leafIndex: Int,
        lines: List<SourceLine> = emptyList(),
        tokens: List<SourceToken> = emptyList(),
        text: String = "",
        headingLevel: Int? = null,
        fontSize: Float = 0f,
        firstLineIndentEm: Float = 0f,
        hangingIndentEm: Float = 0f,
        spaceBeforeEm: Float = 0f,
        spaceAfterEm: Float = 0f,
        alignment: TextAlignment = TextAlignment.START,
        sourceObject: SourceObject? = null,
        captionNumber: String? = null,
        lastLineFillRatio: Float = 1f,
    ) {
        val block = LayoutBlock(
            id = "p${page.pageIndex}-b${blocks.size}",
            type = type,
            pageIndex = page.pageIndex,
            order = blocks.size,
            bbox = bbox,
            lines = lines,
            tokens = tokens,
            text = text,
            headingLevel = headingLevel,
            fontSize = fontSize,
            firstLineIndentEm = firstLineIndentEm,
            hangingIndentEm = hangingIndentEm,
            spaceBeforeEm = spaceBeforeEm,
            spaceAfterEm = spaceAfterEm,
            alignment = alignment,
            sourceObject = sourceObject,
            captionNumber = captionNumber,
            lastLineFillRatio = lastLineFillRatio,
        )
        blocks.add(block)
        lastBlockBottom = bbox.bottom
        lastBlockLeafIndex = leafIndex
    }

    private fun spaceBeforeFor(line: SourceLine, leafIndex: Int, body: Float): Float {
        if (lastBlockLeafIndex != leafIndex || lastBlockBottom.isNaN()) return 0f
        val gap = line.bbox.top - lastBlockBottom
        if (gap <= 0f) return 0f
        return (gap / max(1f, body)).coerceIn(0f, 2.5f)
    }

    // ------------------------------------------------------------------
    // Detection helpers
    // ------------------------------------------------------------------

    private fun isCaptionLine(line: SourceLine, text: String, regionLeft: Float, regionRight: Float): Boolean {
        val regionWidth = max(1f, regionRight - regionLeft)
        val centered = isCentered(line, regionLeft, regionRight) || isPageCentered(line)
        val compactLen = text.count { !it.isWhitespace() }
        val caption = TextUtil.captionRef(text)
        if (caption != null) {
            val short = compactLen <= 90 && line.bbox.width < 0.80f * page.width
            if (!short) return false
            val verticalWindow = max(5.5f * line.bbox.height, 24f)
            val nearObject = flowObjects.any { o ->
                val above = line.bbox.top - o.bbox.bottom
                val below = o.bbox.top - line.bbox.bottom
                val near = (above in -2f..verticalWindow) || (below in -2f..verticalWindow)
                val aligned = line.bbox.intersects(o.bbox) ||
                    abs(line.bbox.centerX - o.bbox.centerX) < 0.4f * max(o.bbox.width, line.bbox.width)
                near && aligned
            }
            return centered || nearObject || line.bbox.width < 0.7f * regionWidth
        }
        if (TextUtil.startsWithSubCaption(text)) {
            // Sub-captions like "(a) ..." are captions when next to a figure.
            return flowObjects.any { o ->
                val above = line.bbox.top - o.bbox.bottom
                val below = o.bbox.top - line.bbox.bottom
                val near = (above in -2f..(2.5f * line.bbox.height)) || (below in -2f..(2.5f * line.bbox.height))
                val horizontallyAligned = line.bbox.intersects(o.bbox) ||
                    abs(line.bbox.centerX - o.bbox.centerX) < 0.35f * max(o.bbox.width, line.bbox.width)
                near && horizontallyAligned
            }
        }
        return false
    }

    private fun isHeadingLine(
        line: SourceLine,
        text: String,
        regionLeft: Float,
        regionRight: Float,
        bodyFont: Float,
        isolatedLeaf: Boolean = false,
    ): Boolean {
        val compactText = text.filterNot { it.isWhitespace() }
        val compactLen = compactText.length
        if (compactLen == 0 || compactLen > 80) return false
        if (TextUtil.isCaptionText(text) && compactLen > 20) return false
        val ratio = line.fontSize / max(1f, bodyFont)
        // Scanned book titles are often only slightly larger than body text
        // and OCR gives no bold flag. A short, isolated top-of-page line is a
        // strong title signal (page 1 of the low-quality scan sample).
        if (isolatedLeaf && line.bbox.top < page.height * 0.10f &&
            line.bbox.top <= pageContentTop + line.bbox.height * 1.5f && compactLen <= 40 &&
            !TextUtil.endsWithTerminal(text) && ratio >= 1.05f
        ) return true
        if (page.kind == PageKind.SCANNED) {
            // OCR line-box heights fluctuate by tens of percent, and OCR gives
            // no font-weight flag. Size alone is therefore not enough for a
            // scanned heading: require an additional structural cue.
            val regionWidth = max(1f, regionRight - regionLeft)
            val centered = (abs(line.bbox.centerX - (regionLeft + regionRight) / 2f) <= max(3f, regionWidth * 0.05f) &&
                line.bbox.width < 0.75f * regionWidth) ||
                (abs(line.bbox.centerX - page.width / 2f) <= page.width * 0.05f && line.bbox.width < page.width * 0.72f)
            val numbered = Regex("^\\d+(?:[.．·]\\d+)*(?:\\s|、|[\\u4e00-\\u9fff])").containsMatchIn(compactText) ||
                Regex("^第[一二三四五六七八九十百]+[章节部分]").containsMatchIn(compactText)
            val lastChar = text.trimEnd().lastOrNull()
            val endsSentence = lastChar != null && lastChar in "。！？!?"
            if (endsSentence) return false
            if (numbered && ratio >= 1.12f && compactLen <= 40) return true
            if (ratio >= 1.28f && compactLen <= 40 && (isolatedLeaf || centered || numbered)) return true
            if (ratio >= 1.5f && compactLen <= 60) return true
            return false
        }
        if (ratio >= 1.12f && compactLen <= 60) return true
        if (ratio >= 1.05f && line.bold && !bodyMostlyBold && compactLen <= 40 && !TextUtil.endsWithTerminal(text)) return true
        if (line.bold && !bodyMostlyBold && ratio <= 1.12f && compactLen <= 28 && !TextUtil.endsWithTerminal(text) &&
            line.bbox.width < 0.62f * max(1f, regionRight - regionLeft)
        ) return true
        return false
    }

    private fun assignHeadingLevels(bodyFont: Float) {
        val indices = blocks.indices.filter { blocks[it].type == BlockType.HEADING }
        if (indices.isEmpty()) return
        for (i in indices) {
            val b = blocks[i]
            if (b.headingLevel != null) continue
            val ratio = b.fontSize / max(1f, bodyFont)
            val level = when {
                ratio >= 1.6f -> 1
                ratio >= 1.28f -> 2
                else -> 3
            }
            blocks[i] = b.copy(headingLevel = level)
        }
    }

    /**
     * A large multi-line title can be emitted as several one-line HEADING
     * blocks (an OCR line or layout hint interrupts it). Keeping those as
     * separate blocks makes each fragment rewrap independently and leaves an
     * artificial gap in the middle. Merge only tightly stacked headings of
     * the same level, which leaves genuinely separate section headings alone.
     */
    private fun mergeAdjacentHeadingLines() {
        if (blocks.size < 2) return
        val merged = ArrayList<LayoutBlock>(blocks.size)
        for (block in blocks) {
            val previous = merged.lastOrNull()
            if (previous != null && headingContinues(previous, block)) {
                val lines = previous.lines + block.lines
                val referenceHeight = max(
                    1f,
                    medianOrNull(lines.map { it.bbox.height }.filter { it > 0f })
                        ?: previous.fontSize,
                )
                val tokens = ArrayList<SourceToken>(previous.tokens.size + block.tokens.size + 1)
                // Keep each source line's measured reference so tight heading
                // lines with slightly different glyph heights still normalize
                // to the same target size in the renderer.
                tokens.addAll(previous.tokens)
                val separatorReference = block.tokens.firstOrNull()?.lineHeight
                    ?: previous.tokens.lastOrNull()?.lineHeight
                    ?: referenceHeight
                if (TextUtil.needsTokenSpace(previous.text, block.text) &&
                    tokens.isNotEmpty() && !tokens.last().isWhitespace
                ) {
                    val first = block.tokens.firstOrNull()
                    tokens.add(
                        SourceToken(
                            text = " ",
                            bbox = RectF(previous.bbox.right, previous.bbox.top, previous.bbox.right + 0.3f * referenceHeight, previous.bbox.bottom),
                            lineTop = first?.lineTop ?: previous.bbox.top,
                            lineHeight = separatorReference,
                            lineBottom = first?.lineBottom ?: (previous.bbox.top + referenceHeight),
                            pageIndex = page.pageIndex,
                            isWhitespace = true,
                            canBreakBefore = false,
                        ),
                    )
                }
                tokens.addAll(block.tokens)
                merged[merged.lastIndex] = previous.copy(
                    bbox = RectF(
                        min(previous.bbox.left, block.bbox.left),
                        min(previous.bbox.top, block.bbox.top),
                        max(previous.bbox.right, block.bbox.right),
                        max(previous.bbox.bottom, block.bbox.bottom),
                    ),
                    lines = lines,
                    tokens = tokens,
                    text = TextUtil.joinTwoLines(previous.text, block.text),
                    alignment = if (previous.alignment == TextAlignment.CENTER || block.alignment == TextAlignment.CENTER) {
                        TextAlignment.CENTER
                    } else {
                        previous.alignment
                    },
                    lastLineFillRatio = block.lastLineFillRatio,
                )
            } else {
                merged.add(block)
            }
        }
        blocks.clear()
        blocks.addAll(merged)
    }

    /**
     * Recovery pass for adjacent normal paragraph blocks that typography says
     * are one paragraph: a full previous line without strong sentence-ending
     * punctuation, followed at normal line pitch by an unindented, same-style
     * line in the same text column. Hard semantic/style/large-spacing barriers
     * always win; this pass only merges, never splits.
     */
    private fun mergeConservativeParagraphFragments() {
        if (blocks.size < 2) return
        val textLines = blocks.flatMap { it.lines }
        val merged = ArrayList<LayoutBlock>(blocks.size)

        fun columnMetrics(line: SourceLine): Pair<Float, Float> {
            val font = max(1f, line.fontSize)
            var fullWidth = line.bbox.width
            var leftBoundary = line.bbox.left
            for (candidate in textLines) {
                if (candidate.text.isBlank()) continue
                val cf = max(1f, candidate.fontSize)
                if (abs(cf - font) > max(1.5f, 0.22f * max(cf, font))) continue
                val overlap = min(line.bbox.right, candidate.bbox.right) -
                    max(line.bbox.left, candidate.bbox.left)
                val minWidth = min(line.bbox.width, candidate.bbox.width)
                if (minWidth <= 0f || overlap < 0.45f * minWidth) continue
                fullWidth = max(fullWidth, candidate.bbox.width)
                leftBoundary = min(leftBoundary, candidate.bbox.left)
            }
            return max(1f, fullWidth) to leftBoundary
        }

        fun typicalPitch(block: LayoutBlock): Float? {
            if (block.lines.size < 2) return null
            val pitches = block.lines.zipWithNext().map { (a, b) -> b.bbox.top - a.bbox.top }.filter { it > 0f }
            return medianOrNull(pitches)
        }

        fun shouldMerge(previous: LayoutBlock, current: LayoutBlock): Boolean {
            if (previous.lines.isEmpty() || current.lines.isEmpty()) return false
            val prevLast = previous.lines.last()
            val curFirst = current.lines.first()
            val prevFont = previous.fontSize
            val curFont = current.fontSize
            val (fullWidth, _) = columnMetrics(prevLast)
            val (_, columnLeft) = columnMetrics(curFirst)
            val horizontalOverlap = min(prevLast.bbox.right, curFirst.bbox.right) -
                max(prevLast.bbox.left, curFirst.bbox.left)
            val minLineWidth = min(prevLast.bbox.width, curFirst.bbox.width)
            val sameTextColumn = minLineWidth > 0f && horizontalOverlap >= 0.45f * minLineWidth
            val typical = medianOrNull(listOfNotNull(typicalPitch(previous), typicalPitch(current)))
                ?: (max(prevFont, curFont) * 1.65f)
            return ParagraphMergeEstimator.shouldMerge(
                ParagraphMergeEvidence(
                    previousIsParagraph = previous.type == BlockType.PARAGRAPH,
                    currentIsParagraph = current.type == BlockType.PARAGRAPH,
                    previousAlignment = previous.alignment,
                    currentAlignment = current.alignment,
                    previousFontSize = previous.fontSize,
                    currentFontSize = current.fontSize,
                    previousText = previous.text,
                    currentText = current.text,
                    currentFirstLineIndentEm = current.firstLineIndentEm,
                    previousLastLineWidth = prevLast.bbox.width,
                    columnFullWidth = fullWidth,
                    currentFirstLineLeft = curFirst.bbox.left,
                    columnLeft = columnLeft,
                    boundaryBaselinePitch = curFirst.bbox.top - prevLast.bbox.top,
                    typicalBaselinePitch = typical,
                    sameTextColumn = sameTextColumn,
                ),
            )
        }

        fun mergeTwo(previous: LayoutBlock, current: LayoutBlock): LayoutBlock {
            return ParagraphBlockMerger.merge(previous, current, page.pageIndex, page.kind == PageKind.SCANNED)
        }

        for (block in blocks) {
            val previous = merged.lastOrNull()
            if (previous != null && shouldMerge(previous, block)) {
                merged[merged.lastIndex] = mergeTwo(previous, block)
            } else {
                merged.add(block)
            }
        }
        blocks.clear()
        blocks.addAll(merged.mapIndexed { index, block ->
            if (block.order == index) block else block.copy(order = index)
        })
    }

    private fun headingContinues(previous: LayoutBlock, current: LayoutBlock): Boolean {
        if (previous.type != BlockType.HEADING || current.type != BlockType.HEADING) return false
        if (previous.headingLevel != current.headingLevel) return false
        if (previous.lines.isEmpty() || current.lines.isEmpty()) return false
        val gap = current.bbox.top - previous.bbox.bottom
        val previousHeight = previous.lines.last().bbox.height
        val currentHeight = current.lines.first().bbox.height
        val maxGap = 0.45f * min(max(1f, previousHeight), max(1f, currentHeight))
        return gap >= -0.5f * min(previousHeight, currentHeight) && gap <= maxGap
    }

    private fun isCentered(line: SourceLine, regionLeft: Float, regionRight: Float): Boolean {
        val width = max(1f, regionRight - regionLeft)
        val center = (regionLeft + regionRight) / 2f
        return abs(line.bbox.centerX - center) <= max(4f, width * 0.07f) && line.bbox.width < width * 0.92f
    }

    private fun isPageCentered(line: SourceLine): Boolean =
        abs(line.bbox.centerX - page.width / 2f) <= max(6f, page.width * 0.06f) &&
            line.bbox.width < page.width * 0.8f

    private fun estimateBodyFont(lines: List<SourceLine>): Float = weightedFontMode(lines) ?: 12f

    private fun isBodyMostlyBold(lines: List<SourceLine>, bodyFont: Float): Boolean {
        val candidates = lines.filter { abs(it.fontSize - bodyFont) <= 0.15f * bodyFont && it.text.length > 8 }
        if (candidates.isEmpty()) return false
        return candidates.count { it.bold } > candidates.size / 2
    }

    // ------------------------------------------------------------------
    // Table detection (OCR element geometry)
    // ------------------------------------------------------------------

    private fun detectTableRuns(refs: List<LineRef>): List<List<LineRef>> {
        if (refs.size < 3) return emptyList()
        val candidate = BooleanArray(refs.size) { i -> isTableRowCandidate(refs[i].line) }
        val result = ArrayList<List<LineRef>>()
        var i = 0
        while (i < refs.size) {
            if (!candidate[i]) {
                i++
                continue
            }
            var j = i + 1
            while (j < refs.size && candidate[j] && isTableRowNeighbor(refs[j - 1].line, refs[j].line)) j++
            if (j - i >= 3) {
                val run = refs.subList(i, j).toList()
                if (validateTableRows(run)) result.add(run)
            }
            i = j
        }
        return result
    }

    private fun isTableRowCandidate(line: SourceLine): Boolean {
        val elements = line.elements.filter { !it.isImage && it.text.isNotBlank() }.sortedBy { it.bbox.left }
        if (elements.size < 2) return false
        val text = TextUtil.normalizeLine(line.text)
        if (text.isEmpty() || text.length > 100) return false
        if (TextUtil.captionRef(text) != null) return false
        if (TextUtil.looksLikeDisplayFormula(text, 0.5f, true)) return false
        var maxGap = 0f
        for (k in 1 until elements.size) {
            maxGap = max(maxGap, elements[k].bbox.left - elements[k - 1].bbox.right)
        }
        val threshold = max(2.0f * line.fontSize, 10f)
        return maxGap >= threshold
    }

    private fun isTableRowNeighbor(a: SourceLine, b: SourceLine): Boolean {
        val gap = b.bbox.top - a.bbox.bottom
        val height = max(a.bbox.height, b.bbox.height)
        return gap <= max(2.0f * height, 8f) && abs(a.fontSize - b.fontSize) <= 0.25f * max(a.fontSize, 1f)
    }

    private fun validateTableRows(run: List<LineRef>): Boolean {
        val rows = run.map { r ->
            r.line.elements.filter { !it.isImage && it.text.isNotBlank() }.sortedBy { it.bbox.left }
        }
        if (rows.any { it.size < 2 }) return false

        val tolerance = max(6f, (rows.map { row -> row.first().bbox.height }.sum() / rows.size) * 0.8f)
        val allXs = rows.flatten().map { it.bbox.left }.sorted()
        val clusters = ArrayList<Float>()
        var sum = 0f
        var count = 0
        var last = allXs.first()
        for (x in allXs) {
            if (count > 0 && x - last > tolerance) {
                clusters.add(sum / count)
                sum = 0f
                count = 0
            }
            sum += x
            count++
            last = x
        }
        if (count > 0) clusters.add(sum / count)
        if (clusters.size < 2) return false

        var multiColumnRows = 0
        for (row in rows) {
            val used = row.map { el ->
                clusters.indices.minByOrNull { abs(clusters[it] - el.bbox.left) }
            }.filterNotNull().toSet()
            if (used.size >= 2) multiColumnRows++
        }
        return multiColumnRows >= 3
    }

    // ------------------------------------------------------------------
    // Display formula detection (OCR line geometry)
    // ------------------------------------------------------------------

    private fun detectFormulaRuns(
        refs: List<LineRef>,
        regionLeft: Float,
        regionRight: Float,
    ): List<List<LineRef>> {
        if (refs.isEmpty()) return emptyList()
        val regionWidth = max(1f, regionRight - regionLeft)
        val result = ArrayList<List<LineRef>>()
        var current = ArrayList<LineRef>()
        for (ref in refs) {
            val line = ref.line
            val text = TextUtil.normalizeLine(line.text)
            val centered = abs(line.bbox.centerX - (regionLeft + regionRight) / 2f) <= max(4f, regionWidth * 0.08f)
            val ratio = line.bbox.width / regionWidth
            val formula = TextUtil.looksLikeDisplayFormula(text, ratio, centered)
            if (formula) {
                if (current.isNotEmpty()) {
                    val prev = current.last().line
                    val gap = line.bbox.top - prev.bbox.bottom
                    val tooFar = gap > 1.3f * line.bbox.height
                    val sizeJump = abs(line.fontSize - prev.fontSize) > 0.25f * max(prev.fontSize, 1f)
                    if (tooFar || sizeJump) {
                        result.add(current)
                        current = ArrayList()
                    }
                }
                current.add(ref)
            } else if (current.isNotEmpty()) {
                result.add(current)
                current = ArrayList()
            }
        }
        if (current.isNotEmpty()) result.add(current)
        return result
    }

    // ------------------------------------------------------------------
    // Inline image attachment
    // ------------------------------------------------------------------

    private fun attachInlineObject(obj: SourceObject, lines: MutableList<SourceLine>, medianLineHeight: Float): Boolean {
        if (page.kind != PageKind.SCANNED) return false
        if (obj.bbox.height > 2.2f * medianLineHeight || obj.bbox.width > 0.5f * page.width) return false
        var bestIndex = -1
        var bestOverlap = 0f
        for (i in lines.indices) {
            val l = lines[i]
            if (l.elements.isEmpty()) continue
            val overlap = l.bbox.intersectionArea(obj.bbox)
            if (overlap > bestOverlap && overlap >= 0.35f * obj.bbox.area &&
                l.bbox.left - 8f <= obj.bbox.centerX && obj.bbox.centerX <= l.bbox.right + 8f
            ) {
                bestOverlap = overlap
                bestIndex = i
            }
        }
        if (bestIndex < 0) return false
        val line = lines[bestIndex]
        val alreadyCovered = line.elements.any { it.isImage || it.bbox.intersectionArea(obj.bbox) >= 0.3f * obj.bbox.area }
        if (alreadyCovered) return true
        val elements = (line.elements + SourceElement("", obj.bbox, isImage = true)).sortedBy { it.bbox.left }
        lines[bestIndex] = line.copy(elements = elements)
        return true
    }

    // ------------------------------------------------------------------
    // Token stream construction for OCR-based reflow
    // ------------------------------------------------------------------

    private fun buildTokens(paraLines: List<ParaLine>): List<SourceToken> {
        val out = ArrayList<SourceToken>()
        var lastNonSpaceText = ""
        var firstLine = true
        // Prefer the measured Han ink-height reference attached to each OCR
        // line. Lines with no reliable measurement fall back to the median of
        // measured siblings, then to the legacy OCR box-height median.
        val measuredReferences = paraLines.map { it.ref.line.referenceLineHeight }.filter { it > 0f }
        val fallbackReferenceLineHeight = max(
            1f,
            medianOrNull(measuredReferences)
                ?: medianOrNull(paraLines.map { it.ref.line.bbox.height }.filter { it > 0f })
                ?: (paraLines.firstOrNull()?.ref?.line?.bbox?.height ?: 1f),
        )

        fun addSpace(line: SourceLine, lineHeight: Float) {
            if (out.isEmpty() || out.last().isWhitespace) return
            out.add(
                SourceToken(
                    text = " ",
                    bbox = RectF(line.bbox.left, line.bbox.top, line.bbox.left + 0.3f * line.bbox.height, line.bbox.bottom),
                    lineTop = line.bbox.top,
                    lineHeight = lineHeight,
                    lineBottom = line.bbox.bottom,
                    pageIndex = page.pageIndex,
                    isWhitespace = true,
                    canBreakBefore = false,
                ),
            )
        }

        for (entry in paraLines) {
            val line = entry.ref.line
            val lineTop = line.bbox.top
            val rawLineHeight = max(1f, line.bbox.height)
            val lineHeight = entry.ref.line.referenceLineHeight.takeIf { it > 0f } ?: fallbackReferenceLineHeight
            val lineBottom = line.bbox.bottom
            var elements = line.elements.filter { it.isImage || it.text.isNotBlank() }.sortedBy { it.bbox.left }
            if (elements.isEmpty()) {
                val t = TextUtil.normalizeLine(line.text)
                if (t.isNotEmpty()) elements = listOf(SourceElement(t, line.bbox))
            }
            if (elements.isEmpty()) continue

            if (!firstLine) {
                val firstText = TextUtil.normalizeLine(elements.first().text)
                if (lastNonSpaceText.isNotEmpty() && firstText.isNotEmpty() &&
                    TextUtil.needsTokenSpace(lastNonSpaceText, firstText)
                ) {
                    addSpace(line, lineHeight)
                }
            }
            firstLine = false

            var previousElement: SourceElement? = null
            for (element in elements) {
                if (element.isImage) {
                    if (previousElement != null && element.bbox.left - previousElement.bbox.right > 0.2f * rawLineHeight) addSpace(line, lineHeight)
                    out.add(
                        SourceToken(
                            text = "",
                            bbox = element.bbox,
                            lineTop = lineTop,
                            lineHeight = lineHeight,
                            lineBottom = lineBottom,
                            pageIndex = page.pageIndex,
                            isImage = true,
                            canBreakBefore = out.lastOrNull()?.isWhitespace == true,
                        ),
                    )
                    previousElement = element
                    continue
                }
                val pieces = splitOnSpaces(element)
                for ((pieceIndex, piece) in pieces.withIndex()) {
                    if (pieceIndex > 0) addSpace(line, lineHeight)
                    val pieceText = TextUtil.normalizeLine(piece.text)
                    if (pieceText.isEmpty()) continue
                    if (previousElement != null && pieceIndex == 0) {
                        val explicitSpace = element.spaceBefore
                        if (explicitSpace == true) {
                            addSpace(line, lineHeight)
                        } else if (explicitSpace == null) {
                            val gap = piece.bbox.left - previousElement.bbox.right
                            val boundaryCjk = lastCharIsCjk(lastNonSpaceText) && TextUtil.isCjk(pieceText.first())
                            if (gap > 0.2f * rawLineHeight && !boundaryCjk) addSpace(line, lineHeight)
                        }
                    }

                    val subElements = if (element.preSplit) listOf(piece) else splitReflowUnits(piece)
                    for (sub in subElements) {
                        val subText = TextUtil.normalizeLine(sub.text)
                        if (subText.isEmpty()) continue
                        val prevToken = out.lastOrNull()
                        val breakBefore = prevToken == null || prevToken.isWhitespace ||
                            TextUtil.isCjk(prevToken.text.lastOrNull() ?: ' ') || TextUtil.isCjk(subText.first())
                        out.add(
                            SourceToken(
                                text = subText,
                                bbox = sub.bbox,
                                lineTop = lineTop,
                                lineHeight = lineHeight,
                                lineBottom = lineBottom,
                                pageIndex = page.pageIndex,
                                canBreakBefore = breakBefore,
                            ),
                        )
                        lastNonSpaceText = subText
                    }
                    previousElement = piece
                }
            }
        }
        return out
    }

    private fun lastCharIsCjk(text: String): Boolean = text.isNotEmpty() && TextUtil.isCjk(text.last())

    private fun splitOnSpaces(element: SourceElement): List<SourceElement> {
        val text = element.text
        val parts = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (parts.size <= 1) return listOf(element.copy(text = parts.firstOrNull() ?: ""))
        val totalWeight = parts.sumOf { part -> part.sumOf { TextUtil.charWidthEstimate(it).toDouble() } }.toFloat()
        val result = ArrayList<SourceElement>()
        var x = element.bbox.left
        for (part in parts) {
            val weight = part.sumOf { TextUtil.charWidthEstimate(it).toDouble() }.toFloat()
            val width = element.bbox.width * weight / max(0.001f, totalWeight)
            result.add(element.copy(text = part, bbox = RectF(x, element.bbox.top, x + width, element.bbox.bottom)))
            x += width
        }
        return result
    }

    /**
     * ML Kit often returns a complete Chinese phrase (sometimes mixed with
     * Latin text, units or punctuation) as one element. Treating that element
     * as one crop token makes it impossible to wrap: the token is wider than
     * the reading column and gets clipped at the right edge. Split it into
     * individual CJK glyphs plus short non-CJK runs (words/numbers), and
     * distribute the original OCR bounding box proportionally.
     *
     * The source is an image, so a sub-token keeps its own slice of the OCR
     * box as its crop. Keeping Latin/digit runs together preserves units such
     * as "10kV" and ordinary English words while still allowing line breaks
     * between them and Chinese characters.
     */
    private fun splitReflowUnits(element: SourceElement): List<SourceElement> {
        val text = element.text
        if (text.length <= 1) return listOf(element)
        val ranges = ArrayList<IntRange>()
        var start = 0
        while (start < text.length) {
            var end = start + 1
            if (!TextUtil.isCjk(text[start])) {
                while (end < text.length && !TextUtil.isCjk(text[end])) end++
            }
            ranges.add(start until end)
            start = end
        }
        if (ranges.size <= 1) return listOf(element)

        val weights = ranges.map { range ->
            range.sumOf { index -> TextUtil.charWidthEstimate(text[index]).toDouble() }.toFloat().coerceAtLeast(0.01f)
        }
        val totalWeight = weights.sum().coerceAtLeast(0.01f)
        val result = ArrayList<SourceElement>(ranges.size)
        var x = element.bbox.left
        for ((index, range) in ranges.withIndex()) {
            val nextX = if (index == ranges.lastIndex) {
                element.bbox.right
            } else {
                x + element.bbox.width * weights[index] / totalWeight
            }
            result.add(
                SourceElement(
                    text.substring(range),
                    RectF(x, element.bbox.top, nextX, element.bbox.bottom),
                ),
            )
            x = nextX
        }
        return result
    }

    private fun buildPageLayout(bodyFont: Float, extraExcluded: List<ExcludedLine>): PageLayout {
        val figureRegions = blocks.filter { it.type == BlockType.FIGURE || it.type == BlockType.TABLE || it.type == BlockType.FORMULA }
            .map { it.bbox }
        return PageLayout(
            pageIndex = page.pageIndex,
            width = page.width,
            height = page.height,
            kind = page.kind,
            blocks = blocks.toList(),
            excludedLines = extraExcluded,
            figureRegions = figureRegions,
            bodyFontSize = bodyFont,
        )
    }
}

fun weightedFontMode(lines: List<SourceLine>): Float? {
    val weights = HashMap<Int, Int>()
    for (line in lines) {
        if (line.fontSize <= 0f) continue
        val key = (line.fontSize * 2f).roundToInt()
        val weight = max(1, line.text.length)
        weights[key] = (weights[key] ?: 0) + weight
    }
    val best = weights.maxByOrNull { it.value } ?: return null
    return best.key / 2f
}

fun medianOrNull(values: List<Float>): Float? {
    if (values.isEmpty()) return null
    val sorted = values.sorted()
    val mid = sorted.size / 2
    return if (sorted.size % 2 == 0) (sorted[mid - 1] + sorted[mid]) / 2f else sorted[mid]
}
