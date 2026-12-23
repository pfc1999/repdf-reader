package com.repdf.app.ocr

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

class GlyphAlignmentTest {

    @Test
    fun `bold heading aligns touching MV and split Chinese component without shifting crops`() {
        // Measured from the 2.75x render of 带表格公式.pdf page 2, section heading.
        // The visual text is "1 10kV-3MV•A四端口PET电路拓扑设计".
        // M+V touch into one 47px ink run; 扑 splits into 扌(20px) and 卜(17px).
        val runs = listOf(
            InkRun(101, 115), InkRun(148, 162), InkRun(169, 189), InkRun(192, 213),
            InkRun(215, 238), InkRun(240, 261), InkRun(266, 284), InkRun(287, 334),
            InkRun(352, 364), InkRun(382, 405), InkRun(412, 448), InkRun(456, 498),
            InkRun(509, 541), InkRun(549, 570), InkRun(573, 594), InkRun(597, 618),
            InkRun(627, 664), InkRun(669, 712), InkRun(717, 758), InkRun(765, 785),
            InkRun(788, 805), InkRun(811, 853), InkRun(858, 900),
        )
        val characters = "110kV-3MV。A四端口PET电路拓扑设计"
        assertEquals(23, characters.length)
        val glyphs = alignGlyphs(characters, BooleanArray(characters.length), runs)
        assertNotNull(glyphs)
        glyphs!!
        assertEquals(characters, glyphs.joinToString("") { it.text })
        assertEquals(
            listOf("1", "1", "0", "k", "V", "-", "3", "MV", "。", "A", "四", "端", "口", "P", "E", "T", "电", "路", "拓", "扑", "设", "计"),
            glyphs.map { it.text },
        )
        val fusedMv = glyphs.single { it.text == "MV" }
        assertEquals(287, fusedMv.start)
        assertEquals(334, fusedMv.end)
        val pu = glyphs.single { it.text == "扑" }
        assertEquals(765, pu.start)
        assertEquals(805, pu.end)
        // Every following glyph keeps its own real boundaries (no one-glyph shift).
        assertEquals(811 to 853, glyphs.single { it.text == "设" }.let { it.start to it.end })
        assertEquals(858 to 900, glyphs.single { it.text == "计" }.let { it.start to it.end })
        assertEquals(382 to 405, glyphs.single { it.text == "A" }.let { it.start to it.end })
    }

    @Test
    fun `clean one to one line keeps every glyph on its own run`() {
        val runs = listOf(InkRun(10, 40), InkRun(42, 72), InkRun(76, 120))
        val glyphs = alignGlyphs("AB四", BooleanArray(3), runs)!!
        assertEquals(listOf("A", "B", "四"), glyphs.map { it.text })
        assertEquals(listOf(10 to 40, 42 to 72, 76 to 120), glyphs.map { it.start to it.end })
    }
}
