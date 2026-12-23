package com.repdf.app.analysis

import android.content.Context
import com.repdf.app.layout.OnDeviceLayoutModel
import com.repdf.app.ocr.OnDeviceOcr
import com.repdf.app.pdf.PageMeta
import com.repdf.app.pdf.PageBitmapSource
import com.repdf.app.pdf.PdfPageSource
import com.repdf.core.DocumentAnalyzer
import com.repdf.core.DocumentLayout
import com.repdf.core.PageContent
import com.repdf.core.PageKind
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.ReflowBuilder
import com.repdf.core.ReflowDocument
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

/**
 * Owns the lifecycle of one opened PDF: MuPDF page source, OCR engine and the
 * analysis results. The crop loader in the UI keeps using [pageSource] after
 * analysis to render crops lazily.
 */
class ReaderSession(private val context: Context) : Closeable {

    private var pageSource: PdfPageSource? = null
    private var ocr: OnDeviceOcr? = null
    private var layoutModel: OnDeviceLayoutModel? = null
    @Volatile
    private var closed = false

    val currentPageSource: PageBitmapSource? get() = pageSource

    suspend fun analyze(
        path: String,
        preprocessing: PagePreprocessSettings = PagePreprocessSettings(),
        onProgress: (done: Int, total: Int, stage: String) -> Unit,
    ): SessionResult {
        val source = PdfPageSource(path)
        source.preprocessing = preprocessing
        pageSource = source
        val recognizer = OnDeviceOcr()
        ocr = recognizer
        val layoutEngine = try {
            OnDeviceLayoutModel(context).also { layoutModel = it }
        } catch (t: Throwable) {
            // Missing/unsupported ONNX runtime must not break reading; the
            // geometric analyzer remains the fallback.
            null
        }
        try {
            val pageCount = source.pageCount
            val pages = ArrayList<PageContent>(pageCount)
            val metas = ArrayList<PageMeta>(pageCount)
            var ocrPages = 0
            var nativePages = 0

            for (index in 0 until pageCount) {
                check(!closed) { "Session closed" }
                onProgress(index, pageCount, "解析页面")
                val extracted = source.extractPage(index)
                val scale = source.analysisScale(extracted.width, extracted.height)
                val processPlan = preprocessing.planFor(index + 1)
                if (processPlan != null && processPlan.changesImage) {
                    // A processed page is now a raster document: use the exact
                    // processed bitmap for OCR, layout hints and later crops.
                    ocrPages++
                    onProgress(index, pageCount, "页面预处理")
                    val processed = source.renderPage(index, scale)
                    val logicalWidth = processed.width / scale
                    val logicalHeight = processed.height / scale
                    metas.add(PageMeta(index, logicalWidth, logicalHeight, scale))
                    onProgress(index, pageCount, "端上 OCR")
                    val ocrLines = recognizer.recognize(index, processed, scale)
                    onProgress(index, pageCount, "端上版面模型")
                    val hints = try {
                        layoutEngine?.detect(processed, scale) ?: emptyList()
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    pages.add(
                        PageContent(
                            pageIndex = index,
                            width = logicalWidth,
                            height = logicalHeight,
                            kind = PageKind.SCANNED,
                            lines = ocrLines,
                            objects = emptyList(),
                            charCount = ocrLines.sumOf { it.text.length },
                            layoutHints = hints,
                        ),
                    )
                    onProgress(index + 1, pageCount, "端上 OCR/版面分析")
                    continue
                }
                metas.add(PageMeta(index, extracted.width, extracted.height, scale))

                if (extracted.nativeTextUsable) {
                    nativePages++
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
                    onProgress(index, pageCount, "端上版面模型")
                    val pageBitmap = source.renderPage(index, scale)
                    val hints = try {
                        layoutEngine?.detect(pageBitmap, scale) ?: emptyList()
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    pages.add(
                        PageContent(
                            pageIndex = index,
                            width = extracted.width,
                            height = extracted.height,
                            kind = PageKind.NATIVE,
                            lines = extracted.lines,
                            objects = objects,
                            charCount = extracted.charCount,
                            layoutHints = hints,
                        ),
                    )
                } else {
                    ocrPages++
                    onProgress(index, pageCount, "端上 OCR")
                    val bitmap = source.renderPage(index, scale)
                    val ocrLines = recognizer.recognize(index, bitmap, scale)
                    onProgress(index, pageCount, "端上版面模型")
                    val hints = try {
                        layoutEngine?.detect(bitmap, scale) ?: emptyList()
                    } catch (t: Throwable) {
                        emptyList()
                    }
                    val objects = extracted.imageBoxes.map { SourceObject(it, SourceObjectKind.IMAGE) }
                    pages.add(
                        PageContent(
                            pageIndex = index,
                            width = extracted.width,
                            height = extracted.height,
                            kind = PageKind.SCANNED,
                            lines = ocrLines,
                            objects = objects,
                            charCount = ocrLines.sumOf { it.text.length },
                            layoutHints = hints,
                        ),
                    )
                }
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
            recognizer.close()
            ocr = null
        }
    }

    override fun close() {
        if (closed) return
        closed = true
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
        try {
            pageSource?.close()
        } catch (_: Exception) {
        }
        pageSource = null
    }
}
