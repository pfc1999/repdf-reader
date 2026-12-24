package com.repdf.core

import kotlin.math.max

/**
 * Converts the layout model into the document model consumed by the reader UI.
 * Hybrid rendering is represented here:
 *  - NATIVE pages produce re-typeset text runs (vector text, crisp at any size),
 *  - SCANNED/outline pages produce crop tokens (original pixels, re-wrapped),
 *  - figures, tables and display formulas are always crop blocks.
 */
object ReflowBuilder {

    private const val MAX_GROUP_SPAN = 24

    fun build(layout: DocumentLayout): ReflowDocument {
        val bodyFontByPage = layout.pages.associate { it.pageIndex to it.bodyFontSize }
        var blocks = layout.blocks.map { toReflowBlock(it, bodyFontByPage[it.pageIndex] ?: 12f) }
        blocks = mergeCrossPage(blocks)
        val items = itemize(blocks)
        return ReflowDocument(
            items = items,
            blocks = blocks,
            groups = layout.groups,
            pageCount = layout.pages.size,
        )
    }

    private fun toReflowBlock(block: LayoutBlock, bodyFontSize: Float): ReflowBlock {
        val kind = when (block.type) {
            BlockType.HEADING -> ReflowBlockType.HEADING
            BlockType.PARAGRAPH -> ReflowBlockType.PARAGRAPH
            BlockType.CAPTION -> ReflowBlockType.CAPTION
            BlockType.LIST -> ReflowBlockType.LIST
            BlockType.FOOTNOTE -> ReflowBlockType.FOOTNOTE
            BlockType.FIGURE -> ReflowBlockType.FIGURE
            BlockType.TABLE -> ReflowBlockType.TABLE
            BlockType.FORMULA -> ReflowBlockType.FORMULA
        }
        val content: ReflowContent = when (block.type) {
            BlockType.FIGURE, BlockType.TABLE, BlockType.FORMULA -> {
                val bbox = block.bbox
                CropBlockContent(
                    crop = bbox,
                    widthPt = bbox.width,
                    heightPt = bbox.height,
                    sourceKind = block.sourceObject?.kind,
                )
            }

            else -> {
                val nativePage = block.tokens.isEmpty() && block.lines.any { it.runs.isNotEmpty() || it.elements.isEmpty() }
                if (nativePage) {
                    val (text, runs) = buildNativeContent(block)
                    NativeBlockContent(text, runs)
                } else {
                    val tokens = block.tokens.map { t ->
                        OcrToken(
                            text = t.text,
                            crop = if (t.isWhitespace) null else t.bbox,
                            lineTop = t.lineTop,
                            lineHeight = t.lineHeight,
                            lineBottom = t.lineBottom,
                            pageIndex = t.pageIndex,
                            isWhitespace = t.isWhitespace,
                            isImage = t.isImage,
                            canBreakBefore = t.canBreakBefore,
                        )
                    }
                    ScannedBlockContent(tokens, block.text)
                }
            }
        }
        return ReflowBlock(
            id = block.id,
            kind = kind,
            content = content,
            pageIndex = block.pageIndex,
            sourceBbox = block.bbox,
            groupId = block.groupId,
            headingLevel = block.headingLevel,
            alignment = block.alignment,
            firstLineIndentEm = block.firstLineIndentEm,
            hangingIndentEm = block.hangingIndentEm,
            spaceBeforeEm = block.spaceBeforeEm,
            spaceAfterEm = block.spaceAfterEm,
            lastLineFillRatio = block.lastLineFillRatio,
            lastLineNearlyFull = block.lastLineNearlyFull,
        )
    }

