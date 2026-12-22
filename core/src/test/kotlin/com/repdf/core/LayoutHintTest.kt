package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LayoutHintTest {

    private fun ocrLine(text: String, x: Float, y: Float, width: Float, height: Float): SourceLine =
        SourceLine(
            text = text,
            bbox = RectF(x, y, x + width, y + height),
            baselineY = y + height * 0.8f,
            fontSize = height * 0.8f,
            elements = listOf(SourceElement(text, RectF(x, y, x + width, y + height))),
        )

    @Test
    fun `title and caption hints override spacing heuristics`() {
        val title = ocrLine("一个普通标题", 50f, 200f, 200f, 12f)
        val caption = ocrLine("some caption without prefix", 50f, 260f, 200f, 10f)
        val page = PageContent(
            pageIndex = 0, width = 600f, height = 800f, kind = PageKind.SCANNED,
            lines = listOf(title, caption), objects = emptyList(),
            layoutHints = listOf(
                LayoutHint(LayoutHintType.DOC_TITLE, RectF(48f, 198f, 252f, 214f), 0.8f),
                LayoutHint(LayoutHintType.FIGURE_TITLE, RectF(48f, 258f, 252f, 272f), 0.6f),
            ),
        )
        val blocks = DocumentAnalyzer.analyze(listOf(page)).blocks
        assertEquals(listOf(BlockType.HEADING, BlockType.CAPTION), blocks.map { it.type })
        assertEquals(1, blocks[0].headingLevel)
    }

    @Test
    fun `low confidence doc title hint is ignored`() {
        val line = ocrLine("普通正文第一行", 50f, 300f, 200f, 12f)
        val page = PageContent(
            pageIndex = 0, width = 600f, height = 800f, kind = PageKind.SCANNED,
            lines = listOf(line),
            layoutHints = listOf(LayoutHint(LayoutHintType.DOC_TITLE, line.bbox, 0.35f)),
        )
        val blocks = DocumentAnalyzer.analyze(listOf(page)).blocks
        assertEquals(BlockType.PARAGRAPH, blocks.single().type)
    }

    @Test
    fun `model table region merges the image and keeps hinted captions out of the crop`() {
        val tableBox = RectF(150f, 220f, 450f, 750f)
        val chineseCaption = ocrLine("表 1 参数", 250f, 180f, 100f, 10f)
        val englishCaption = ocrLine("Table 1 Parameters", 180f, 203f, 200f, 9f)
        val body = ocrLine("表后的说明文字继续排在表格下面。", 50f, 765f, 400f, 12f)
        val page = PageContent(
            pageIndex = 0, width = 595f, height = 842f, kind = PageKind.SCANNED,
            lines = listOf(chineseCaption, englishCaption, body),
            objects = listOf(SourceObject(tableBox)),
            layoutHints = listOf(
                LayoutHint(LayoutHintType.TABLE, RectF(148f, 215f, 452f, 756f), 0.6f),
                LayoutHint(LayoutHintType.TABLE_TITLE, RectF(245f, 178f, 356f, 191f), 0.6f),
                LayoutHint(LayoutHintType.TABLE_TITLE, RectF(176f, 201f, 386f, 214f), 0.55f),
            ),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page))
        val types = layout.blocks.map { it.type }
        assertEquals(BlockType.CAPTION, types[0])
        assertEquals(BlockType.CAPTION, types[1])
        assertEquals(BlockType.TABLE, types[2])
        assertEquals(BlockType.PARAGRAPH, types[3])
        assertTrue(layout.blocks[2].sourceObject!!.role == SourceObjectRole.TABLE)
        assertTrue(layout.groups.any { it.blockIds.size >= 3 })
        // The table crop should follow the PDF image bounds, not the slightly
        // larger model box, so the English caption is not inside the crop.
        val table = layout.blocks[2]
        assertTrue(table.bbox.top >= 218f)
    }

    @Test
    fun `inline formula hint inside a wider text line is ignored as an atomic block`() {
        val line = ocrLine("前文公式和后文文字在同一个正文行里继续排下去", 50f, 200f, 500f, 12f)
        val page = PageContent(
            pageIndex = 0, width = 600f, height = 800f, kind = PageKind.SCANNED,
            lines = listOf(line),
            layoutHints = listOf(LayoutHint(LayoutHintType.FORMULA, RectF(200f, 200f, 240f, 212f), 0.7f)),
        )
        val blocks = DocumentAnalyzer.analyze(listOf(page)).blocks
        assertEquals(1, blocks.size)
        assertEquals(BlockType.PARAGRAPH, blocks[0].type)
    }

    @Test
    fun `model formula and formula number hints become one formula crop`() {
        val page = PageContent(
            pageIndex = 0, width = 600f, height = 800f, kind = PageKind.SCANNED,
            lines = listOf(ocrLine("（7）", 362f, 110f, 18f, 10f)),
            layoutHints = listOf(
                LayoutHint(LayoutHintType.FORMULA, RectF(200f, 100f, 350f, 130f), 0.7f),
                LayoutHint(LayoutHintType.FORMULA_NUMBER, RectF(360f, 108f, 380f, 120f), 0.6f),
            ),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page))
        val formula = layout.blocks.singleOrNull { it.type == BlockType.FORMULA }
        assertNotNull(formula)
        assertTrue(formula!!.bbox.right >= 380f)
        assertFalse(layout.blocks.any { it.text.contains("（7）") })
    }
}
