package com.repdf.app.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.LruCache
import com.artifex.mupdf.fitz.Document
import com.artifex.mupdf.fitz.Font
import com.artifex.mupdf.fitz.Image
import com.artifex.mupdf.fitz.Matrix
import com.artifex.mupdf.fitz.Point
import com.artifex.mupdf.fitz.Quad
import com.artifex.mupdf.fitz.Rect
import com.artifex.mupdf.fitz.StructuredTextWalker
import com.artifex.mupdf.fitz.StructuredTextWalker.VectorInfo
import com.artifex.mupdf.fitz.android.AndroidDrawDevice
import com.repdf.core.PageContent
import com.repdf.core.CropMargins
import com.repdf.core.PageKind
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.PageProcessPlan
import com.repdf.core.RectF
import com.repdf.core.SourceLine
import com.repdf.core.SourceObject
import com.repdf.core.SourceObjectKind
import com.repdf.core.SourceRun
import com.repdf.core.TextStyle
import com.repdf.core.VectorRegionBuilder
import com.repdf.core.planFor
import com.repdf.core.unionAll
import com.repdf.app.render.PageImageProcessor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import java.io.Closeable
import java.io.Serializable

data class ExtractedPage(
    val pageIndex: Int,
    val width: Float,
    val height: Float,
    val lines: List<SourceLine>,
    val charCount: Int,
    val imageBoxes: List<RectF>,
    val vectorBoxes: List<RectF>,
    val nativeTextUsable: Boolean,
)

data class PageMeta(
    val pageIndex: Int,
    val width: Float,
    val height: Float,
    val analysisScale: Float,
) : Serializable

/**
 * Thread-safe owner of the MuPDF document. MuPDF's JNI objects are not
 * thread-safe, so every document/page call is serialized through [mutex].
 * Rendered page bitmaps are cached in a byte-bounded LRU under the same lock.
 */
class PdfPageSource(private val path: String) : PageBitmapSource {

