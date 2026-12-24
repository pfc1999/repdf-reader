package com.repdf.app.render

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.repdf.app.pdf.PageMeta
import com.repdf.app.pdf.PageBitmapSource
import com.repdf.core.OcrToken
import com.repdf.core.BinarizationConfig
import com.repdf.core.GlyphDisplayMode
import com.repdf.core.RectF
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class TokenCrop(
    val image: ImageBitmap,
    val renderScale: Float,
)

/**
 * Lazily turns source-page regions into Compose images. Token crops come from
 * the cached analysis-resolution page bitmap; large figure/table crops are
 * re-rendered at display resolution so they stay sharp.
 */
class CropLoader(
    private val source: PageBitmapSource,
    private val metas: List<PageMeta>,
) {
    @Volatile
    private var metaByPage = metas.associateBy { it.pageIndex }
    private val tokenCache = object : LruCache<String, ImageBitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int = value.width * value.height * 4
    }

    fun meta(pageIndex: Int): PageMeta? = metaByPage[pageIndex]

    /** Progressive publication adds page metadata while the same loader keeps its token cache. */
    fun updateMetas(metas: List<PageMeta>) {
        metaByPage = metas.associateBy { it.pageIndex }
    }

    private fun effectiveScale(scale: Float): Float = (scale * 4f).roundToInt().coerceAtLeast(1) / 4f

    suspend fun loadTokenCrops(
        tokens: List<OcrToken>,
        removePaper: Boolean,
        invert: Boolean,
        displayMode: GlyphDisplayMode = GlyphDisplayMode.ORIGINAL_IMAGE,
        binarization: BinarizationConfig = BinarizationConfig(),
    ): List<TokenCrop?> = withContext(Dispatchers.Default) {
        val result = arrayOfNulls<TokenCrop>(tokens.size)
        for ((index, token) in tokens.withIndex()) {
            if (token.isWhitespace) continue
            val crop = token.crop ?: continue
            val meta = metaByPage[token.pageIndex] ?: continue
            val scale = effectiveScale(meta.analysisScale)
            val key = buildString {
                append("t|").append(token.pageIndex).append('|')
                append((crop.left * 10).roundToInt()).append(',')
                append((crop.top * 10).roundToInt()).append(',')
                append((crop.right * 10).roundToInt()).append(',')
                append((crop.bottom * 10).roundToInt()).append('|')
                append(removePaper).append('|').append(invert)
                append('|').append(displayMode)
                if (displayMode == GlyphDisplayMode.BINARY) {
                    append('|').append(binarization.threshold).append('|').append(binarization.minSpecklePixels)
                }
            }
            val cached = tokenCache.get(key)
            if (cached != null) {
                result[index] = TokenCrop(cached, scale)
                continue
            }

            val pageBitmap = source.renderGlyphVariant(
                pageIndex = token.pageIndex,
                scale = scale,
                binarize = displayMode == GlyphDisplayMode.BINARY,
                threshold = binarization.threshold,
                minSpecklePixels = binarization.minSpecklePixels,
            )
            val left = floor(crop.left * scale).toInt().coerceIn(0, max(0, pageBitmap.width - 1))
            val top = floor(crop.top * scale).toInt().coerceIn(0, max(0, pageBitmap.height - 1))
            val right = ceil(crop.right * scale).toInt().coerceIn(left + 1, pageBitmap.width)
            val bottom = ceil(crop.bottom * scale).toInt().coerceIn(top + 1, pageBitmap.height)
            val cropped = Bitmap.createBitmap(pageBitmap, left, top, right - left, bottom - top)
            val processed = if (removePaper || invert) InkMatte.apply(cropped, invert) else cropped
            val image = processed.asImageBitmap()
            tokenCache.put(key, image)
            result[index] = TokenCrop(image, scale)
        }
        result.toList()
    }

    /** Figure/table/formula crop rendered at display resolution. */
    suspend fun loadCropImage(
        pageIndex: Int,
        bbox: RectF,
        targetWidthPx: Float,
    ): ImageBitmap? = withContext(Dispatchers.Default) {
        val meta = metaByPage[pageIndex] ?: return@withContext null
        if (bbox.width <= 0f || bbox.height <= 0f) return@withContext null
        val desired = (targetWidthPx / bbox.width).coerceIn(1f, 4f)
        val maxDimScale = 2800f / max(meta.width, meta.height)
        val scale = effectiveScale(min(desired, maxDimScale))
        val bitmap = source.cropPage(pageIndex, bbox, scale, meta.width, meta.height)
        bitmap.asImageBitmap()
    }

    /** Whole page at analysis resolution, used by the debug overlay. */
    suspend fun loadPageImage(pageIndex: Int): ImageBitmap? = withContext(Dispatchers.Default) {
        val meta = metaByPage[pageIndex] ?: return@withContext null
        source.renderPage(pageIndex, meta.analysisScale).asImageBitmap()
    }
}
