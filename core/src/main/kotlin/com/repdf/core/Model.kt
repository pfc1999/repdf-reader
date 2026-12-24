package com.repdf.core

import kotlin.math.max
import kotlin.math.min
import java.io.Serializable

/**
 * Axis-aligned rectangle in source-page coordinates (PDF points, origin top-left).
 * All geometry inside :core uses page points so that native PDF coordinates and
 * OCR pixel coordinates (converted by the Android layer) are directly comparable.
 */
data class RectF(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) : Serializable {
    val width: Float get() = max(0f, right - left)
    val height: Float get() = max(0f, bottom - top)
    val area: Float get() = width * height
    val centerX: Float get() = (left + right) / 2f
    val centerY: Float get() = (top + bottom) / 2f

    fun isValid(): Boolean = right > left && bottom > top

    fun intersects(other: RectF): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    fun intersection(other: RectF): RectF? {
        val l = max(left, other.left)
        val t = max(top, other.top)
        val r = min(right, other.right)
        val b = min(bottom, other.bottom)
        return if (r > l && b > t) RectF(l, t, r, b) else null
    }

    fun intersectionArea(other: RectF): Float = intersection(other)?.area ?: 0f

    fun union(other: RectF): RectF =
        RectF(min(left, other.left), min(top, other.top), max(right, other.right), max(bottom, other.bottom))

    fun expandBy(dx: Float, dy: Float = dx): RectF = RectF(left - dx, top - dy, right + dx, bottom + dy)

    fun contains(other: RectF): Boolean =
        other.left >= left && other.right <= right && other.top >= top && other.bottom <= bottom

    fun containsPoint(x: Float, y: Float): Boolean = x in left..right && y in top..bottom

    fun clampTo(pageWidth: Float, pageHeight: Float): RectF =
        RectF(left.coerceIn(0f, pageWidth), top.coerceIn(0f, pageHeight), right.coerceIn(0f, pageWidth), bottom.coerceIn(0f, pageHeight))

    companion object {
        val Zero = RectF(0f, 0f, 0f, 0f)
    }
}

fun Iterable<RectF>.unionAll(): RectF {
    var result: RectF? = null
    for (r in this) result = result?.union(r) ?: r
    return result ?: RectF.Zero
}

fun Iterable<RectF>.unionAllOrNull(): RectF? {
    var result: RectF? = null
    for (r in this) result = result?.union(r) ?: r
    return result
}

// ---------------------------------------------------------------------------
// Source page model (produced by MuPDF text extraction and/or on-device OCR)
// ---------------------------------------------------------------------------

enum class PageKind { NATIVE, SCANNED }

/** Semantic classes produced by the bundled PP-DocLayout-S model (23 classes). */
enum class LayoutHintType {
    PARAGRAPH_TITLE, IMAGE, TEXT, NUMBER, ABSTRACT, CONTENT, FIGURE_TITLE, FORMULA, TABLE,
    TABLE_TITLE, REFERENCE, DOC_TITLE, FOOTNOTE, HEADER, ALGORITHM, FOOTER, SEAL,
    CHART_TITLE, CHART, FORMULA_NUMBER, HEADER_IMAGE, FOOTER_IMAGE, ASIDE_TEXT,
}

data class LayoutHint(
    val type: LayoutHintType,
    val bbox: RectF,
    val score: Float = 1f,
) : Serializable

data class TextStyle(
    val fontName: String = "",
    val fontSize: Float = 0f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val monospace: Boolean = false,
) : Serializable

data class SourceRun(
    val text: String,
    val bbox: RectF,
    val style: TextStyle,
) : Serializable

/**
 * A word-level box. On native pages these come from PDF text extraction; on
 * scanned pages they come from OCR. For scanned pages [isImage] marks a small
 * inline image (e.g. an inline formula bitmap) that must travel with the text.
 */
data class SourceElement(
    val text: String,
    val bbox: RectF,
    val isImage: Boolean = false,
    /**
     * Spacing decision from an OCR provider that already split words/glyphs.
     * null keeps the legacy geometry-based spacing heuristic in PageAnalyzer.
     */
    val spaceBefore: Boolean? = null,
    /** True when the provider already produced final, indivisible reflow units. */
    val preSplit: Boolean = false,
) : Serializable

data class SourceLine(
    val text: String,
    val bbox: RectF,
    val baselineY: Float = bbox.bottom,
    val fontSize: Float = bbox.height * 0.8f,
    val runs: List<SourceRun> = emptyList(),
    val elements: List<SourceElement> = emptyList(),
    val bold: Boolean = false,
    val italic: Boolean = false,
    val isVertical: Boolean = false,
    val sourceOrder: Int = 0,
) : Serializable

enum class SourceObjectKind { IMAGE, VECTOR }

enum class SourceObjectRole { FIGURE, FORMULA, TABLE }

data class SourceObject(
    val bbox: RectF,
    val kind: SourceObjectKind = SourceObjectKind.IMAGE,
    val role: SourceObjectRole = SourceObjectRole.FIGURE,
) : Serializable

