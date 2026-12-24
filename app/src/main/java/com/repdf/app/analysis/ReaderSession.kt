package com.repdf.app.analysis

import android.content.Context
import android.graphics.Bitmap
import com.repdf.app.layout.OnDeviceLayoutModel
import com.repdf.app.ocr.OnDeviceOcr
import com.repdf.app.pdf.ExtractedPage
import com.repdf.app.pdf.PageBitmapSource
import com.repdf.app.pdf.PageMeta
import com.repdf.app.pdf.PageIndexMapSource
import com.repdf.app.pdf.PdfPageSource
import com.repdf.core.DocumentAnalyzer
import com.repdf.core.DocumentLayout
import com.repdf.core.PageContent
import com.repdf.core.PageKind
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.ReflowBuilder
import com.repdf.core.ReflowDocument
import com.repdf.core.StandardPdfMode
import com.repdf.core.PageRangeAction
import com.repdf.core.SourceObject
import com.repdf.core.SourceObjectKind
import com.repdf.core.VectorRegionBuilder
import com.repdf.core.medianOrNull
import com.repdf.core.planFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import kotlin.math.max

data class SessionResult(
    val document: ReflowDocument,
    val layout: DocumentLayout,
    val pageContents: List<PageContent>,
    val pageMetas: List<PageMeta>,
)

/** Output of the render/prefetch stage for one page. The bitmap is kept for layout hints and cache write. */
data class PreparedPage(
    val pageIndex: Int,
    val extracted: ExtractedPage,
    val meta: PageMeta,
    val scale: Float,
    val forceRaster: Boolean,
    val needsOcr: Boolean,
    val bitmap: Bitmap,
)

/** Output of the OCR/layout analysis stage for one page. */
data class PageAnalysis(
    val content: PageContent,
    val meta: PageMeta,
)

/**
 * Owns one opened PDF's MuPDF source, OCR and layout engine. The original
 * [analyze] entry point remains the sequential convenience API used by
 * validation; the progressive reader uses [initialize], [preparePage] and
 * [analyzePrepared] so rendering of the next page can overlap OCR of the
 * current page. Only one analysis/OCR call is active at a time because ML Kit
 * and the ONNX session are intentionally not shared across threads.
 */
class ReaderSession(private val context: Context) : Closeable {

    private var pageSource: PdfPageSource? = null
    private var logicalSource: PageIndexMapSource? = null
    private var ocr: OnDeviceOcr? = null
    private var layoutModel: OnDeviceLayoutModel? = null
    @Volatile
    private var closed = false

    val currentPageSource: PageBitmapSource? get() = logicalSource ?: pageSource
    /** Original physical PDF source, used only for preprocessing previews in original page numbering. */
    val originalPageSource: PdfPageSource? get() = pageSource

    /** Open the PDF and initialize OCR/layout engines. Returns the total page count. */
    suspend fun initialize(
        path: String,
        preprocessing: PagePreprocessSettings = PagePreprocessSettings(),
    ): Int {
        if (pageSource != null || ocr != null || layoutModel != null) close()
        closed = false
        val source = PdfPageSource(path)
        source.preprocessing = preprocessing
        pageSource = source
        val keptPhysicalPages = (0 until source.pageCount)
            .filter { physical -> preprocessing.planFor(physical + 1)?.removePage != true }
            .toIntArray()
        val mapped = PageIndexMapSource(source, keptPhysicalPages)
        logicalSource = mapped
        val recognizer = OnDeviceOcr()
        ocr = recognizer
        val layoutEngine = try {
            OnDeviceLayoutModel(context).also { layoutModel = it }
        } catch (_: Throwable) {
            // Missing/unsupported ONNX runtime must not break reading.
            null
        }
        return mapped.logicalPageCount
    }

    /**
     * Render/preprocess one page. This is the only stage that touches MuPDF;
     * the renderer coroutine can run it while the analysis stage uses the
     * previously prepared bitmap with ML Kit / ONNX.
     */
    suspend fun preparePage(index: Int, onStage: (String) -> Unit = {}): PreparedPage {
        check(!closed) { "Session closed" }
        val source = pageSource ?: error("ReaderSession is not initialized")
        val mapped = logicalSource ?: error("ReaderSession is not initialized")
        val physicalIndex = mapped.physicalIndex(index)
        val extracted = source.extractPage(physicalIndex)
        val scale = source.analysisScale(extracted.width, extracted.height)
        val plan = source.preprocessing.planFor(physicalIndex + 1)
        val forceRaster = plan?.removePage != true && (
            source.preprocessing.standardPdfMode == StandardPdfMode.RENDERED_IMAGE ||
                (plan != null && plan.changesImage)
            )
        onStage(if (forceRaster) "页面预处理" else "预取页面渲染")
        val bitmap = source.renderPage(physicalIndex, scale)
        val meta = if (forceRaster) {
            PageMeta(index, bitmap.width / scale, bitmap.height / scale, scale)
        } else {
            PageMeta(index, extracted.width, extracted.height, scale)
        }
        val needsOcr = forceRaster || !extracted.nativeTextUsable
        return PreparedPage(index, extracted, meta, scale, forceRaster, needsOcr, bitmap)
    }

