package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ParagraphMergeEstimatorTest {
    private fun evidence(
        previousText: String = "这一行尚未结束，",
        currentText: String = "下一行继续说明。",
        previousWidth: Float = 300f,
        fullWidth: Float = 300f,
        nextLeft: Float = 50f,
        columnLeft: Float = 50f,
        pitch: Float = 18f,
        typicalPitch: Float = 18f,
    ) = ParagraphMergeEvidence(
        previousFontSize = 12f,
        currentFontSize = 12f,
        previousText = previousText,
        currentText = currentText,
        previousLastLineWidth = previousWidth,
        columnFullWidth = fullWidth,
        currentFirstLineLeft = nextLeft,
        columnLeft = columnLeft,
        boundaryBaselinePitch = pitch,
        typicalBaselinePitch = typicalPitch,
    )

    @Test
    fun `full previous line without terminal followed by unindented normal pitch merges`() {
        assertTrue(ParagraphMergeEstimator.shouldMerge(evidence()))
        // Weak in-sentence punctuation means the sentence continues.
        assertTrue(ParagraphMergeEstimator.shouldMerge(evidence(previousText = "本行末尾是逗号，")))
        assertTrue(ParagraphMergeEstimator.shouldMerge(evidence(previousText = "本行末尾是分号；")))
        // A few points of OCR left-edge jitter are not an indent.
        assertTrue(ParagraphMergeEstimator.shouldMerge(evidence(nextLeft = 52.5f)))
        assertTrue(ParagraphMergeEstimator.shouldMerge(evidence(pitch = 22f)))
    }

    @Test
    fun `strong terminal punctuation including closed quotes prevents merge`() {
        for (ending in listOf("。", "！", "？", "……", "。”", "？」", "。）", "done.")) {
            assertFalse(
                ParagraphMergeEstimator.shouldMerge(evidence(previousText = "上一句已经结束$ending")),
                "ending=$ending",
            )
        }
        // A decimal point is not sentence punctuation.
        assertTrue(ParagraphMergeEstimator.shouldMerge(evidence(previousText = "测量值为3.14")))
    }

    @Test
    fun `short previous line or visible first-line indent prevents merge`() {
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(previousWidth = 250f)))
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(nextLeft = 72f)))
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(nextLeft = 58f, columnLeft = 50f)))
    }

    @Test
    fun `paragraph gap and incompatible style or alignment keep blocks separate`() {
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(pitch = 26f)))
        assertFalse(
            ParagraphMergeEstimator.shouldMerge(evidence().copy(currentFontSize = 15f)),
        )
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence().copy(sameTextColumn = false)))
        assertFalse(
            ParagraphMergeEstimator.shouldMerge(evidence().copy(previousAlignment = TextAlignment.CENTER)),
        )
        assertFalse(
            ParagraphMergeEstimator.shouldMerge(evidence().copy(previousIsParagraph = false)),
        )
        assertFalse(
            ParagraphMergeEstimator.shouldMerge(evidence(previousText = "上一段没有句号但是段间距更大", pitch = 28f)),
        )
    }

    @Test
    fun `new list entry or explicit indent evidence prevents merge`() {
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(currentText = "1. 新的列表条目。")))
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(currentText = "• 另一条列表项目")))
        assertFalse(
            ParagraphMergeEstimator.shouldMerge(evidence().copy(currentFirstLineIndentEm = 1.5f)),
        )
        assertFalse(ParagraphMergeEstimator.shouldMerge(evidence(typicalPitch = 0f)))
    }

    private fun block(
        id: String,
        text: String,
        top: Float,
        tokenTexts: List<String>,
        lineHeight: Float = 20f,
    ): LayoutBlock {
        val tokens = tokenTexts.map { part ->
            SourceToken(
                text = part,
                bbox = RectF(40f, top, 100f, top + lineHeight),
                lineTop = top,
                lineHeight = lineHeight,
                lineBottom = top + lineHeight,
                pageIndex = 0,
                isWhitespace = part.isBlank(),
            )
        }
        return LayoutBlock(
            id = id, type = BlockType.PARAGRAPH, pageIndex = 0, order = 0,
            bbox = RectF(40f, top, 300f, top + lineHeight),
            lines = listOf(textLine(text, 40f, top, 260f, lineHeight)),
            tokens = tokens,
            text = text,
            fontSize = 12f,
            lastLineFillRatio = 0.8f,
        )
    }

    @Test
    fun `merged CJK fragments join without a synthetic space and preserve line references`() {
        val previous = block("p0-b0", "同一段的前一行", 100f, listOf("同", "一", "段", "的", "前", "一", "行"), lineHeight = 20f)
        val current = block("p0-b1", "继续写下一行", 130f, listOf("继", "续", "写", "下", "一", "行"), lineHeight = 24f)
        val merged = ParagraphBlockMerger.merge(previous, current, pageIndex = 0, scanned = true)
        assertEquals("同一段的前一行继续写下一行", merged.text)
        assertEquals(13, merged.tokens.size)
        assertTrue(merged.tokens.all { !it.isWhitespace })
        assertEquals(listOf(20f, 24f), merged.tokens.map { it.lineHeight }.distinct())
        assertEquals(2, merged.lines.size)
        assertEquals(154f, merged.bbox.bottom, 0.01f)
        assertEquals(0.8f, merged.lastLineFillRatio)
    }

    @Test
    fun `merged scanned Latin fragments add the needed word gap`() {
        val previous = block("p0-b0", "first line", 100f, listOf("first line"))
        val current = block("p0-b1", "second line", 130f, listOf("second line"))
        val merged = ParagraphBlockMerger.merge(previous, current, pageIndex = 0, scanned = true)
        assertEquals("first line second line", merged.text)
        assertEquals(listOf("first line", " ", "second line"), merged.tokens.map { it.text })
        assertTrue(merged.tokens[1].isWhitespace)
    }

    @Test
    fun `merged scanned line-break hyphen is removed from text and crop token`() {
        val previous = block("p0-b0", "inter-", 100f, listOf("inter-"))
        val current = block("p0-b1", "national", 130f, listOf("national"))
        val merged = ParagraphBlockMerger.merge(previous, current, pageIndex = 0, scanned = true)
        assertEquals("international", merged.text)
        assertEquals(listOf("inter", "national"), merged.tokens.map { it.text })
    }
}
