package com.repdf.core

/** Text/token joining for a recovered paragraph continuation; geometry was checked separately. */
object ParagraphBlockMerger {
    fun merge(previous: LayoutBlock, current: LayoutBlock, pageIndex: Int, scanned: Boolean): LayoutBlock {
        val prevText = TextUtil.normalizeLine(previous.text).trimEnd()
        val curText = TextUtil.normalizeLine(current.text).trimStart()
        val tokens = ArrayList<SourceToken>(previous.tokens.size + current.tokens.size + 1)
        tokens.addAll(previous.tokens)
        var prevForSpace = prevText
        val hyphenated = prevText.length >= 2 && prevText.endsWith("-") &&
            prevText[prevText.length - 2].isLetter() && curText.firstOrNull()?.isLowerCase() == true
        if (hyphenated) {
            prevForSpace = prevText.dropLast(1)
            val lastIndex = tokens.indexOfLast { !it.isWhitespace }
            if (lastIndex >= 0) {
                val last = tokens[lastIndex]
                if (last.text == "-") {
                    tokens.removeAt(lastIndex)
                } else if (last.text.endsWith("-")) {
                    tokens[lastIndex] = last.copy(text = last.text.dropLast(1))
                }
            }
        }
        if (scanned && !hyphenated &&
            TextUtil.needsTokenSpace(prevForSpace, curText) &&
            tokens.isNotEmpty() && !tokens.last().isWhitespace
        ) {
            val first = current.tokens.firstOrNull()
            val firstLine = current.lines.firstOrNull()
            val lineTop = first?.lineTop ?: firstLine?.bbox?.top ?: 0f
            val lineBottom = first?.lineBottom ?: firstLine?.bbox?.bottom ?: lineTop + 1f
            val lineHeight = first?.lineHeight ?: firstLine?.referenceLineHeight ?: 0f
            tokens.add(
                SourceToken(
                    text = " ",
                    bbox = RectF(firstLine?.bbox?.left ?: 0f, lineTop, (firstLine?.bbox?.left ?: 0f) + 0.3f * (lineBottom - lineTop), lineBottom),
                    lineTop = lineTop,
                    lineHeight = if (lineHeight > 0f) lineHeight else maxOf(1f, lineBottom - lineTop),
                    lineBottom = lineBottom,
                    pageIndex = pageIndex,
                    isWhitespace = true,
                    canBreakBefore = false,
                ),
            )
        }
        tokens.addAll(current.tokens)
        return previous.copy(
            bbox = previous.bbox.union(current.bbox),
            lines = previous.lines + current.lines,
            tokens = tokens,
            text = TextUtil.joinTwoLines(prevText, curText),
            hangingIndentEm = if (previous.hangingIndentEm > 0f) previous.hangingIndentEm else current.hangingIndentEm,
            lastLineFillRatio = current.lastLineFillRatio,
        )
    }
}