    private fun buildNativeContent(block: LayoutBlock): Pair<String, List<NativeRun>> {
        val lines = block.lines
        if (lines.isEmpty()) return block.text to listOf(NativeRun(block.text))

        val baseSize = max(1f, lines.first().fontSize)
        val runs = ArrayList<NativeRun>()
        var previousLineText = ""

        fun appendRun(run: NativeRun) {
            val last = runs.lastOrNull()
            if (last != null && last.fontSizeEm == run.fontSizeEm && last.bold == run.bold &&
                last.italic == run.italic && last.monospace == run.monospace
            ) {
                runs[runs.size - 1] = last.copy(text = last.text + run.text)
            } else {
                runs.add(run)
            }
        }

        for (line in lines) {
            val lineText = TextUtil.normalizeLine(line.text)
            if (lineText.isEmpty()) continue
            if (runs.isNotEmpty()) {
                val joined = TextUtil.joinTwoLines(previousLineText, lineText)
                when {
                    joined == previousLineText + lineText -> Unit
                    joined == previousLineText.dropLast(1) + lineText -> {
                        // De-hyphenation: remove the trailing hyphen from the
                        // previous run, then continue without a space.
                        val last = runs.last()
                        if (last.text.endsWith("-")) runs[runs.size - 1] = last.copy(text = last.text.dropLast(1))
                    }
                    else -> appendRun(NativeRun(" ", fontSizeEm = runs.last().fontSizeEm, bold = runs.last().bold, italic = runs.last().italic, monospace = runs.last().monospace))
                }
            }

            val lineRuns = line.runs
            if (lineRuns.isEmpty()) {
                appendRun(
                    NativeRun(
                        text = lineText,
                        fontSizeEm = (line.fontSize / baseSize).coerceIn(0.6f, 2.2f),
                        bold = line.bold || block.type == BlockType.HEADING,
                        italic = line.italic,
                    ),
                )
            } else {
                val concatenated = TextUtil.normalizeLine(lineRuns.joinToString("") { it.text })
                if (concatenated != lineText) {
                    appendRun(
                        NativeRun(
                            text = lineText,
                            fontSizeEm = (line.fontSize / baseSize).coerceIn(0.6f, 2.2f),
                            bold = line.bold || block.type == BlockType.HEADING,
                            italic = line.italic,
                        ),
                    )
                } else {
                    for (run in lineRuns) {
                        val t = TextUtil.normalizeLine(run.text)
                        if (t.isEmpty()) {
                            // Preserve a single space between styled runs.
                            if (run.text.isNotEmpty() && run.text.any { it.isWhitespace() } && runs.isNotEmpty()) {
                                appendRun(NativeRun(" ", fontSizeEm = runs.last().fontSizeEm))
                            }
                            continue
                        }
                        appendRun(
                            NativeRun(
                                text = t,
                                fontSizeEm = (run.style.fontSize / baseSize).coerceIn(0.6f, 2.2f),
                                bold = run.style.bold || block.type == BlockType.HEADING,
                                italic = run.style.italic,
                                monospace = run.style.monospace,
                            ),
                        )
                    }
                }
            }
            previousLineText = lineText
        }
        if (runs.isEmpty()) runs.add(NativeRun(block.text))
        return runs.joinToString("") { it.text } to runs
    }

    // ------------------------------------------------------------------
    // Cross-page paragraph continuation
    // ------------------------------------------------------------------

    private fun mergeCrossPage(blocks: List<ReflowBlock>): List<ReflowBlock> {
        if (blocks.size < 2) return blocks
        val result = ArrayList<ReflowBlock>()
        for (block in blocks) {
            val previous = result.lastOrNull()
            if (previous != null && canMergeAcrossPage(previous, block)) {
                result[result.size - 1] = merge(previous, block)
            } else {
                result.add(block)
            }
        }
        return result
    }

    private fun canMergeAcrossPage(previous: ReflowBlock, current: ReflowBlock): Boolean {
        if (previous.pageIndex >= current.pageIndex) return false
        if (previous.kind != ReflowBlockType.PARAGRAPH && previous.kind != ReflowBlockType.LIST) return false
        if (current.kind != ReflowBlockType.PARAGRAPH && current.kind != ReflowBlockType.LIST) return false
        if (previous.lastLineFillRatio < 0.78f) return false
        if (current.firstLineIndentEm >= 0.4f) return false
        if (previous.groupId != null || current.groupId != null) return false
        val previousText = contentText(previous)
        val currentText = contentText(current)
        if (TextUtil.endsWithTerminal(previousText)) return false
        if (currentText.isEmpty()) return false
        if (TextUtil.isListParagraph(currentText)) return false
        // Only merge the same rendering family.
        if ((previous.content is NativeBlockContent) != (current.content is NativeBlockContent)) return false
        return true
    }

    private fun contentText(block: ReflowBlock): String = when (val c = block.content) {
        is NativeBlockContent -> c.text
        is ScannedBlockContent -> c.text
        is CropBlockContent -> ""
    }