    private val doc: Document = Document.openDocument(path)
    val pageCount: Int = doc.countPages()
    private val mutex = Mutex()
    private val cache = object : LruCache<Long, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount
    }
    private val processedCache = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    @Volatile
    var preprocessing: PagePreprocessSettings = PagePreprocessSettings()
    @Volatile
    private var closed = false

    /** Analysis render scale: ~2400 px on the long side, quantized to 0.25. */
    fun analysisScale(width: Float, height: Float): Float {
        val raw = min(3.2f, 2400f / max(1f, max(width, height)))
        return (raw * 4f).roundToInt().coerceAtLeast(4).toFloat() / 4f
    }

    suspend fun extractPage(pageIndex: Int): ExtractedPage = withContext(Dispatchers.IO) {
        mutex.withLock { extractBlocking(pageIndex) }
    }

    override suspend fun renderPage(pageIndex: Int, scale: Float): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock { renderDisplayCached(pageIndex, scale) }
    }

    /** Render the raw MuPDF page, bypassing crop/binarization, for preprocessing previews. */
    suspend fun renderOriginalPage(pageIndex: Int, scale: Float): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock { renderRawCached(pageIndex, scale) }
    }

    /** Render a candidate preprocessing configuration without changing this source's active settings. */
    override suspend fun renderPreview(
        pageIndex: Int,
        scale: Float,
        settings: PagePreprocessSettings,
    ): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock {
            val raw = renderRawCached(pageIndex, scale)
            PageImageProcessor.apply(raw, settings.planFor(pageIndex + 1))
        }
    }

    override suspend fun renderGlyphVariant(
        pageIndex: Int,
        scale: Float,
        binarize: Boolean,
        threshold: Int,
        minSpecklePixels: Int,
    ): Bitmap = withContext(Dispatchers.IO) {
        mutex.withLock {
            val active = preprocessing.planFor(pageIndex + 1)
            if (active?.removePage == true) return@withLock renderRawCached(pageIndex, scale)
            val variant: PageProcessPlan? = if (binarize) {
                (active ?: PageProcessPlan(
                    ruleId = null,
                    margins = CropMargins(),
                    binarize = true,
                    threshold = threshold,
                    minSpecklePixels = minSpecklePixels,
                )).copy(
                    binarize = true,
                    threshold = threshold.coerceIn(0, 255),
                    minSpecklePixels = minSpecklePixels.coerceAtLeast(0),
                    removePage = false,
                )
            } else {
                active?.copy(binarize = false, removePage = false)
            }
            if (variant == null || !variant.changesImage) return@withLock renderRawCached(pageIndex, scale)
            val effectiveScale = (scale * 4f).roundToInt().coerceAtLeast(1) / 4f
            val key = "glyph|$pageIndex|$effectiveScale|${variant.hashCode()}"
            processedCache.get(key)?.let { return@withLock it }
            val raw = renderRawCached(pageIndex, effectiveScale)
            val rendered = PageImageProcessor.apply(raw, variant)
            processedCache.put(key, rendered)
            rendered
        }
    }

    override suspend fun cropPage(pageIndex: Int, bbox: RectF, scale: Float, pageWidth: Float, pageHeight: Float): Bitmap =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val page = renderDisplayCached(pageIndex, scale)
                cropBlocking(page, bbox, scale, pageWidth, pageHeight)
            }
        }

    private fun extractBlocking(pageIndex: Int): ExtractedPage {
        check(!closed) { "Document is closed" }
        val page = doc.loadPage(pageIndex)
        try {
            val bounds = page.getBounds()
            val originX = bounds.x0
            val originY = bounds.y0
            val width = bounds.x1 - bounds.x0
            val height = bounds.y1 - bounds.y0

            val lines = ArrayList<SourceLine>()
            val images = ArrayList<RectF>()
            val vectors = ArrayList<RectF>()
            var charCount = 0

            class CharInfo(
                val text: String,
                val bbox: RectF,
                val originX: Float,
                val originY: Float,
                val size: Float,
                val fontName: String,
                val bold: Boolean,
                val italic: Boolean,
                val mono: Boolean,
            )

            fun rectOf(r: Rect): RectF = RectF(
                r.x0 - originX, r.y0 - originY, r.x1 - originX, r.y1 - originY,
            )

            fun quadRect(q: Quad): RectF {
                val xs = floatArrayOf(q.ul_x, q.ur_x, q.ll_x, q.lr_x)
                val ys = floatArrayOf(q.ul_y, q.ur_y, q.ll_y, q.lr_y)
                return RectF(xs.min() - originX, ys.min() - originY, xs.max() - originX, ys.max() - originY)
            }

            val walker = object : StructuredTextWalker {
                private var blockBbox: Rect? = null
                private var lineBbox: Rect? = null
                private var lineDir: Point? = null
                private val charBuffer = ArrayList<CharInfo>()
                private var lineCounter = 0

                override fun onImageBlock(bbox: Rect, transform: Matrix, image: Image?) {
                    val r = rectOf(bbox)
                    if (r.isValid()) images.add(r)
                }

                override fun beginTextBlock(bbox: Rect) {
                    blockBbox = bbox
                }

                override fun endTextBlock() {
                    blockBbox = null
                }

                override fun beginLine(bbox: Rect, wmode: Int, dir: Point) {
                    lineBbox = bbox
                    lineDir = dir
                    charBuffer.clear()
                }

                override fun endLine() {
                    if (charBuffer.isEmpty()) return
                    val text = charBuffer.joinToString("") { it.text }
                    if (text.isBlank()) return
                    val charBbox = charBuffer.map { it.bbox }.unionAll()
                    val lineRect = lineBbox?.let { rectOf(it) }?.takeIf { it.isValid() }
                    val bbox = when {
                        lineRect == null -> charBbox
                        else -> lineRect.union(charBbox)
                    }
                    val sizes = charBuffer.map { it.size }.filter { it > 0f }
                    val avgSize = if (sizes.isEmpty()) bbox.height * 0.8f else sizes.average().toFloat()

                    val runs = ArrayList<SourceRun>()
                    var runStart = 0
                    fun styleKey(c: CharInfo): String =
                        "${c.fontName}|${(c.size * 4f).roundToInt()}|${c.bold}|${c.italic}|${c.mono}"

                    while (runStart < charBuffer.size) {
                        var runEnd = runStart + 1
                        val key = styleKey(charBuffer[runStart])
                        while (runEnd < charBuffer.size && styleKey(charBuffer[runEnd]) == key) runEnd++
                        val chars = charBuffer.subList(runStart, runEnd)
                        val first = chars.first()
                        runs.add(
                            SourceRun(
                                text = chars.joinToString("") { it.text },
                                bbox = chars.map { it.bbox }.unionAll(),
                                style = TextStyle(
                                    fontName = first.fontName,
                                    fontSize = chars.map { it.size }.average().toFloat(),
                                    bold = first.bold,
                                    italic = first.italic,
                                    monospace = first.mono,
                                ),
                            ),
                        )
                        runStart = runEnd
                    }

                    val boldChars = charBuffer.count { it.bold }
                    val italicChars = charBuffer.count { it.italic }
                    lines.add(
                        SourceLine(
                            text = text,
                            bbox = bbox,
                            baselineY = charBuffer.maxOf { it.originY },
                            fontSize = avgSize,
                            runs = runs,
                            bold = boldChars > charBuffer.size / 2,
                            italic = italicChars > charBuffer.size / 2,
                            isVertical = lineDir != null && kotlin.math.abs(lineDir!!.x) < 0.5f && kotlin.math.abs(lineDir!!.y) > 0.5f,
                            sourceOrder = lineCounter++,
                        ),
                    )
                }

                override fun onChar(c: Int, origin: Point, font: Font?, size: Float, q: Quad) {
                    val text = try {
                        String(Character.toChars(c))
                    } catch (_: Exception) {
                        ""
                    }
                    charBuffer.add(
                        CharInfo(
                            text = text,
                            bbox = quadRect(q),
                            originX = origin.x - originX,
                            originY = origin.y - originY,
                            size = size,
                            fontName = font?.name ?: "",
                            bold = font?.isBold ?: false,
                            italic = font?.isItalic ?: false,
                            mono = font?.isMono ?: false,
                        ),
                    )
                    charCount += 1
                }

                override fun beginStruct(standard: String?, raw: String?, index: Int) {}
                override fun endStruct() {}

                override fun onVector(bbox: Rect, info: VectorInfo, argb: Int) {
                    if (vectors.size > 30000) return
                    val r = rectOf(bbox)
                    if (r.isValid()) vectors.add(r)
                }
            }

            val st = page.toStructuredText("preserve-whitespace,preserve-images")
            try {
                st.walk(walker)
            } finally {
                st.destroy()
            }

            val usable = charCount >= 20 || (lines.size >= 2 && charCount >= 8)
            return ExtractedPage(
                pageIndex = pageIndex,
                width = width,
                height = height,
                lines = lines,
                charCount = charCount,
                imageBoxes = images,
                vectorBoxes = vectors,
                nativeTextUsable = usable,
            )
        } finally {
            page.destroy()
        }
    }

    private fun renderDisplayCached(pageIndex: Int, scale: Float): Bitmap {
        val plan = preprocessing.planFor(pageIndex + 1)
        if (plan == null || !plan.changesImage) return renderRawCached(pageIndex, scale)
        val effectiveScale = (scale * 4f).roundToInt().coerceAtLeast(1) / 4f
        val key = "${pageIndex}|$effectiveScale|${plan.hashCode()}"
        processedCache.get(key)?.let { return it }
        val raw = renderRawCached(pageIndex, effectiveScale)
        val processed = PageImageProcessor.apply(raw, plan)
        processedCache.put(key, processed)
        return processed
    }

    private fun renderRawCached(pageIndex: Int, scale: Float): Bitmap {
        check(!closed) { "Document is closed" }
        val scaleKey = (scale * 4f).roundToInt().coerceAtLeast(1)
        val key = (pageIndex.toLong() shl 32) or (scaleKey.toLong() and 0xffffffffL)
        cache.get(key)?.let { return it }
        val effectiveScale = scaleKey / 4f
        val bitmap = renderBlocking(pageIndex, effectiveScale)
        cache.put(key, bitmap)
        return bitmap
    }

    private fun renderBlocking(pageIndex: Int, scale: Float): Bitmap {
        val page = doc.loadPage(pageIndex)
        try {
            // AndroidDrawDevice is MuPDF's official Android page renderer: it
            // sizes the bitmap from Matrix * page bounds and accounts for the
            // page origin and rotation.
            val rendered = AndroidDrawDevice.drawPage(page, Matrix(scale))
            val opaque = Bitmap.createBitmap(rendered.width, rendered.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(opaque)
            canvas.drawColor(Color.WHITE)
            canvas.drawBitmap(rendered, 0f, 0f, null)
            rendered.recycle()
            return opaque
        } finally {
            page.destroy()
        }
    }

    private fun cropBlocking(page: Bitmap, bbox: RectF, scale: Float, pageWidth: Float, pageHeight: Float): Bitmap {
        val left = floor(bbox.left * scale).toInt().coerceIn(0, page.width)
        val top = floor(bbox.top * scale).toInt().coerceIn(0, page.height)
        val right = ceil(bbox.right * scale).toInt().coerceIn(0, page.width)
        val bottom = ceil(bbox.bottom * scale).toInt().coerceIn(0, page.height)
        val w = max(1, right - left)
        val h = max(1, bottom - top)
        val safeLeft = left.coerceAtMost(max(0, page.width - w))
        val safeTop = top.coerceAtMost(max(0, page.height - h))
        return Bitmap.createBitmap(page, safeLeft, safeTop, min(w, page.width), min(h, page.height))
    }

    override fun close() {
        if (closed) return
        closed = true
        cache.evictAll()
        processedCache.evictAll()
        try {
            doc.destroy()
        } catch (_: Exception) {
        }
    }
}

/** Convert an OCR pixel box to page points. */
fun androidRectToPage(scale: Float, left: Int, top: Int, right: Int, bottom: Int): RectF =
    RectF(left / scale, top / scale, right / scale, bottom / scale)

fun PageContent.toDebugString(): String =
    "page=${pageIndex + 1} kind=$kind lines=${lines.size} objects=${objects.size} chars=$charCount"
