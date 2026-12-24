package com.repdf.app.ui

import com.repdf.core.BinarizationConfig
import com.repdf.core.GlyphDisplayMode
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.StandardPdfMode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderSettingsTest {
    @Test
    fun `display defaults keep source text and original image glyphs`() {
        val settings = ReaderSettings()
        assertEquals(GlyphDisplayMode.ORIGINAL_IMAGE, settings.glyphDisplay)
        assertEquals(StandardPdfMode.SOURCE_TEXT, settings.preprocess.standardPdfMode)
        assertFalse(settings.preprocess.binarization.enabled)
        assertTrue(settings.headingScale > 1.0f && settings.headingScale < 2.0f)
        assertEquals(
            BinarizationConfig().threshold,
            settings.preprocess.binarization.threshold,
        )
    }

    @Test
    fun `glyph choice is independent from preprocessing binarization`() {
        val source = ReaderSettings(preprocess = PagePreprocessSettings(binarization = BinarizationConfig(enabled = true)))
        val binaryDisplay = source.copy(glyphDisplay = GlyphDisplayMode.BINARY)
        val originalDisplay = source.copy(glyphDisplay = GlyphDisplayMode.ORIGINAL_IMAGE)
        assertTrue(source.preprocess.binarization.enabled)
        assertTrue(binaryDisplay.preprocess.binarization.enabled)
        assertTrue(originalDisplay.preprocess.binarization.enabled)
        assertEquals(GlyphDisplayMode.BINARY, binaryDisplay.glyphDisplay)
        assertEquals(GlyphDisplayMode.ORIGINAL_IMAGE, originalDisplay.glyphDisplay)
    }
}
