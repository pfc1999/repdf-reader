package com.repdf.app.pdf

import android.graphics.Bitmap
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.RectF
import java.io.Closeable

/** Rendering surface shared by live MuPDF pages and pages restored from the result cache. */
interface PageBitmapSource : Closeable {
    suspend fun renderPage(pageIndex: Int, scale: Float): Bitmap

    suspend fun cropPage(
        pageIndex: Int,
        bbox: RectF,
        scale: Float,
        pageWidth: Float,
        pageHeight: Float,
    ): Bitmap

    /** Preview candidate preprocessing from the original PDF without changing active results. */
    suspend fun renderPreview(
        pageIndex: Int,
        scale: Float,
        settings: PagePreprocessSettings,
    ): Bitmap
}