data class PageContent(
    val pageIndex: Int,
    val width: Float,
    val height: Float,
    val kind: PageKind,
    val lines: List<SourceLine>,
    val objects: List<SourceObject> = emptyList(),
    val charCount: Int = lines.sumOf { it.text.length },
    val layoutHints: List<LayoutHint> = emptyList(),
) : Serializable

// ---------------------------------------------------------------------------
// Layout analysis model
// ---------------------------------------------------------------------------

enum class BlockType { HEADING, PARAGRAPH, CAPTION, LIST, FIGURE, TABLE, FORMULA, FOOTNOTE }

enum class TextAlignment { START, CENTER, END, JUSTIFY }

/** A crop token that travels through the reflow engine as an image. */
data class SourceToken(
    val text: String,
    val bbox: RectF,
    val lineTop: Float,
    val lineHeight: Float,
    val lineBottom: Float = lineTop + lineHeight,
    val pageIndex: Int = 0,
    val isWhitespace: Boolean = false,
    val isImage: Boolean = false,
    val canBreakBefore: Boolean = true,
) : Serializable

data class LayoutBlock(
    val id: String,
    val type: BlockType,
    val pageIndex: Int,
    val order: Int,
    val bbox: RectF,
    val lines: List<SourceLine> = emptyList(),
    val tokens: List<SourceToken> = emptyList(),
    val text: String = "",
    val headingLevel: Int? = null,
    val fontSize: Float = 0f,
    val firstLineIndentEm: Float = 0f,
    val hangingIndentEm: Float = 0f,
    val spaceBeforeEm: Float = 0f,
    val spaceAfterEm: Float = 0f,
    val alignment: TextAlignment = TextAlignment.START,
    val sourceObject: SourceObject? = null,
    val captionNumber: String? = null,
    val groupId: Int? = null,
    val keepWithNext: Boolean = false,
    val lastLineFillRatio: Float = 1f,
    /** Right edge reaches the current column margin within about two glyph advances. */
    val lastLineNearlyFull: Boolean = false,
) : Serializable

data class ExcludedLine(
    val lineIndex: Int,
    val reason: String,
    val text: String,
    val bbox: RectF,
) : Serializable

data class PageLayout(
    val pageIndex: Int,
    val width: Float,
    val height: Float,
    val kind: PageKind,
    val blocks: List<LayoutBlock>,
    val excludedLines: List<ExcludedLine> = emptyList(),
    val figureRegions: List<RectF> = emptyList(),
    val bodyFontSize: Float = 0f,
) : Serializable

data class KeepGroup(
    val id: Int,
    val blockIds: List<String>,
    val reason: String,
    val contiguous: Boolean,
) : Serializable

data class DocumentLayout(
    val pages: List<PageLayout>,
    val blocks: List<LayoutBlock>,
    val groups: List<KeepGroup>,
) : Serializable

// ---------------------------------------------------------------------------
// Reflow model (consumed by the UI layer)
// ---------------------------------------------------------------------------

enum class ReflowBlockType { HEADING, PARAGRAPH, CAPTION, LIST, FOOTNOTE, FIGURE, TABLE, FORMULA }

data class NativeRun(
    val text: String,
    val fontSizeEm: Float = 1f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val monospace: Boolean = false,
) : Serializable

data class OcrToken(
    val text: String,
    val crop: RectF?,
    val lineTop: Float,
    val lineHeight: Float,
    val lineBottom: Float,
    val pageIndex: Int = 0,
    val isWhitespace: Boolean = false,
    val isImage: Boolean = false,
    val canBreakBefore: Boolean = true,
) : Serializable

sealed interface ReflowContent : Serializable

data class NativeBlockContent(
    val text: String,
    val runs: List<NativeRun>,
) : ReflowContent

data class ScannedBlockContent(
    val tokens: List<OcrToken>,
    val text: String,
) : ReflowContent

data class CropBlockContent(
    val crop: RectF,
    val widthPt: Float,
    val heightPt: Float,
    val sourceKind: SourceObjectKind? = null,
) : ReflowContent

data class ReflowBlock(
    val id: String,
    val kind: ReflowBlockType,
    val content: ReflowContent,
    val pageIndex: Int,
    val sourceBbox: RectF,
    val groupId: Int? = null,
    val headingLevel: Int? = null,
    val alignment: TextAlignment = TextAlignment.START,
    val firstLineIndentEm: Float = 0f,
    val hangingIndentEm: Float = 0f,
    val spaceBeforeEm: Float = 0f,
    val spaceAfterEm: Float = 0f,
    val lastLineFillRatio: Float = 1f,
    /** Preserved from layout analysis so continuation policy need not re-guess the column width. */
    val lastLineNearlyFull: Boolean = false,
) : Serializable

data class ReflowItem(
    val id: String,
    val blocks: List<ReflowBlock>,
    val keepTogether: Boolean,
) : Serializable

data class ReflowDocument(
    val items: List<ReflowItem>,
    val blocks: List<ReflowBlock>,
    val groups: List<KeepGroup>,
    val pageCount: Int,
) : Serializable