    private fun merge(previous: ReflowBlock, current: ReflowBlock): ReflowBlock {
        val prevText = contentText(previous)
        val curText = contentText(current)
        val content: ReflowContent = when {
            previous.content is NativeBlockContent && current.content is NativeBlockContent -> {
                val prev = previous.content as NativeBlockContent
                val cur = current.content as NativeBlockContent
                val runs = ArrayList<NativeRun>()
                val joined = TextUtil.joinTwoLines(prevText, curText)
                val needsSpace = joined == prevText + " " + curText
                val dehyphenate = joined == prevText.dropLast(1) + curText
                var prevRuns = prev.runs
                if (dehyphenate && prevRuns.isNotEmpty()) {
                    val last = prevRuns.last()
                    if (last.text.endsWith("-")) prevRuns = prevRuns.dropLast(1) + last.copy(text = last.text.dropLast(1))
                }
                runs.addAll(prevRuns)
                if (needsSpace) runs.add(NativeRun(" ", fontSizeEm = prevRuns.lastOrNull()?.fontSizeEm ?: 1f))
                runs.addAll(cur.runs)
                NativeBlockContent(runs.joinToString("") { it.text }, runs)
            }

            previous.content is ScannedBlockContent && current.content is ScannedBlockContent -> {
                val prev = previous.content as ScannedBlockContent
                val cur = current.content as ScannedBlockContent
                // Each block was normalized independently from its OCR lines;
                // a cross-page continuation must use one shared typographic
                // reference or the second half suddenly changes glyph size.
                val referenceHeight = prev.tokens.firstOrNull { !it.isWhitespace }?.lineHeight
                    ?: cur.tokens.firstOrNull { !it.isWhitespace }?.lineHeight
                    ?: 1f
                val tokens = ArrayList<OcrToken>(prev.tokens.size + cur.tokens.size + 1)
                tokens.addAll(prev.tokens.map { it.copy(lineHeight = referenceHeight) })
                if (TextUtil.needsTokenSpace(prevText, curText) && tokens.isNotEmpty() && tokens.last().isWhitespace.not()) {
                    val first = cur.tokens.firstOrNull()
                    tokens.add(
                        OcrToken(
                            text = " ",
                            crop = null,
                            lineTop = first?.lineTop ?: 0f,
                            lineHeight = referenceHeight,
                            lineBottom = first?.lineBottom ?: 1f,
                            pageIndex = first?.pageIndex ?: current.pageIndex,
                            isWhitespace = true,
                            canBreakBefore = false,
                        ),
                    )
                }
                tokens.addAll(cur.tokens.map { it.copy(lineHeight = referenceHeight) })
                ScannedBlockContent(tokens, TextUtil.joinTwoLines(prevText, curText))
            }

            else -> current.content
        }
        return previous.copy(
            content = content,
            lastLineFillRatio = current.lastLineFillRatio,
            lastLineNearlyFull = current.lastLineNearlyFull,
            groupId = previous.groupId ?: current.groupId,
        )
    }

    // ------------------------------------------------------------------
    // Keep-together itemization
    // ------------------------------------------------------------------

    private fun itemize(blocks: List<ReflowBlock>): List<ReflowItem> {
        if (blocks.isEmpty()) return emptyList()
        val spans = ArrayList<IntRange>()
        val byGroup = blocks.withIndex().filter { it.value.groupId != null }.groupBy { it.value.groupId!! }
        for ((_, members) in byGroup) {
            if (members.size < 2) continue
            val min = members.minOf { it.index }
            val max = members.maxOf { it.index }
            if (max - min + 1 <= MAX_GROUP_SPAN) spans.add(min..max)
        }
        spans.sortBy { it.first }
        val merged = ArrayList<IntRange>()
        for (span in spans) {
            val last = merged.lastOrNull()
            if (last != null && span.first <= last.last + 1) {
                merged[merged.size - 1] = last.first..max(last.last, span.last)
            } else {
                merged.add(span)
            }
        }

        val items = ArrayList<ReflowItem>()
        var i = 0
        val spanByStart = merged.associateBy { it.first }
        while (i < blocks.size) {
            val span = spanByStart[i]
            if (span != null) {
                items.add(
                    ReflowItem(
                        id = "item-${blocks[span.first].id}",
                        blocks = blocks.subList(span.first, span.last + 1).toList(),
                        keepTogether = true,
                    ),
                )
                i = span.last + 1
            } else {
                items.add(ReflowItem(id = "item-${blocks[i].id}", blocks = listOf(blocks[i]), keepTogether = false))
                i++
            }
        }
        return items
    }
}