    /** OCR (when needed) + layout hints for an already rendered page; no MuPDF calls. */
    suspend fun analyzePrepared(prepared: PreparedPage, onStage: (String) -> Unit = {}): PageAnalysis {
        check(!closed) { "Session closed" }
        val recognizer = ocr ?: error("OCR engine is not initialized")
        val source = pageSource ?: error("ReaderSession is not initialized")
        val extracted = prepared.extracted
        val bitmap = prepared.bitmap
        val scale = prepared.scale
        val hints = try {
            onStage("端上版面模型")
            layoutModel?.detect(bitmap, scale) ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
        val content: PageContent
        if (!prepared.forceRaster && extracted.nativeTextUsable) {
            val medianLineHeight = medianOrNull(extracted.lines.map { it.bbox.height }.filter { it > 0f })
                ?: (extracted.height * 0.016f)
            val vectorRegions = VectorRegionBuilder.build(
                boxes = extracted.vectorBoxes,
                pageWidth = extracted.width,
                pageHeight = extracted.height,
                medianLineHeight = max(1f, medianLineHeight),
            )
            val objects = extracted.imageBoxes.map { SourceObject(it, SourceObjectKind.IMAGE) } +
                vectorRegions.map { SourceObject(it, SourceObjectKind.VECTOR) }
            content = PageContent(
                pageIndex = prepared.pageIndex,
                width = extracted.width,
                height = extracted.height,
                kind = PageKind.NATIVE,
                lines = extracted.lines,
                objects = objects,
                charCount = extracted.charCount,
                layoutHints = hints,
            )
        } else {
            onStage("端上 OCR")
            val ocrLines = recognizer.recognize(prepared.pageIndex, bitmap, scale)
            val objects = if (prepared.forceRaster) {
                emptyList()
            } else {
                extracted.imageBoxes.map { SourceObject(it, SourceObjectKind.IMAGE) }
            }
            content = PageContent(
                pageIndex = prepared.pageIndex,
                width = prepared.meta.width,
                height = prepared.meta.height,
                kind = PageKind.SCANNED,
                lines = ocrLines,
                objects = objects,
                charCount = ocrLines.sumOf { it.text.length },
                layoutHints = hints,
            )
        }
        return PageAnalysis(content, prepared.meta)
    }

    /** Sequential compatibility API; shares exactly the staged implementation above. */
    suspend fun analyze(
        path: String,
        preprocessing: PagePreprocessSettings = PagePreprocessSettings(),
        onProgress: (done: Int, total: Int, stage: String) -> Unit,
    ): SessionResult {
        val pageCount = initialize(path, preprocessing)
        try {
            val pages = ArrayList<PageContent>(pageCount)
            val metas = ArrayList<PageMeta>(pageCount)
            var ocrPages = 0
            var nativePages = 0
            for (index in 0 until pageCount) {
                check(!closed) { "Session closed" }
                onProgress(index, pageCount, "解析页面")
                val prepared = preparePage(index) { stage -> onProgress(index, pageCount, stage) }
                val analyzed = analyzePrepared(prepared) { stage -> onProgress(index, pageCount, stage) }
                pages.add(analyzed.content)
                metas.add(analyzed.meta)
                if (analyzed.content.kind == PageKind.NATIVE) nativePages++ else ocrPages++
                onProgress(index + 1, pageCount, if (nativePages > 0) "解析/OCR" else "端上 OCR")
            }
            onProgress(pageCount, pageCount, "版面分析")
            val layout = withContext(Dispatchers.Default) { DocumentAnalyzer.analyze(pages) }
            val document = withContext(Dispatchers.Default) { ReflowBuilder.build(layout) }
            return SessionResult(document = document, layout = layout, pageContents = pages, pageMetas = metas)
        } catch (t: Throwable) {
            close()
            throw t
        } finally {
            closeAnalysisEngines()
        }
    }

    /** Free OCR/layout model memory after the last page is analyzed, retaining the PDF page source. */
    fun closeAnalysisEngines() {
        try {
            ocr?.close()
        } catch (_: Exception) {
        }
        ocr = null
        try {
            layoutModel?.close()
        } catch (_: Exception) {
        }
        layoutModel = null
    }

    override fun close() {
        if (closed) return
        closed = true
        closeAnalysisEngines()
        try {
            pageSource?.close()
        } catch (_: Exception) {
        }
        pageSource = null
        logicalSource = null
    }
}
