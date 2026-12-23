package com.repdf.core

import kotlin.math.max

/**
 * Pre-measured token as seen by the flow engine. Widths are in target pixels;
 * the Android layer derives them from crop aspect ratios and the target glyph
 * height before calling [TokenFlowEngine.layout].
 */
data class FlowToken(
    val text: String,
    val widthPx: Float,
    val heightPx: Float = 0f,
    val topOffsetPx: Float = 0f,
    val isSpace: Boolean = false,
    val canBreakBefore: Boolean = true,
)

data class PlacedToken(
    val index: Int,
    val x: Float,
    val y: Float,
)

data class FlowLine(
    val tokenIndices: List<Int>,
    val startX: Float,
    val endX: Float,
    val heightPx: Float,
)

data class FlowLayoutResult(
    val lines: List<FlowLine>,
    val placed: List<PlacedToken>,
    val heightPx: Float,
)

/**
 * Greedy line breaker for OCR word/character crops. Line width, wrap points and
 * indentation are the only things it decides; the caller supplies target sizes.
 */
object TokenFlowEngine {

    private val noBreakBefore = setOf(
        '，', '。', '、', '；', '：', '！', '？', '）', '》', '」', '』', '】', '”', '’', '…', '—',
        ',', '.', ';', ':', '!', '?', ')', ']', '}', '%',
    )
    private val noBreakAfter = setOf('（', '《', '「', '『', '【', '“', '‘', '(', '[', '{')

    fun layout(
        tokens: List<FlowToken>,
        maxWidthPx: Float,
        lineHeightPx: Float,
        firstLineIndentPx: Float = 0f,
        restLineIndentPx: Float = 0f,
        alignment: TextAlignment = TextAlignment.START,
    ): FlowLayoutResult {
        if (tokens.isEmpty() || maxWidthPx <= 0f) return FlowLayoutResult(emptyList(), emptyList(), 0f)

        // Spaces belong to the gap before the following token. They are kept
        // inside a line, but disappear at a wrap point (never indenting a new
        // line or contributing to its measured width).
        val tokenIndices = ArrayList<Int>()
        val leadingSpaces = ArrayList<Float>()
        var pendingSpace = 0f
        for ((index, token) in tokens.withIndex()) {
            if (token.isSpace) {
                pendingSpace += token.widthPx
            } else {
                tokenIndices.add(index)
                leadingSpaces.add(pendingSpace)
                pendingSpace = 0f
            }
        }
        val count = tokenIndices.size
        if (count == 0) return FlowLayoutResult(emptyList(), emptyList(), 0f)

        fun canBreakBefore(position: Int): Boolean {
            if (position <= 0) return true
            val current = tokens[tokenIndices[position]]
            val previous = tokens[tokenIndices[position - 1]]
            if (!current.canBreakBefore) return false
            if (current.text.isNotEmpty() && current.text.first() in noBreakBefore) return false
            if (previous.text.isNotEmpty() && previous.text.last() in noBreakAfter) return false
            return true
        }

        val placed = ArrayList<PlacedToken>()
        val outLines = ArrayList<FlowLine>()
        val epsilon = 0.01f
        var start = 0
        var lineIndex = 0
        // Origin of the next line's normal (zero-offset) token top. Raised
        // tokens may consume extra space above it and lowered tokens/underlines
        // may consume extra space below it.
        var lineOrigin = 0f

        while (start < count) {
            var indent = (if (lineIndex == 0) firstLineIndentPx else restLineIndentPx).coerceAtLeast(0f)
            val firstWidth = tokens[tokenIndices[start]].widthPx
            // Never let indentation alone make a token overflow. This matters
            // for wide Latin/equation crops and for large user font sizes.
            if (indent + firstWidth > maxWidthPx + epsilon) {
                indent = (maxWidthPx - firstWidth).coerceAtLeast(0f)
            }

            var x = indent
            var farthestFitting = -1
            var farthestLegalBreak = -1
            var position = start
            while (position < count) {
                val gap = if (position == start) 0f else leadingSpaces[position]
                val nextX = x + gap + tokens[tokenIndices[position]].widthPx
                if (nextX > maxWidthPx + epsilon) break
                x = nextX
                farthestFitting = position
                // A line may end here only when starting the next non-space
                // token on a fresh line is allowed by the kinsoku rules.
                if (position == count - 1 || canBreakBefore(position + 1)) {
                    farthestLegalBreak = position
                }
                position++
            }

            // Prefer the longest legal line. If punctuation or an unbreakable
            // run makes that impossible, push the preceding token(s) to the
            // next line instead of letting them paint outside the viewport.
            var end = farthestLegalBreak
            if (end < start) end = farthestFitting
            // A single token wider than the complete line is still kept
            // intact here; the renderer caps its draw width to the viewport.
            if (end < start) end = start

            var measuredEnd = indent
            for (position in start..end) {
                if (position > start) measuredEnd += leadingSpaces[position]
                measuredEnd += tokens[tokenIndices[position]].widthPx
            }
            val contentWidth = (measuredEnd - indent).coerceAtLeast(0f)
            val firstX = when (alignment) {
                TextAlignment.CENTER -> ((maxWidthPx - contentWidth) / 2f).coerceAtLeast(0f)
                TextAlignment.END -> (maxWidthPx - contentWidth).coerceAtLeast(0f)
                else -> indent
            }
            var extraTop = 0f
            var extraBottom = 0f
            for (position in start..end) {
                val token = tokens[tokenIndices[position]]
                extraTop = max(extraTop, -token.topOffsetPx)
                extraBottom = max(extraBottom, token.topOffsetPx + token.heightPx - lineHeightPx)
            }
            extraTop = extraTop.coerceAtLeast(0f)
            extraBottom = extraBottom.coerceAtLeast(0f)
            val origin = lineOrigin + extraTop

            var cursor = firstX
            val lineTokenIndices = ArrayList<Int>(end - start + 1)
            for (position in start..end) {
                if (position > start) cursor += leadingSpaces[position]
                val tokenIndex = tokenIndices[position]
                val token = tokens[tokenIndex]
                placed.add(PlacedToken(tokenIndex, cursor, origin + token.topOffsetPx))
                lineTokenIndices.add(tokenIndex)
                cursor += token.widthPx
            }
            outLines.add(
                FlowLine(
                    tokenIndices = lineTokenIndices,
                    startX = firstX,
                    endX = cursor,
                    heightPx = lineHeightPx + extraTop + extraBottom,
                ),
            )
            lineOrigin = origin + lineHeightPx + extraBottom
            lineIndex++
            start = end + 1
        }
        return FlowLayoutResult(outLines, placed, lineOrigin)
    }
}
