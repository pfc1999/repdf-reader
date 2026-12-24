package com.repdf.app.pdf

import android.graphics.Bitmap
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.RectF

/**
 * Exposes only kept logical pages while delegating pixels to their original
 * physical indices. Preprocessing rules therefore keep matching source page
 * numbers, and removed pages never enter OCR, layout or the cache.
 */
class PageIndexMapSource(
    private val delegate: PageBitmapSource,
    private val physicalPages: IntArray,
) : PageBitmapSource {
    val logicalPageCount: Int get() = physicalPages.size

    fun physicalIndex(logicalIndex: Int): Int = physicalPages[logicalIndex]

    override suspend fun renderPage(pageIndex: Int, scale: Float): Bitmap =
        delegate.renderPage(physicalIndex(pageIndex), scale)

    override suspend fun cropPage(
        pageIndex: Int,
        bbox: RectF,
        scale: Float,
        pageWidth: Float,
        pageHeight: Float,
    ): Bitmap = delegate.cropPage(physicalIndex(pageIndex), bbox, scale, pageWidth, pageHeight)

    override suspend fun renderPreview(
        pageIndex: Int,
        scale: Float,
        settings: PagePreprocessSettings,
    ): Bitmap = delegate.renderPreview(physicalIndex(pageIndex), scale, settings)

    override suspend fun renderGlyphVariant(
        pageIndex: Int,
        scale: Float,
        binarize: Boolean,
        threshold: Int,
        minSpecklePixels: Int,
    ): Bitmap = delegate.renderGlyphVariant(
        physicalIndex(pageIndex), scale, binarize, threshold, minSpecklePixels,
    )

    override fun close() = delegate.close()
}
