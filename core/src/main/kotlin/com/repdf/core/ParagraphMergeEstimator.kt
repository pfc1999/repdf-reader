package com.repdf.core

import kotlin.math.abs
import kotlin.math.max

/**
 * All geometry has already been reduced to column-relative measurements.
 * Typography evidence can only recover a *split* normal paragraph; hard
 * semantic, style, indentation and spacing barriers still keep blocks apart.
 */
data class ParagraphMergeEvidence(
    val previousIsParagraph: Boolean = true,
    val currentIsParagraph: Boolean = true,
    val previousAlignment: TextAlignment = TextAlignment.START,
    val currentAlignment: TextAlignment = TextAlignment.START,
    val previousFontSize: Float,
    val currentFontSize: Float,
    val previousText: String,
    val currentText: String,
    val currentFirstLineIndentEm: Float = 0f,
    val previousLastLineWidth: Float,
    val columnFullWidth: Float,
    val currentFirstLineLeft: Float,
    val columnLeft: Float,
    val boundaryBaselinePitch: Float,
    val typicalBaselinePitch: Float,
    val sameTextColumn: Boolean = true,
)

object ParagraphMergeEstimator {
    const val FULL_LINE_RATIO = 0.86f
    const val MAX_INDENT_EM = 0.55f

    fun shouldMerge(evidence: ParagraphMergeEvidence): Boolean {
        if (!evidence.previousIsParagraph || !evidence.currentIsParagraph) return false
        if (evidence.previousAlignment != TextAlignment.START ||
            evidence.currentAlignment != TextAlignment.START
        ) return false
        val prevFont = evidence.previousFontSize
        val curFont = evidence.currentFontSize
        if (prevFont <= 0f || curFont <= 0f) return false
        if (abs(prevFont - curFont) > 0.18f * max(prevFont, curFont)) return false
        val prevText = TextUtil.normalizeLine(evidence.previousText)
        val curText = TextUtil.normalizeLine(evidence.currentText)
        if (prevText.isEmpty() || curText.isEmpty()) return false
        if (TextUtil.endsWithStrongTerminal(prevText)) return false
        if (TextUtil.isListParagraph(curText)) return false
        if (evidence.currentFirstLineIndentEm > 0.35f) return false
        if (evidence.columnFullWidth <= 0f) return false
        if (evidence.previousLastLineWidth / evidence.columnFullWidth < FULL_LINE_RATIO) return false
        val indent = (evidence.currentFirstLineLeft - evidence.columnLeft).coerceAtLeast(0f)
        if (indent > max(1.5f, MAX_INDENT_EM * max(1f, curFont))) return false
        if (evidence.boundaryBaselinePitch <= 0f) return false
        if (evidence.typicalBaselinePitch <= 0f) return false
        if (evidence.boundaryBaselinePitch > evidence.typicalBaselinePitch * 1.25f + 1f) return false
        if (!evidence.sameTextColumn) return false
        return true
    }
}
