package com.repdf.core

private val WHITESPACE = Regex("\\s+")
private val SPACED_LETTERS = Regex("(?<![A-Za-z])(?:[A-Za-z] ){2,}[A-Za-z](?![A-Za-z])")
private val CJK_RANGES = listOf(
    0x2E80..0x2EFF, // CJK radicals
    0x3000..0x303F, // CJK symbols and punctuation
    0x3400..0x4DBF, // extension A
    0x4E00..0x9FFF, // unified ideographs
    0xF900..0xFAFF, // compatibility ideographs
    0xFF00..0xFFEF, // full-width forms
    0x20000..0x2FFFF,
)

object TextUtil {

    fun isCjk(c: Char): Boolean = CJK_RANGES.any { c.code in it }

    fun isCjkPunctuation(c: Char): Boolean =
        c in "，。、；：！？（）《》「」『』【】〈〉…—・“”‘’" ||
            (c.code in 0x3000..0x303F)

    fun isAsciiWordChar(c: Char): Boolean = c.code < 0x2E80 && (c.isLetterOrDigit() || c == '%' || c == '.' || c == '/' || c == '+')

    /**
     * Collapse whitespace and drop spaces that OCR engines insert between
     * adjacent CJK characters (e.g. "为 了 忘 却" -> "为了忘却"). Spaces between
     * Latin words and between Latin and CJK are preserved.
     */
    fun normalizeLine(text: String): String {
        var collapsed = text.replace('\u00A0', ' ').replace(WHITESPACE, " ").trim()
        // OCR sometimes inserts a space between every letter ("F i g. 2").
        collapsed = SPACED_LETTERS.replace(collapsed) { it.value.replace(" ", "") }
        if (collapsed.isEmpty() || ' ' !in collapsed) return collapsed
        val out = StringBuilder(collapsed.length)
        var i = 0
        while (i < collapsed.length) {
            val c = collapsed[i]
            if (c == ' ') {
                val prev = out.lastOrNull()
                var j = i + 1
                while (j < collapsed.length && collapsed[j] == ' ') j++
                val next = collapsed.getOrNull(j)
                if (prev != null && next != null && isCjk(prev) && isCjk(next)) {
                    i = j
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** True if a visual line should be treated as a display-math candidate. */
    fun mathScore(text: String): Float {
        val strong = "=∑∏∫∮√∞≈≠≤≥≡∼∝∂∇×÷±^_{}αβγδεζηθικλμνξοπρστυφχψωΓΔΘΛΞΠΣΦΨΩ".toSet()
        if (text.isBlank()) return 0f
        val compact = text.replace(WHITESPACE, "")
        if (compact.isEmpty()) return 0f
        var hits = 0
        for (ch in compact) if (ch in strong) hits++
        // Parentheses and operator signs alone are weak evidence; require at
        // least one strong symbol for a high score.
        return hits.toFloat() / compact.length
    }

    private val EQUATION_NUMBER = Regex("[（(]\\s*\\d+\\s*[）)]\\s*$")

    fun looksLikeDisplayFormula(text: String, lineWidthRatio: Float, centered: Boolean): Boolean {
        val t = normalizeLine(text)
        if (t.length < 2 || t.length > 140) return false
        if (isCaptionText(t)) return false
        if (startsWithListMarker(t)) return false
        val score = mathScore(t)
        val hasStrong = score > 0f
        if (!hasStrong) return false
        val eqNumber = EQUATION_NUMBER.containsMatchIn(t)
        if (eqNumber && lineWidthRatio < 0.92f) return true
        if (score >= 0.13f && lineWidthRatio < 0.86f && (centered || t.contains("="))) return true
        return score >= 0.20f && lineWidthRatio < 0.95f
    }

    private val CAPTION = Regex(
        """^\s*(图|圖|表|Figure|Fig\.?|FIGURE|Table|Tab\.?|TABLE)\s*([0-9０-９]+(?:[\-–—.．][0-9０-９]+)*)(?=\s|[：:.、,，（(]|$)""",
        RegexOption.IGNORE_CASE,
    )

    private val CAPTION_PREFIX_ONLY = Regex(
        """^\s*(图|圖|表|Figure|Fig\.?|Table|Tab\.?)(?:\s|[：:.、]|$)""",
        RegexOption.IGNORE_CASE,
    )

    data class CaptionRef(val kind: String, val number: String)

    fun captionRef(text: String): CaptionRef? {
        val m = CAPTION.find(normalizeLine(text)) ?: return null
        val rawKind = m.groupValues[1]
        val number = m.groupValues[2].replace('．', '.').replace('０', '0')
            .replace('１', '1').replace('２', '2').replace('３', '3').replace('４', '4')
            .replace('５', '5').replace('６', '6').replace('７', '7').replace('８', '8').replace('９', '9')
        val kind = when {
            rawKind.startsWith("图") || rawKind.startsWith("圖") -> "figure"
            rawKind.startsWith("表") -> "table"
            rawKind.startsWith("Fig", ignoreCase = true) -> "figure"
            else -> "table"
        }
        return CaptionRef(kind, number)
    }

    fun isCaptionText(text: String): Boolean {
        val t = normalizeLine(text)
        if (CAPTION.containsMatchIn(t)) return true
        // (a) / （b） sub-captions; only treated as caption when they are short.
        return SUB_CAPTION.matches(t) && t.length <= 60
    }

    private val SUB_CAPTION = Regex("""^\s*[（(]\s*[a-zA-Z0-9一二三四五六七八九十]{1,3}\s*[）)]\s*\S.*$""")

    fun startsWithSubCaption(text: String): Boolean = SUB_CAPTION.matches(normalizeLine(text))

    private val LIST_MARKER = Regex(
        """^\s*(?:[•·▪◦●■□◆◇➢\-–—*]\s+|[（(]\s*(?:\d+|[a-zA-Z]|[一二三四五六七八九十]+)\s*[）)]\s*|[（(]?\d+\s*[）)、.]\s+|[（(]?\d+\s*[）)]\s*\S|\[\s*\d+\s*]\s*|[a-zA-Z][.)]\s+)""",
    )

    fun startsWithListMarker(text: String): Boolean = LIST_MARKER.containsMatchIn(normalizeLine(text))

    /** True when a paragraph should be rendered as a list item. */
    fun isListParagraph(text: String): Boolean {
        val t = normalizeLine(text)
        if (REFERENCE_START.matches(t)) return true
        if (t.length > 2 && t[0].isDigit() && (t[1] == '.' || t[1] == '、' || t[1] == ')') && t.length > 3 && t[2] == ' ') return true
        return LIST_MARKER.containsMatchIn(t)
    }

    private val REFERENCE_START = Regex("""^[\[［]\s*\d+\s*[\]］]\s*\S""")

    private val TERMINAL = charArrayOf('。', '！', '？', '!', '?', '.', '：', ':', '；', ';', '…', '"', '”', '』', '」', '）', ')')

    fun endsWithTerminal(text: String): Boolean {
        val t = normalizeLine(text)
        if (t.isEmpty()) return true
        val last = t.last()
        if (last in TERMINAL) {
            // A decimal number like "3.14" or a dotted abbreviation must not end a paragraph.
            if (last == '.') return !(t.length >= 2 && t[t.length - 2].isDigit())
            return true
        }
        return false
    }

    private const val SENTENCE_CLOSERS = "”’」』】）》〉〕）)]}\"'"

    /**
     * Strong sentence-ending punctuation used by the conservative paragraph
     * merge pass. Commas, colons and semicolons usually mean "continues";
     * closing quotes/brackets after a sentence mark are transparent.
     */
    fun endsWithStrongTerminal(text: String): Boolean {
        val t = normalizeLine(text).trimEnd()
        var end = t.length - 1
        while (end >= 0 && t[end] in SENTENCE_CLOSERS) end--
        if (end < 0) return false
        return when (t[end]) {
            '。', '！', '？', '!', '?', '…' -> true
            '.' -> !(end >= 1 && t[end - 1].isDigit())
            else -> false
        }
    }

    /**
     * Join two visual lines of the same paragraph.
     * CJK text is joined without spaces; Latin text gets a space; a trailing
     * hyphen on a Latin word is removed when the next line continues it.
     */
    fun joinTwoLines(left: String, right: String): String {
        val a = left.trimEnd()
        val b = right.trimStart()
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        if (a.endsWith("-") && a.length >= 2 && a[a.length - 2].isLetter() && b.first().isLowerCase()) {
            return a.dropLast(1) + b
        }
        val last = a.last()
        val first = b.first()
        val space = when {
            last.code >= 0x2E80 || first.code >= 0x2E80 -> false
            first in ",.;:!?%)]}" -> false
            last == '(' || last == '[' || last == '{' || last == '/' || last == '-' || last == '—' -> false
            else -> true
        }
        return if (space) "$a $b" else a + b
    }

    fun joinLines(lines: List<String>): String {
        var result = ""
        for (line in lines) {
            val t = normalizeLine(line)
            if (t.isEmpty()) continue
            result = if (result.isEmpty()) t else joinTwoLines(result, t)
        }
        return result
    }

    /** Separator needed when appending [next] to [previous] in a token stream. */
    fun needsTokenSpace(previous: String, next: String): Boolean {
        if (previous.isEmpty() || next.isEmpty()) return false
        return joinTwoLines(previous, next) == previous.trimEnd() + " " + next.trimStart()
    }

    private val PAGE_NUMBER = Regex("""^\s*[-—–]?\s*(?:\d{1,4}|[ivxlcdmIVXLCDM]{1,8}|第\s*\d+\s*页|Page\s*\d+)\s*[-—–]?\s*$""")

    fun looksLikePageNumber(text: String): Boolean = PAGE_NUMBER.matches(normalizeLine(text))

    fun normalizeForRepeat(text: String): String =
        normalizeLine(text).replace(Regex("\\d+"), "#").lowercase()

    fun isCjkOnly(text: String): Boolean {
        val t = text.trim()
        return t.isNotEmpty() && t.all { isCjk(it) }
    }

    fun charWidthEstimate(c: Char): Float = if (isCjk(c)) 1.0f else 0.55f
}
