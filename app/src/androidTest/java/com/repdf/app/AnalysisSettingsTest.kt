package com.repdf.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.repdf.app.analysis.ReaderSession
import com.repdf.core.PageKind
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.PageRangeAction
import com.repdf.core.PageRangeRule
import com.repdf.core.StandardPdfMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AnalysisSettingsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun nativePdfFixture(): String {
        val target = File(context.cacheDir, "standard_two_pages.pdf")
        val testAssets = InstrumentationRegistry.getInstrumentation().context.assets
        testAssets.open("standard_two_pages.pdf").use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        return target.absolutePath
    }

    @Test
    fun standardPdfCanUseNativeSourceOrRenderedImage() = runBlocking {
        val path = nativePdfFixture()
        val sourceSession = ReaderSession(context)
        try {
            assertEquals(
                2,
                sourceSession.initialize(
                    path,
                    PagePreprocessSettings(standardPdfMode = StandardPdfMode.SOURCE_TEXT),
                ),
            )
            val prepared = sourceSession.preparePage(0)
            assertFalse(prepared.forceRaster)
            val analyzed = sourceSession.analyzePrepared(prepared)
            assertEquals(PageKind.NATIVE, analyzed.content.kind)
            assertTrue(analyzed.content.lines.joinToString(" ") { it.text }.contains("Native source page one"))
        } finally {
            sourceSession.close()
        }

        val renderedSession = ReaderSession(context)
        try {
            assertEquals(
                2,
                renderedSession.initialize(
                    path,
                    PagePreprocessSettings(standardPdfMode = StandardPdfMode.RENDERED_IMAGE),
                ),
            )
            val prepared = renderedSession.preparePage(0)
            assertTrue(prepared.forceRaster)
            val analyzed = renderedSession.analyzePrepared(prepared)
            assertEquals(PageKind.SCANNED, analyzed.content.kind)
            assertTrue(analyzed.content.lines.isNotEmpty())
        } finally {
            renderedSession.close()
        }
    }

    @Test
    fun removeRuleMapsLogicalPagesBackToOriginalSourcePages() = runBlocking {
        val path = nativePdfFixture()
        val settings = PagePreprocessSettings(
            rules = listOf(
                PageRangeRule(
                    id = 1,
                    startPage = 1,
                    endPage = 1,
                    action = PageRangeAction.REMOVE,
                ),
            ),
        )
        val session = ReaderSession(context)
        try {
            assertEquals(1, session.initialize(path, settings))
            val prepared = session.preparePage(0)
            assertFalse(prepared.forceRaster)
            val analyzed = session.analyzePrepared(prepared)
            assertEquals(0, prepared.pageIndex)
            assertEquals(0, analyzed.content.pageIndex)
            assertEquals(0, analyzed.meta.pageIndex)
            val text = analyzed.content.lines.joinToString(" ") { it.text }
            assertTrue(text.contains("Native source page two"))
            assertFalse(text.contains("Native source page one"))
        } finally {
            session.close()
        }
    }

    @Test
    fun removingEveryPageProducesNoLogicalPages() = runBlocking {
        val path = nativePdfFixture()
        val session = ReaderSession(context)
        try {
            val settings = PagePreprocessSettings(
                rules = listOf(
                    PageRangeRule(
                        id = 1,
                        startPage = 1,
                        endPage = 2,
                        action = PageRangeAction.REMOVE,
                    ),
                ),
                binarization = com.repdf.core.BinarizationConfig(enabled = true),
            )
            assertEquals(0, session.initialize(path, settings))
        } finally {
            session.close()
        }
    }
}
