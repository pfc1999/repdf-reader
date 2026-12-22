package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OcrRefinementTest {

    private fun ocrLine(
        text: String,
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        elements: List<SourceElement>? = null,
    ): SourceLine {
        val font = height * 0.8f
        return SourceLine(
            text = text,
            bbox = RectF(x, y, x + width, y + height),
            baselineY = y + height * 0.82f,
            fontSize = font,
            elements = elements ?: listOf(SourceElement(text, RectF(x, y, x + width, y + height))),
        )
    }

    @Test
    fun `normalizeLine removes spaces inserted between CJK characters`() {
        assertEquals("为了忘却的记念", TextUtil.normalizeLine("为 了 忘 却 的 记 念"))
        assertEquals("10kV 交流配电系统", TextUtil.normalizeLine("10kV 交 流 配 电 系 统"))
        assertEquals("PET 样机，并实现", TextUtil.normalizeLine("PET 样 机 ， 并 实 现"))
    }

    @Test
    fun `tight OCR line boxes with large gaps still form one paragraph`() {
        // Line boxes hug the glyphs (height 24, inter-line gap 17), which used
        // to be mistaken for paragraph gaps.
        val lines = listOf(
            ocrLine("第一行文字内容", 50f, 100f, 300f, 24f),
            ocrLine("第二行文字内容", 50f, 141f, 300f, 24f),
            ocrLine("第三行文字内容", 50f, 182f, 300f, 24f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        assertEquals(1, layout.blocks.size)
        assertEquals(BlockType.PARAGRAPH, layout.blocks[0].type)
        assertTrue(layout.blocks[0].text.contains("第一行文字内容"))
        assertTrue(layout.blocks[0].text.contains("第三行文字内容"))
    }

    @Test
    fun `noisy OCR line height alone does not create a heading`() {
        val lines = listOf(
            ocrLine("第一行是普通的正文内容用来确定正文字号", 50f, 100f, 450f, 24f),
            ocrLine("第二行有点高但仍然是左对齐的正文内容", 50f, 141f, 320f, 31f),
            ocrLine("第三行回到普通高度的正文内容", 50f, 182f, 450f, 24f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        assertFalse(layout.blocks.any { it.type == BlockType.HEADING })
    }

    @Test
    fun `superscript citation fragments merge into one visual line`() {
        val a = ocrLine(
            "PET样机", 50f, 300f, 120f, 12f,
            listOf(SourceElement("PET样机", RectF(50f, 300f, 170f, 312f))),
        )
        val b = ocrLine(
            "[12-13]", 174f, 298f, 36f, 8f,
            listOf(SourceElement("[12-13]", RectF(174f, 298f, 210f, 306f))),
        )
        val c = ocrLine(
            "。文献", 213f, 300f, 60f, 12f,
            listOf(SourceElement("。文献", RectF(213f, 300f, 273f, 312f))),
        )
        val layout = DocumentAnalyzer.analyze(
            listOf(page(lines = listOf(c, b, a), kind = PageKind.SCANNED)),
        )
        assertEquals(1, layout.blocks.size)
        val block = layout.blocks[0]
        assertEquals(BlockType.PARAGRAPH, block.type)
        assertTrue(block.text.contains("[12-13]"))
        assertTrue(block.text.startsWith("PET样机"))
        assertTrue(block.tokens.size >= 4)
        assertTrue(block.bbox.left <= 50f && block.bbox.right >= 273f)
    }

    @Test
    fun `equation number next to a formula image becomes part of the formula crop`() {
        val formulaBox = RectF(200f, 200f, 400f, 230f)
        val lines = listOf(
            ocrLine("由基尔霍夫定律可得", 50f, 100f, 200f, 12f),
            ocrLine("（2）", 410f, 208f, 24f, 10f),
            ocrLine("式中各变量含义如下。", 50f, 250f, 200f, 12f),
        )
        val layout = DocumentAnalyzer.analyze(
            listOf(page(lines = lines, objects = listOf(SourceObject(formulaBox)), kind = PageKind.SCANNED)),
        )
        val formula = layout.blocks.singleOrNull { it.type == BlockType.FORMULA }
        assertTrue(formula != null)
        assertTrue(formula!!.bbox.right >= 430f)
        assertFalse(layout.blocks.any { it.text.contains("（2）") })
        assertEquals(2, layout.blocks.count { it.type == BlockType.PARAGRAPH })
    }
}
