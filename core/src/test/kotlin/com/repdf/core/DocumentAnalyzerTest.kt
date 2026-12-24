package com.repdf.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DocumentAnalyzerTest {

    @Test
    fun `headings and indented paragraphs are separated`() {
        val lines = listOf(
            nativeLine("1 引言", 50f, 40f, 120f, fontSize = 18f),
            nativeLine("第一段第一行内容", 50f, 80f, 300f, fontSize = 12f),
            nativeLine("第一段第二行内容", 50f, 96f, 300f, fontSize = 12f),
            nativeLine("第二段第一行内容", 74f, 132f, 276f, fontSize = 12f),
            nativeLine("第二段第二行内容", 50f, 148f, 300f, fontSize = 12f),
        )
        val result = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.NATIVE)))
        val types = result.blocks.map { it.type }
        assertEquals(listOf(BlockType.HEADING, BlockType.PARAGRAPH, BlockType.PARAGRAPH), types)
        assertEquals(2, result.blocks[0].headingLevel)
        assertEquals(2.0f, result.blocks[2].firstLineIndentEm, 0.35f)
    }

    @Test
    fun `tightly stacked scanned heading lines merge into one centered heading`() {
        val lines = listOf(
            textLine("面向交直流混合配电应用的电力电子", 40f, 30f, 520f, height = 24f, fontSize = 16.5f),
            textLine("变压器", 200f, 57f, 180f, height = 24f, fontSize = 16.5f),
            textLine("本文研究电力电子变压器的电路拓扑设计。", 40f, 100f, 520f, height = 13f, fontSize = 9f),
            textLine("第二行说明其应用场景和控制策略。", 40f, 120f, 520f, height = 13f, fontSize = 9f),
        )
        val result = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        val headings = result.blocks.filter { it.type == BlockType.HEADING }
        assertEquals(1, headings.size)
        assertEquals(2, headings[0].lines.size)
        assertTrue(headings[0].text.contains("配电应用"))
        assertTrue(headings[0].text.endsWith("变压器"))
        assertEquals(TextAlignment.CENTER, headings[0].alignment)
    }

    @Test
    fun `ocr token line heights are normalized within one paragraph`() {
        val lines = listOf(
            textLine("第一行文字高度略有不同但属于同一段", 50f, 100f, 400f, height = 20f, fontSize = 11f),
            textLine("第二行的检测框比第一行高一些仍属同段", 50f, 137f, 400f, height = 26f, fontSize = 11f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        val paragraph = layout.blocks.single { it.type == BlockType.PARAGRAPH }
        val heights = paragraph.tokens.filterNot { it.isWhitespace }.map { it.lineHeight }.distinct()
        assertEquals(1, heights.size)
        assertEquals(23f, heights.single(), 0.01f)
    }

    @Test
    fun `explicit OCR word spacing is preserved`() {
        val elements = listOf(
            SourceElement("Transformer,", RectF(50f, 100f, 130f, 116f), spaceBefore = false, preSplit = true),
            SourceElement("PET", RectF(134f, 100f, 154f, 116f), spaceBefore = true, preSplit = true),
            SourceElement("是", RectF(156f, 100f, 166f, 116f), spaceBefore = false, preSplit = true),
            SourceElement("电力", RectF(166f, 100f, 180f, 116f), spaceBefore = false, preSplit = true),
            SourceElement("设备", RectF(182f, 100f, 196f, 116f), spaceBefore = false, preSplit = true),
        )
        val lines = listOf(
            textLine("Transformer, PET是电力设备", 50f, 100f, 146f, height = 16f, fontSize = 12f, elements = elements),
        )
        val doc = ReflowBuilder.build(
            DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED))),
        )
        val content = doc.blocks.first().content as ScannedBlockContent
        assertEquals(
            listOf("Transformer,", " ", "PET", "是", "电力", "设备"),
            content.tokens.map { it.text },
        )
    }

    @Test
    fun `figure caption and citing paragraph are one keep-together item`() {
        val figureBox = RectF(120f, 180f, 480f, 360f)
        val lines = listOf(
            nativeLine("图1 系统结构", 230f, 370f, 140f, fontSize = 12f),
            nativeLine("如图1所示，系统由两个部分组成。", 50f, 400f, 360f, fontSize = 12f),
        )
        val pages = listOf(
            page(lines = lines, objects = listOf(SourceObject(figureBox)), kind = PageKind.NATIVE),
        )
        val layout = DocumentAnalyzer.analyze(pages)
        assertEquals(1, layout.groups.size)
        val group = layout.groups[0]
        assertEquals(3, group.blockIds.size)
        assertTrue(group.contiguous)

        val doc = ReflowBuilder.build(layout)
        assertTrue(doc.items.any { it.keepTogether && it.blocks.size == 3 })
        val figure = doc.blocks.first { it.kind == ReflowBlockType.FIGURE }
        assertTrue(figure.content is CropBlockContent)
    }

    @Test
    fun `caption is not split from its figure even when a heading lies between`() {
        val figureBox = RectF(100f, 100f, 500f, 300f)
        val lines = listOf(
            nativeLine("图2 实验结果", 230f, 310f, 140f, fontSize = 12f),
            nativeLine("2 分析方法", 50f, 340f, 160f, fontSize = 16f),
            nativeLine("图2给出了实验结果，可以看出趋势。", 50f, 380f, 380f, fontSize = 12f),
            nativeLine("后续说明文字。", 50f, 396f, 300f, fontSize = 12f),
        )
        val layout = DocumentAnalyzer.analyze(
            listOf(page(lines = lines, objects = listOf(SourceObject(figureBox)), kind = PageKind.NATIVE)),
        )
        val doc = ReflowBuilder.build(layout)
        val groupItem = doc.items.firstOrNull { it.keepTogether && it.blocks.any { b -> b.kind == ReflowBlockType.FIGURE } }
        assertNotNull(groupItem)
        assertTrue(groupItem!!.blocks.any { it.kind == ReflowBlockType.CAPTION })
        assertTrue(groupItem.blocks.any { it.kind == ReflowBlockType.PARAGRAPH })
    }

    @Test
    fun `repeated header and page numbers are removed`() {
        val pages = (0..2).map { p ->
            page(
                index = p,
                lines = listOf(
                    nativeLine("某某学报 第 3 期", 220f, 20f, 160f, fontSize = 9f),
                    nativeLine("正文第一行。", 50f, 120f, 300f, fontSize = 12f),
                    nativeLine("正文第二行。", 50f, 136f, 300f, fontSize = 12f),
                    nativeLine("${p + 1}", 300f, 760f, 12f, fontSize = 9f),
                ),
                kind = PageKind.NATIVE,
            )
        }
        val layout = DocumentAnalyzer.analyze(pages)
        assertTrue(layout.pages.all { it.excludedLines.size == 2 })
        assertTrue(layout.blocks.none { it.text.contains("学报") || it.text.trim() == "1" })
    }

    @Test
    fun `ocr table rows become one atomic table block`() {
        fun row(y: Int, a: String, b: String, c: String): SourceLine {
            val elements = listOf(
                SourceElement(a, RectF(50f, y.toFloat(), 170f, y + 12f)),
                SourceElement(b, RectF(260f, y.toFloat(), 380f, y + 12f)),
                SourceElement(c, RectF(430f, y.toFloat(), 530f, y + 12f)),
            )
            return textLine("$a $b $c", 50f, y.toFloat(), 480f, 12f, 12f, elements = elements)
        }
        val lines = listOf(
            row(80, "参数", "数值", "单位"),
            row(100, "电容", "3", "mF"),
            row(120, "电压", "1916", "V"),
            row(140, "频率", "500", "Hz"),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        val table = layout.blocks.singleOrNull { it.type == BlockType.TABLE }
        assertNotNull(table)
        assertTrue(table!!.bbox.top <= 80f && table.bbox.bottom >= 152f)
        assertEquals(0, layout.blocks.count { it.type == BlockType.PARAGRAPH })
    }

    @Test
    fun `isolated centered math line becomes a formula block`() {
        val lines = listOf(
            textLine("由基尔霍夫定律可得", 50f, 100f, 200f),
            textLine("∑_{k=1}^{N} m_{c,k} u_{ch,k} = e_{ga} − r_g i_{ga}", 150f, 124f, 300f),
            textLine("式中各变量含义如下。", 50f, 152f, 200f),
        )
        val layout = DocumentAnalyzer.analyze(
            listOf(page(lines = lines, kind = PageKind.SCANNED)),
        )
        val formula = layout.blocks.singleOrNull { it.type == BlockType.FORMULA }
        assertNotNull(formula)
    }

    @Test
    fun `reference entries use hanging indent and stay one list block`() {
        val lines = listOf(
            nativeLine("[2] 蒲天骄，李烨，陈乃仕，等. 基于电力电子变压器的交直流混合系统", 50f, 100f, 380f),
            nativeLine("技术研究[J]. 电网技术, 2018.", 90f, 116f, 300f),
            nativeLine("[3] 吴争，孔力，袁晓冬，等. 基于电力电子变压器的交直流混合", 50f, 140f, 380f),
            nativeLine("可再生能源技术[J]. 电工技术学报, 2019.", 90f, 156f, 300f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.NATIVE)))
        val lists = layout.blocks.filter { it.type == BlockType.LIST }
        assertEquals(2, lists.size)
        assertEquals(0f, lists[0].firstLineIndentEm)
        assertTrue(lists[0].hangingIndentEm > 0f)
        assertTrue(lists[0].text.contains("技术研究"))
    }

    @Test
    fun `cjk ocr elements are split into character crop tokens`() {
        val elements = listOf(SourceElement("测试", RectF(100f, 100f, 160f, 116f)))
        val lines = listOf(textLine("测试", 100f, 100f, 60f, 16f, 12f, elements = elements))
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        val doc = ReflowBuilder.build(layout)
        val paragraph = doc.blocks.first()
        val content = paragraph.content
        assertTrue(content is ScannedBlockContent)
        val tokens = (content as ScannedBlockContent).tokens
        assertEquals(2, tokens.size)
        assertEquals("测", tokens[0].text)
        assertEquals(30f, tokens[0].crop!!.width, 0.01f)
        assertEquals(30f, tokens[1].crop!!.width, 0.01f)
    }

    @Test
    fun `mixed cjk latin ocr element becomes graphemes and a kept latin run`() {
        val elements = listOf(SourceElement("电力电子变压器(Power)测试", RectF(100f, 100f, 300f, 116f)))
        val lines = listOf(
            textLine("电力电子变压器(Power)测试", 100f, 100f, 200f, 16f, 12f, elements = elements),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.SCANNED)))
        val doc = ReflowBuilder.build(layout)
        val content = doc.blocks.first().content as ScannedBlockContent
        val tokens = content.tokens
        assertEquals(
            listOf("电", "力", "电", "子", "变", "压", "器", "(Power)", "测", "试"),
            tokens.map { it.text },
        )
        // Crop boxes tile the original element and every unit is independently
        // placeable, so a full OCR phrase cannot force a line off-screen.
        assertEquals(100f, tokens.first().crop!!.left, 0.01f)
        assertEquals(300f, tokens.last().crop!!.right, 0.01f)
        assertEquals(200f, tokens.sumOf { it.crop!!.width.toDouble() }.toFloat(), 0.05f)
        assertTrue(tokens.all { it.crop != null && it.crop!!.width > 0f })
        assertTrue(tokens.first { it.text == "(Power)" }.canBreakBefore)
    }

    @Test
    fun `cross page paragraph is merged only when previous line is full and unfinished`() {
        val page1 = page(
            index = 0,
            lines = listOf(
                nativeLine("这一段文字非常长，需要延续到下一页，因为它还没有结束", 50f, 700f, 420f),
            ),
            kind = PageKind.NATIVE,
        )
        val page2 = page(
            index = 1,
            lines = listOf(
                nativeLine("后面的内容继续在这里。", 50f, 80f, 200f),
            ),
            kind = PageKind.NATIVE,
        )
        val doc = ReflowBuilder.build(DocumentAnalyzer.analyze(listOf(page1, page2)))
        val paragraphs = doc.blocks.filter { it.kind == ReflowBlockType.PARAGRAPH }
        assertEquals(1, paragraphs.size)
        val text = (paragraphs[0].content as NativeBlockContent).text
        assertTrue(text.contains("后面的内容继续在这里"))
    }

    @Test
    fun `unfinished near full line keeps an indented continuation in the paragraph`() {
        val lines = listOf(
            nativeLine("这一行一直排到当前分栏右边缘但没有结束标点", 50f, 100f, 500f),
            nativeLine("下一行因OCR或字体框偏差出现了首行缩进", 74f, 118f, 420f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.NATIVE)))
        val paragraph = layout.blocks.single()
        assertEquals(BlockType.PARAGRAPH, paragraph.type)
        assertEquals(2, paragraph.lines.size)
    }

    @Test
    fun `terminal punctuation or a genuinely short line still starts a new paragraph`() {
        val terminal = listOf(
            nativeLine("上一段已经排到右边缘并以句号结束。", 50f, 100f, 500f),
            nativeLine("下一段有首行缩进。", 74f, 118f, 250f),
        )
        val terminalBlocks = DocumentAnalyzer.analyze(
            listOf(page(lines = terminal, kind = PageKind.NATIVE)),
        ).blocks
        assertEquals(2, terminalBlocks.count { it.type == BlockType.PARAGRAPH })

        val short = listOf(
            nativeLine("上一段第一行延伸到分栏右边缘但没有结束标点", 50f, 80f, 500f),
            nativeLine("这一行明显较短且没有结束标点", 50f, 98f, 380f),
            nativeLine("下一段有首行缩进。", 74f, 116f, 250f),
        )
        val shortBlocks = DocumentAnalyzer.analyze(
            listOf(page(lines = short, kind = PageKind.NATIVE)),
        ).blocks
        assertEquals(2, shortBlocks.count { it.type == BlockType.PARAGRAPH })
    }

    @Test
    fun `near full tolerance accepts about two glyphs short using geometry`() {
        val lines = listOf(
            nativeLine("第一行延伸到分栏右边缘用来建立栏宽参考", 50f, 80f, 500f),
            nativeLine("第二行只比右边界少约两个字符但没有结束标点", 50f, 98f, 475f),
            nativeLine("下一行有首行缩进但仍应接续前行", 74f, 116f, 350f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.NATIVE)))
        val paragraph = layout.blocks.single()
        assertEquals(BlockType.PARAGRAPH, paragraph.type)
        assertEquals(3, paragraph.lines.size)
        assertTrue(paragraph.text.contains("仍应接续前行"))
    }

    @Test
    fun `isolated list-like wrap is absorbed into unfinished preceding paragraph`() {
        val lines = listOf(
            nativeLine("这段正文在栏边换行但还没有结束标点", 50f, 100f, 500f),
            nativeLine("- 下一行开头被OCR误认成短横线列表项。", 50f, 118f, 460f),
            nativeLine("这是带首行缩进的独立段落。", 74f, 180f, 300f),
        )
        val layout = DocumentAnalyzer.analyze(listOf(page(lines = lines, kind = PageKind.NATIVE)))
        assertEquals(0, layout.blocks.count { it.type == BlockType.LIST })

        val doc = ReflowBuilder.build(layout)
        assertEquals(listOf(ReflowBlockType.PARAGRAPH, ReflowBlockType.PARAGRAPH), doc.blocks.map { it.kind })
        val text = (doc.blocks.first().content as NativeBlockContent).text
        assertTrue(text.contains("误认成短横线列表项"))
        assertFalse(text.contains("独立段落"))
        val fillRatio = doc.blocks.first().lastLineFillRatio
        assertTrue(fillRatio > 0.8f)
    }

    @Test
    fun `real isolated list after colon and consecutive list items are preserved`() {
        val introduced = listOf(
            nativeLine("需要满足以下条件：", 50f, 100f, 500f),
            nativeLine("1. 只保留一条注意事项", 50f, 118f, 260f),
            nativeLine("之后恢复普通正文。", 50f, 180f, 260f),
        )
        val introducedLayout = DocumentAnalyzer.analyze(
            listOf(page(lines = introduced, kind = PageKind.NATIVE)),
        )
        val introducedDoc = ReflowBuilder.build(introducedLayout)
        assertTrue(introducedDoc.blocks.any { it.kind == ReflowBlockType.LIST })

        val consecutive = listOf(
            nativeLine("这段正文在栏边换行但没有结束标点", 50f, 100f, 500f),
            nativeLine("- 条目一", 50f, 118f, 180f),
            nativeLine("2. 条目二", 50f, 136f, 180f),
            nativeLine("后续普通段落。", 50f, 200f, 260f),
        )
        val consecutiveDoc = ReflowBuilder.build(
            DocumentAnalyzer.analyze(listOf(page(lines = consecutive, kind = PageKind.NATIVE))),
        )
        assertEquals(2, consecutiveDoc.blocks.count { it.kind == ReflowBlockType.LIST })
    }
}
