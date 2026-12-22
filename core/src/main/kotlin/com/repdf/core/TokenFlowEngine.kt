package com.repdf.core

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

        class WorkingLine {
            val indices = ArrayList<Int>()
            val xs = ArrayList<Float>()
            var indent = 0f
            var hasNonSpace = false
            var lastNonSpaceEnd = 0f
            var lastNonSpaceToken: FlowToken? = null
        }

        val lines = ArrayList<WorkingLine>()
        var current = WorkingLine().also { it.indent = firstLineIndentPx; lines.add(it) }
        var x = firstLineIndentPx

        fun startNewLine() {
            current = WorkingLine().also { it.indent = restLineIndentPx; lines.add(it) }
            x = restLineIndentPx
        }

        for (i in tokens.indices) {
            val token = tokens[i]
            if (token.isSpace) {
                if (!current.hasNonSpace) continue
                current.indices.add(i)
                current.xs.add(x)
                x += token.widthPx
                continue
            }

            val prev = current.lastNonSpaceToken
            val breakRulesAllow = token.canBreakBefore &&
                (token.text.isEmpty() || token.text.first() !in noBreakBefore) &&
                (prev == null || prev.text.isEmpty() || prev.text.last() !in noBreakAfter)
            val wouldOverflow = x + token.widthPx > maxWidthPx + 0.01f

            if (current.hasNonSpace && wouldOverflow && breakRulesAllow) {
                startNewLine()
            }

            current.indices.add(i)
            current.xs.add(x)
            current.hasNonSpace = true
            x += token.widthPx
            current.lastNonSpaceEnd = x
            current.lastNonSpaceToken = token
        }

        val validLines = lines.filter { it.hasNonSpace }
        if (validLines.isEmpty()) return FlowLayoutResult(emptyList(), emptyList(), 0f)

        val placed = ArrayList<PlacedToken>()
        val outLines = ArrayList<FlowLine>()
        for ((lineIndex, line) in validLines.withIndex()) {
            val contentWidth = line.lastNonSpaceEnd - line.indent
            val shift = when (alignment) {
                TextAlignment.CENTER -> (maxWidthPx - contentWidth) / 2f - line.indent
                TextAlignment.END -> maxWidthPx - contentWidth - line.indent
                else -> 0f
            }
            var minX = Float.POSITIVE_INFINITY
            var maxX = Float.NEGATIVE_INFINITY
            for (k in line.indices.indices) {
                val tokenIndex = line.indices[k]
                val token = tokens[tokenIndex]
                if (token.isSpace) continue
                val px = line.xs[k] + shift
                placed.add(PlacedToken(tokenIndex, px, lineIndex * lineHeightPx + token.topOffsetPx))
                if (px < minX) minX = px
                if (px + token.widthPx > maxX) maxX = px + token.widthPx
            }
            if (minX == Float.POSITIVE_INFINITY) continue
            outLines.add(
                FlowLine(
                    tokenIndices = line.indices.filter { !tokens[it].isSpace },
                    startX = minX,
                    endX = maxX,
                    heightPx = lineHeightPx,
                ),
            )
        }
        return FlowLayoutResult(outLines, placed, validLines.size * lineHeightPx)
    }
}
