package com.repdf.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.repdf.app.analysis.ReaderSession
import com.repdf.app.cache.CacheGenerationStatus
import com.repdf.app.cache.DocumentCache
import com.repdf.app.pdf.PageMeta
import com.repdf.core.BinarizationConfig
import com.repdf.core.CropMargins
import com.repdf.core.PageContent
import com.repdf.core.PageKind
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
            val ticket = DocumentCache.beginFresh(
                context, file.absolutePath, "缓存回归测试", settings, result.pageMetas.size,
            )
            cachedId = ticket.manifestId
            assertEquals(CacheGenerationStatus.PROCESSING, ticket.status)
            assertEquals(0, ticket.completedPages)
            val writer = DocumentCache.CacheChunkWriter(context, ticket)
            for ((index, meta) in result.pageMetas.withIndex()) {
                val bitmap = source.renderPage(meta.pageIndex, meta.analysisScale)
                assertTrue(writer.appendPage(result.pageContents[index], meta, bitmap))
            }
            assertTrue(writer.finish())

            val summary = DocumentCache.list(context).first { it.id == ticket.manifestId }
            assertEquals(CacheGenerationStatus.COMPLETE, summary.status)
            assertEquals(2, summary.readyPages)
            assertEquals(2, summary.pageCount)
            assertEquals("缓存回归测试", summary.title)
            assertTrue(summary.processingLabel.contains("二值化"))
            assertFalse(summary.pendingReprocess)
            val entryDir = File(context.filesDir, "repdf_cache/${ticket.manifestId}")
            assertTrue(File(entryDir, "source.pdf").isFile)
            assertTrue(File(entryDir, "manifest.bin").isFile)
            val chunkDir = File(entryDir, "generations/${ticket.generationId}/chunks/chunk_000000_000002")
            assertTrue(File(chunkDir, "payload.bin").isFile)
            assertTrue(File(chunkDir, "page_0000.png").isFile)
            assertTrue(File(chunkDir, "page_0001.png").isFile)

            // Close the live OCR session; restoring must rely solely on disk.
            session.close()
            val cached = DocumentCache.load(context, ticket.manifestId)
            assertNotNull("cached analysis should deserialize", cached)
            cached!!
            assertTrue(cached.isComplete)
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

            assertTrue(DocumentCache.remove(context, ticket.manifestId))
            assertFalse(DocumentCache.list(context).any { it.id == ticket.manifestId })
            assertNull(DocumentCache.load(context, ticket.manifestId))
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

    @Test
    fun chunkWriterCommitsTwoThenTenPagesAndResumesPartialAndPendingReprocess() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(context.cacheDir, "chunk_resume_${System.nanoTime()}.pdf")
        sourceFile.writeText("dummy source for chunk boundary and resume test")
        var id: String? = null
        val settings = PagePreprocessSettings()
        val total = 25
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        fun page(i: Int): Pair<PageContent, PageMeta> =
            PageContent(
                pageIndex = i, width = 8f, height = 8f, kind = PageKind.SCANNED,
                lines = emptyList(), objects = emptyList(), charCount = i,
            ) to PageMeta(i, 8f, 8f, 1f)

        try {
            val ticket = DocumentCache.beginFresh(context, sourceFile.absolutePath, "分块测试", settings, total)
            id = ticket.manifestId
            val writer = DocumentCache.CacheChunkWriter(context, ticket)
            for (i in 0..2) {
                val (content, meta) = page(i)
                assertTrue(writer.appendPage(content, meta, bitmap))
            }
            // First two pages became a chunk; page 3 is still in the hidden staging chunk.
            assertEquals(2, DocumentCache.readGenerationPages(context, id, ticket.generationId)!!.completedPages)
            writer.flushPartial()
            assertEquals(3, DocumentCache.readGenerationPages(context, id, ticket.generationId)!!.completedPages)

            // A fresh call with the same settings resumes the same generation at page 3.
            val resumed = DocumentCache.beginFresh(context, sourceFile.absolutePath, "分块测试", settings, total)
            assertEquals(ticket.generationId, resumed.generationId)
            assertEquals(3, resumed.completedPages)
            val writer2 = DocumentCache.CacheChunkWriter(context, resumed)
            for (i in 3..11) {
                val (content, meta) = page(i)
                assertTrue(writer2.appendPage(content, meta, bitmap))
            }
            val at12 = DocumentCache.list(context).first { it.id == id }
            assertEquals(CacheGenerationStatus.PROCESSING, at12.status)
            assertEquals(12, at12.readyPages)
            assertEquals(CacheGenerationStatus.PROCESSING, at12.status)
            assertEquals(12, DocumentCache.readGenerationPages(context, id, ticket.generationId)!!.pageContents.size)
            for (i in 12..24) {
                val (content, meta) = page(i)
                assertTrue(writer2.appendPage(content, meta, bitmap))
            }
            assertTrue(writer2.finish())
            val complete = DocumentCache.list(context).first { it.id == id }
            assertEquals(CacheGenerationStatus.COMPLETE, complete.status)
            assertEquals(25, complete.readyPages)
            assertFalse(complete.pendingReprocess)
            val all = DocumentCache.readGenerationPages(context, id, ticket.generationId)!!
            assertEquals((0 until 25).toList(), all.pageContents.map { it.charCount })
            val chunksDir = File(context.filesDir, "repdf_cache/$id/generations/${ticket.generationId}/chunks")
            assertEquals(
                listOf(
                    "chunk_000000_000002",
                    "chunk_000002_000003",
                    "chunk_000003_000012",
                    "chunk_000012_000022",
                    "chunk_000022_000025",
                ),
                chunksDir.listFiles()!!.filter { it.isDirectory }.map { it.name }.sorted(),
            )
            val loaded = DocumentCache.load(context, id)!!
            assertTrue(loaded.isComplete)
            assertEquals(25, loaded.pageMetas.size)
            assertEquals(25, loaded.document.pageCount)
            loaded.source.close()

            // Reprocess writes a pending generation while the old complete one remains readable.
            val reprocess = DocumentCache.beginReprocess(context, id)!!
            assertTrue(reprocess.generationId != ticket.generationId)
            assertEquals(0, reprocess.completedPages)
            val rw = DocumentCache.CacheChunkWriter(context, reprocess)
            val (c0, m0) = page(0)
            assertTrue(rw.appendPage(c0, m0, bitmap))
            rw.flushPartial() // first page of a pending reprocess is a committed resume point
            val waiting = DocumentCache.list(context).first { it.id == id }
            assertEquals(CacheGenerationStatus.COMPLETE, waiting.status)
            assertTrue(waiting.pendingReprocess)
            assertEquals(1, waiting.pendingReadyPages)
            val oldStillReadable = DocumentCache.load(context, id)!!
            assertEquals(ticket.generationId, oldStillReadable.generationId)
            assertEquals(25, oldStillReadable.pageContents.size)
            oldStillReadable.source.close()

            val reprocessResumed = DocumentCache.beginReprocess(context, id)!!
            assertEquals(reprocess.generationId, reprocessResumed.generationId)
            assertEquals(1, reprocessResumed.completedPages)
            val rw2 = DocumentCache.CacheChunkWriter(context, reprocessResumed)
            for (i in 1 until total) {
                val (content, meta) = page(i)
                assertTrue(rw2.appendPage(content, meta, bitmap))
            }
            assertTrue(rw2.finish())
            val finalSummary = DocumentCache.list(context).first { it.id == id }
            assertEquals(CacheGenerationStatus.COMPLETE, finalSummary.status)
            assertFalse(finalSummary.pendingReprocess)
            val finalLoaded = DocumentCache.load(context, id)!!
            assertEquals(reprocess.generationId, finalLoaded.generationId)
            finalLoaded.source.close()
            assertFalse(
                "old generation is cleaned after pending becomes primary",
                File(context.filesDir, "repdf_cache/$id/generations/${ticket.generationId}").exists(),
            )
            assertTrue(DocumentCache.remove(context, id))
            assertFalse(DocumentCache.list(context).any { it.id == id })
            id = null
        } finally {
            bitmap.recycle()
            id?.let { DocumentCache.remove(context, it) }
            sourceFile.delete()
        }
    }
}
