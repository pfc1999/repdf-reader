package com.repdf.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.repdf.app.analysis.ReaderSession
import com.repdf.app.cache.DocumentCache
import com.repdf.core.BinarizationConfig
import com.repdf.core.CropMargins
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.PageRangeRule
import com.repdf.core.PageScope
import com.repdf.core.RectF
import com.repdf.core.RotationCorrection
import com.repdf.core.RotationCorrectionMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class DocumentCacheTest {

    @Test
    fun savedAnalysisRestoresFromDiskWithoutRunningOcrAndCanBeRemoved() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.cacheDir, "document_cache_test_scan2.pdf")
        context.assets.open("samples/low_quality_scan.pdf").use { input ->
            file.outputStream().use { output -> input.copyTo(output) }
        }
        val settings = PagePreprocessSettings(
            rules = listOf(
                PageRangeRule(
                    id = 901, startPage = 1, endPage = 2, scope = PageScope.ALL,
                    margins = CropMargins(topPercent = 5, leftPercent = 3),
                    rotation = RotationCorrection(RotationCorrectionMode.OFF),
                ),
            ),
            binarization = BinarizationConfig(enabled = true, threshold = 200, minSpecklePixels = 4),
        )
        var cachedId: String? = null
        val session = ReaderSession(context)
        try {
            val result = session.analyze(file.absolutePath, settings) { _, _, _ -> }
            val source = session.currentPageSource!!
            val summary = DocumentCache.save(
                context = context,
                sourcePath = file.absolutePath,
                title = "缓存回归测试",
                preprocess = settings,
                result = result,
                source = source,
            )
            assertNotNull("cache save should succeed", summary)
            cachedId = summary!!.id
            val entryDir = File(context.filesDir, "repdf_cache/${summary.id}")
            assertTrue(File(entryDir, "source.pdf").isFile)
            assertTrue(File(entryDir, "analysis.bin").isFile)
            assertTrue(File(entryDir, "meta.json").isFile)
            assertTrue(File(entryDir, "pages/page_0000.png").isFile)
            assertTrue(File(entryDir, "pages/page_0001.png").isFile)
            assertEquals(2, summary.pageCount)
            assertTrue(summary.processingLabel.contains("二值化"))
            assertTrue(DocumentCache.list(context).any { it.id == summary.id })

            // Close the live OCR session; restoring must rely solely on disk.
            session.close()
            val cached = DocumentCache.load(context, summary.id)
            assertNotNull("cached analysis should deserialize", cached)
            cached!!
            assertEquals(result.document.items, cached.document.items)
            assertEquals(result.document.blocks, cached.document.blocks)
            assertEquals(result.layout, cached.layout)
            assertEquals(result.pageContents, cached.pageContents)
            assertEquals(result.pageMetas, cached.pageMetas)
            assertEquals(settings, cached.preprocess)
            val meta = cached.pageMetas[0]
            val page = cached.source.renderPage(0, meta.analysisScale)
            assertEquals(meta.width * meta.analysisScale, page.width.toFloat(), 1.5f)
            val rawPreview = cached.source.renderPreview(0, meta.analysisScale, PagePreprocessSettings())
            assertTrue("cached preview must reach the original uncropped PDF page", rawPreview.width > page.width)
            assertTrue(rawPreview.height > page.height)
            rawPreview.recycle()
            val crop = cached.source.cropPage(
                pageIndex = 0,
                bbox = RectF(10f, 10f, 60f, 60f),
                scale = meta.analysisScale,
                pageWidth = meta.width,
                pageHeight = meta.height,
            )
            assertTrue(crop.width in 1..page.width)
            assertTrue(crop.height in 1..page.height)
            cached.source.close()

            assertTrue(DocumentCache.remove(context, summary.id))
            assertFalse(DocumentCache.list(context).any { it.id == summary.id })
            assertNull(DocumentCache.load(context, summary.id))
            assertFalse(entryDir.exists())
            cachedId = null
        } finally {
            try {
                session.close()
            } catch (_: Throwable) {
            }
            cachedId?.let { DocumentCache.remove(context, it) }
            file.delete()
        }
    }
}
