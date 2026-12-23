package com.repdf.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.repdf.app.analysis.ReaderSession
import com.repdf.app.render.PageImageProcessor
import com.repdf.core.BinarizationConfig
import com.repdf.core.CropMargins
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.PageProcessPlan
import com.repdf.core.PageRangeRule
import com.repdf.core.PageScope
import com.repdf.core.RotationCorrection
import com.repdf.core.RotationCorrectionMode
import com.repdf.core.SkewEstimator
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class PreprocessPipelineTest {

    @Test
    fun bitmapProcessorCropsThresholdsAndRemovesSmallSpecks() {
        val width = 20
        val height = 10
        val pixels = IntArray(width * height) { WHITE }
        fun put(x: Int, y: Int, color: Int) { pixels[y * width + x] = color }
        // 3x3 real glyph block (kept).
        for (y in 2..4) for (x in 3..5) put(x, y, DARK)
        // One-pixel dark speck (removed by minSpeckle=3).
        put(10, 5, DARK)
        // Gray pixel above threshold (white).
        put(12, 5, 190)
        // Dark pixel outside the 10% crop border (gone after crop).
        put(0, 0, DARK)
        val raw = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
        val plan = PageProcessPlan(
            ruleId = 1,
            margins = CropMargins(topPercent = 10, bottomPercent = 10, leftPercent = 10, rightPercent = 10),
            binarize = true,
            threshold = 128,
            minSpecklePixels = 3,
        )
        val processed = PageImageProcessor.apply(raw, plan)
        try {
            assertEquals(16, processed.width)
            assertEquals(8, processed.height)
            val out = IntArray(processed.width * processed.height)
            processed.getPixels(out, 0, processed.width, 0, 0, processed.width, processed.height)
            assertTrue(out.all { it == BLACK || it == WHITE })
            // Cropped origin is raw (2,1); the 3x3 block is black and intact.
            for (y in 1..3) for (x in 1..3) assertEquals(BLACK, processed.getPixel(x, y))
            // Original 1px speck at (10,5) maps to (8,4) and was cleared.
            assertEquals(WHITE, processed.getPixel(8, 4))
            // Above-threshold pixel is paper white.
            assertEquals(WHITE, processed.getPixel(10, 4))
            // The crop dropped the border pixel entirely.
            assertEquals(9, out.count { it == BLACK })
        } finally {
            processed.recycle()
            raw.recycle()
        }
    }

    @Test
    fun manualRotationExpandsCanvasAndAutoEstimatorFindsSignedTilt() {
        val upright = Bitmap.createBitmap(140, 120, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(upright)
        canvas.drawColor(Color.WHITE)
        val ink = Paint().apply { color = Color.rgb(30, 30, 30) }
        // Word-like horizontal rows.
        for (row in 0..4) {
            val top = (18 + row * 18).toFloat()
            for (word in 0..3) {
                canvas.drawRect(12f + word * 32f, top, 12f + word * 32f + 24f, top + 8f, ink)
            }
        }
        val manualRaw = Bitmap.createBitmap(30, 20, Bitmap.Config.ARGB_8888)
        manualRaw.eraseColor(Color.WHITE)
        val manualPlan = PageProcessPlan(
            ruleId = 1, margins = CropMargins(), binarize = false, threshold = 200,
            minSpecklePixels = 4,
            rotation = RotationCorrection(RotationCorrectionMode.MANUAL, 45f),
        )
        val rotatedManual = PageImageProcessor.apply(manualRaw, manualPlan)
        try {
            assertEquals(36, rotatedManual.width)
            assertEquals(36, rotatedManual.height)
            assertEquals(Color.WHITE, rotatedManual.getPixel(0, 0))
        } finally {
            rotatedManual.recycle()
            manualRaw.recycle()
        }

        // Physically rotate the raster clockwise by +8°. Correction must be -8°.
        val tilted = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888)
        val tiltCanvas = Canvas(tilted)
        tiltCanvas.drawColor(Color.WHITE)
        tiltCanvas.rotate(8f, 90f, 90f)
        tiltCanvas.drawBitmap(upright, 20f, 30f, Paint(Paint.FILTER_BITMAP_FLAG))
        try {
            val pixels = IntArray(tilted.width * tilted.height)
            tilted.getPixels(pixels, 0, tilted.width, 0, 0, tilted.width, tilted.height)
            val luma = IntArray(pixels.size) {
                val c = pixels[it]
                (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000
            }
            val estimated = SkewEstimator.estimate(luma, tilted.width, tilted.height)
            assertEquals("clockwise raster needs negative correction", -8f, estimated, 1.5f)
            val auto = PageImageProcessor.apply(
                tilted,
                PageProcessPlan(
                    ruleId = 2, margins = CropMargins(), binarize = false, threshold = 200,
                    minSpecklePixels = 4,
                    rotation = RotationCorrection(RotationCorrectionMode.AUTO),
                ),
            )
            try {
                assertTrue("auto rotation changed the page", auto.width > tilted.width)
            } finally {
                if (auto !== tilted) auto.recycle()
            }
        } finally {
            tilted.recycle()
            upright.recycle()
        }
    }

    @Test
    fun preprocessRulesDriveRealScanPipelineAndPreview() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "preprocess_low_quality2.pdf")
        context.assets.open("samples/low_quality_scan.pdf").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        // First rule 10% crop only for odd page 1. Second rule removes top/bottom
        // 5% on the even page 2. Later overlapping all-pages rule must be ignored.
        val settings = PagePreprocessSettings(
            rules = listOf(
                PageRangeRule(
                    id = 11, startPage = 1, endPage = 1, scope = PageScope.ODD,
                    margins = CropMargins(topPercent = 10, bottomPercent = 10, leftPercent = 10, rightPercent = 10),
                ),
                PageRangeRule(
                    id = 12, startPage = 1, endPage = 2, scope = PageScope.EVEN,
                    margins = CropMargins(topPercent = 5, bottomPercent = 5),
                ),
                PageRangeRule(
                    id = 13, startPage = 1, endPage = 2, scope = PageScope.ALL,
                    margins = CropMargins(topPercent = 20, bottomPercent = 20, leftPercent = 20, rightPercent = 20),
                ),
            ),
            binarization = BinarizationConfig(enabled = true, threshold = 200, minSpecklePixels = 4),
        )
        val session = ReaderSession(context)
        try {
            val result = session.analyze(file.absolutePath, settings) { _, _, _ -> }
            assertEquals("replacement scan has two pages", 2, result.pageMetas.size)
            val page1 = result.pageMetas[0]
            val page2 = result.pageMetas[1]
            // Both raw pages are the same MediaBox. Page 1 keeps 80% width and
            // 80% height; page 2 keeps 100% width and 90% height.
            assertEquals(0.80f, page1.width / page2.width, 0.01f)
            assertEquals(0.80f / 0.90f, page1.height / page2.height, 0.01f)
            assertTrue("new scan page 1 is OCR'd", result.pageContents[0].lines.isNotEmpty())
            assertTrue("new scan page 2 is OCR'd", result.pageContents[1].lines.isNotEmpty())
            assertTrue("binary page still produces reflow items", result.document.items.isNotEmpty())
            // All line geometry must fit inside the processed page.
            for (page in result.pageContents) {
                assertTrue(page.lines.all { it.bbox.left >= -0.5f && it.bbox.top >= -0.5f })
                assertTrue(page.lines.all { it.bbox.right <= page.width + 0.5f && it.bbox.bottom <= page.height + 0.5f })
            }
            val source = session.currentPageSource!!
            val activePage = source.renderPage(0, page1.analysisScale)
            val activePixels = IntArray(activePage.width * activePage.height)
            activePage.getPixels(activePixels, 0, activePage.width, 0, 0, activePage.width, activePage.height)
            assertTrue("applied page is binary black/white", activePixels.all { it == BLACK || it == WHITE })
            assertEquals(page1.width * page1.analysisScale, activePage.width.toFloat(), 1.5f)
            // Preview a different candidate without replacing the active processing.
            val preview = source.renderPreview(
                0, page1.analysisScale,
                PagePreprocessSettings(binarization = BinarizationConfig(enabled = true, threshold = 200, minSpecklePixels = 4)),
            )
            assertTrue("preview with crop removed is wider than applied crop", preview.width > activePage.width)
            assertEquals(page2.width * page1.analysisScale, preview.width.toFloat(), 1.5f)
            preview.recycle()
            println(
                "PREPROCESS pages=${result.pageMetas.size} p1=${page1.width}x${page1.height} " +
                    "p2=${page2.width}x${page2.height} lines=${result.pageContents.map { it.lines.size }}",
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun manualRotationIsAppliedBeforeOcrThroughTheRealReaderSession() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "preprocess_rotated_scan2.pdf")
        context.assets.open("samples/low_quality_scan.pdf").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val settings = PagePreprocessSettings(
            rules = listOf(
                PageRangeRule(
                    id = 21, startPage = 1, endPage = 2, scope = PageScope.ALL,
                    margins = CropMargins(),
                    rotation = RotationCorrection(RotationCorrectionMode.MANUAL, 5f),
                ),
            ),
        )
        val session = ReaderSession(context)
        try {
            val result = session.analyze(file.absolutePath, settings) { _, _, _ -> }
            val source = session.currentPageSource!!
            val page = result.pageMetas[0]
            val raw = source.renderPreview(0, page.analysisScale, PagePreprocessSettings())
            val radians = Math.toRadians(5.0)
            val expectedW = ceil(raw.width * cos(radians) + raw.height * sin(radians)).toInt()
            val expectedH = ceil(raw.width * sin(radians) + raw.height * cos(radians)).toInt()
            try {
                assertTrue("rotated page must be wider than its upright render", page.width > raw.width / page.analysisScale)
                assertEquals(expectedW.toFloat(), page.width * page.analysisScale, 1.5f)
                assertEquals(expectedH.toFloat(), page.height * page.analysisScale, 1.5f)
                assertTrue("rotated pages still produce OCR lines", result.pageContents.all { it.lines.isNotEmpty() })
                val rendered = source.renderPage(0, page.analysisScale)
                assertEquals(expectedW, rendered.width)
                assertEquals(expectedH, rendered.height)
            } finally {
                raw.recycle()
            }
        } finally {
            session.close()
            file.delete()
        }
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
        const val DARK = 0xFF303030.toInt()
    }
}
