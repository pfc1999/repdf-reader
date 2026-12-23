package com.repdf.app.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.repdf.core.RectF
import com.repdf.core.InkGeometry
import com.repdf.core.LineHeightEstimator
import com.repdf.core.LineHeightObservation
import com.repdf.core.SourceElement
import com.repdf.core.SourceLine
import com.repdf.core.TextUtil
import kotlinx.coroutines.tasks.await
import java.io.Closeable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal data class InkRun(val start: Int, val end: Int)

internal data class GlyphBox(
    val text: String,
    val start: Int,
    val end: Int,
    val spaceBefore: Boolean,
)

private data class RefinedLine(
    val elements: List<SourceElement>,
    val hanHeightsPx: List<Int>,
)

/**
 * Bundled ML Kit Chinese text recognizer.
 *
 * ML Kit's element boxes for Chinese are frequently whole phrases (and its
 * Symbol boxes are not reliable enough for clean crop boundaries). For scan
 * reflow we therefore keep only ML Kit's recognized text and line box, and
 * recover glyph columns from the rendered page pixels. CJK glyphs become
 * individual crop tokens, Latin/digit runs become words, and word gaps are
 * emitted as explicit spacing. If projection is ambiguous the original ML Kit
 * elements are returned and PageAnalyzer's geometric splitting is the fallback.
 */
class OnDeviceOcr : Closeable {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    suspend fun recognize(pageIndex: Int, bitmap: Bitmap, scale: Float): List<SourceLine> {
        val luma = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(luma, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (index in luma.indices) {
            val color = luma[index]
            val r = (color shr 16) and 0xff
            val g = (color shr 8) and 0xff
            val b = color and 0xff
            luma[index] = (r * 299 + g * 587 + b * 114) / 1000
        }

        val input = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(input).await()
        val lines = ArrayList<SourceLine>()
        val observations = ArrayList<LineHeightObservation>()
        var order = 0
        var refinedCount = 0
        var fallbackCount = 0

        for ((blockIndex, block) in result.textBlocks.withIndex()) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                if (box.width() < 2 || box.height() < 2) continue
                val bbox = RectF(
                    box.left / scale,
                    box.top / scale,
                    box.right / scale,
                    box.bottom / scale,
                )
                val text = line.text
                if (text.isBlank()) continue

                val refined = refineLine(luma, bitmap.width, bitmap.height, box, text, scale)
                if (refined != null) {
                    refinedCount++
                    lines.add(
                        SourceLine(
                            text = text,
                            bbox = bbox,
                            baselineY = bbox.bottom - bbox.height * 0.18f,
                            fontSize = max(1f, bbox.height * 0.8f),
                            runs = emptyList(),
                            elements = refined.elements,
                            bold = false,
                            italic = false,
                            sourceOrder = order++,
                        ),
                    )
                    observations.add(
                        LineHeightObservation(
                            leftPx = box.left.toFloat(), rightPx = box.right.toFloat(),
                            topPx = box.top.toFloat(), bottomPx = box.bottom.toFloat(),
                            hanHeightsPx = refined.hanHeightsPx,
                            group = blockIndex,
                        ),
                    )
                    continue
                }

                fallbackCount++
                val elements = line.elements.mapNotNull { element ->
                    val elBox = element.boundingBox ?: return@mapNotNull null
                    val elText = element.text.trim()
                    if (elText.isEmpty()) return@mapNotNull null
                    SourceElement(
                        text = elText,
                        bbox = RectF(
                            elBox.left / scale,
                            elBox.top / scale,
                            elBox.right / scale,
                            elBox.bottom / scale,
                        ),
                    )
                }.sortedBy { it.bbox.left }

                lines.add(
                    SourceLine(
                        text = text,
                        bbox = bbox,
                        baselineY = bbox.bottom - bbox.height * 0.18f,
                        fontSize = max(1f, bbox.height * 0.8f),
                        runs = emptyList(),
                        elements = elements,
                        bold = false,
                        italic = false,
                        sourceOrder = order++,
                    ),
                )
                observations.add(
                    LineHeightObservation(
                        leftPx = box.left.toFloat(), rightPx = box.right.toFloat(),
                        topPx = box.top.toFloat(), bottomPx = box.bottom.toFloat(),
                        group = blockIndex,
                    ),
                )
            }
        }
        val estimates = LineHeightEstimator.estimate(observations, bitmap.width.toFloat())
        val calibration = LineHeightEstimator.lineBoxCalibration(observations, estimates)
        for (index in lines.indices) {
            val heightPx = estimates.getOrNull(index)?.heightPx ?: continue
            if (heightPx > 0f && calibration != null && calibration > 0f) {
                // Store an em/line-box-equivalent reference so the existing
                // target font size remains calibrated; raw ink height alone
                // would enlarge every glyph by roughly 1/calibration.
                val equivalentBoxPx = heightPx / calibration
                lines[index] = lines[index].copy(referenceLineHeight = equivalentBoxPx / scale)
            }
        }
        Log.d("RepdfOcr", "page $pageIndex: pixel-split lines=$refinedCount fallback=$fallbackCount")
        return lines
    }

    private fun refineLine(
        luma: IntArray,
        bitmapWidth: Int,
        bitmapHeight: Int,
        box: Rect,
        lineText: String,
        scale: Float,
    ): RefinedLine? {
        val markedCharacters = ArrayList<Pair<Char, Boolean>>(lineText.length)
        var pendingSpace = false
        for (char in lineText) {
            if (char.isWhitespace()) {
                if (markedCharacters.isNotEmpty()) pendingSpace = true
            } else {
                markedCharacters.add(char to pendingSpace)
                pendingSpace = false
            }
        }
        val characters = markedCharacters.joinToString("") { it.first.toString() }
        if (characters.isEmpty()) return null
        val ocrSpaceBefore = BooleanArray(markedCharacters.size) { markedCharacters[it].second }

        val left = box.left.coerceIn(0, bitmapWidth - 1)
        val right = box.right.coerceIn(left + 1, bitmapWidth)
        val top = box.top.coerceIn(0, bitmapHeight - 1)
        val bottom = box.bottom.coerceIn(top + 1, bitmapHeight)
        val threshold = otsuThreshold(luma, bitmapWidth, left, top, right, bottom)
        if (threshold < 0) return null
        val horizontalRules = InkGeometry.horizontalRuleRows(
            luma, bitmapWidth, left, top, right, bottom, threshold,
        )

        val columnInk = InkGeometry.columnInkCounts(
            luma, bitmapWidth, left, top, right, bottom, threshold,
        )

        val runs = ArrayList<InkRun>()
        var runStart = -1
        for (offset in columnInk.indices) {
            val inked = columnInk[offset] > 0
            if (inked && runStart < 0) runStart = offset
            if (!inked && runStart >= 0) {
                if (offset - runStart >= 2) runs.add(InkRun(left + runStart, left + offset))
                runStart = -1
            }
        }
        if (runStart >= 0 && columnInk.size - runStart >= 2) {
            runs.add(InkRun(left + runStart, left + columnInk.size))
        }
        if (runs.isEmpty()) return null

        // Align recognized characters with physical glyph runs. A one-to-one
        // zip is not enough: two touching Latin capitals (e.g. "MV" in a bold
        // heading) merge into one ink run, while a Chinese glyph such as 扑 can
        // split into two column runs (扌 + 卜). Naive counting shifts every
        // following crop boundary. A small width-aware DP allows one run to
        // span several OCR characters and one character to span several runs.
        val aligned = runs.size == characters.length
        val glyphs = alignGlyphs(characters, ocrSpaceBefore, runs) ?: return null

        val wordGapThreshold = max(2f, box.height() * 0.24f)
        val units = ArrayList<OcrUnit>()
        var cursor = 0
        while (cursor < glyphs.size) {
            val glyph = glyphs[cursor]
            if (glyph.text.all { isStandalone(it) }) {
                units.add(OcrUnit(glyph.text, glyph.start, glyph.end, cjk = true, spaceHint = glyph.spaceBefore))
                cursor++
                continue
            }

            val text = StringBuilder(glyph.text)
            var start = glyph.start
            var end = glyph.end
            var next = cursor + 1
            while (next < glyphs.size) {
                val candidate = glyphs[next]
                val candidateText = candidate.text
                if (candidateText.all { isStandalone(it) }) break
                val first = candidateText.first()
                if (isOpeningPunctuation(first)) break
                if (isClosingPunctuation(first)) {
                    // Punctuation belongs to the preceding word: "Transformer,".
                    text.append(candidateText)
                    end = candidate.end
                    next++
                    continue
                }
                // ML Kit's recognized line text has reliable spaces between
                // ordinary Latin words. Respect those first; glyph gaps alone
                // are too small/variable inside an italic word (e.g. "hybrid").
                if (aligned && candidate.spaceBefore) break
                val previous = text.last()
                if (isClosingPunctuation(previous)) {
                    val decimalPart = previous == '.' && text.length >= 2 &&
                        text[text.length - 2].isDigit() && first.isDigit()
                    if (!decimalPart) break
                }
                val gap = candidate.start - end
                if (gap > wordGapThreshold) break
                text.append(candidateText)
                end = candidate.end
                next++
            }
            units.add(
                OcrUnit(
                    text.toString(), start, end, cjk = false,
                    spaceHint = glyph.spaceBefore,
                ),
            )
            cursor = next
        }
        if (units.isEmpty()) return null

        // Decide real word gaps from geometry. CJK glyphs already carry their
        // cell bearings; never inject spaces between two CJK units. A space
        // before a punctuation-only unit is likewise unwanted.
        val spaces = BooleanArray(units.size)
        val geometricGapThreshold = if (aligned) box.height() * 0.55f else wordGapThreshold
        for (index in 1 until units.size) {
            val previous = units[index - 1]
            val current = units[index]
            val gap = current.start - previous.end
            if (current.cjk || !current.text.any { it.isLetterOrDigit() }) continue
            val previousChar = previous.text.lastOrNull() ?: continue
            if (previous.cjk) {
                if (TextUtil.isCjkPunctuation(previousChar) || isOpeningPunctuation(previousChar)) continue
            } else {
                // Nothing to exclude: Latin/digit words and punctuation-only
                // tokens can all be followed by a real word space.
            }
            val decimalTail = previousChar == '.' && previous.text.length >= 2 &&
                previous.text[previous.text.length - 2].isDigit() && current.text.first().isDigit()
            val ocrSpace = aligned && current.spaceHint
            val afterClosingPunctuation = isClosingPunctuation(previousChar) && !decimalTail
            val largeGeometricGap = gap > geometricGapThreshold
            if (ocrSpace || afterClosingPunctuation || largeGeometricGap) {
                spaces[index] = true
            }
        }

        val result = ArrayList<SourceElement>(units.size)
        val hanHeightsPx = ArrayList<Int>()
        val lineHeightPx = bottom - top
        val maxVerticalExtension = InkGeometry.maxVerticalExtension(lineHeightPx)
        val verticalGapTolerance = InkGeometry.verticalGapTolerance(lineHeightPx)
        for (index in units.indices) {
            val unit = units[index]
            var boxLeft = unit.start.toFloat()
            var boxRight = unit.end.toFloat()
            if (unit.cjk) {
                // Give each glyph half of the gap to its neighbour so the
                // reflowed characters keep normal side bearings instead of
                // being glued together. If a synthetic word space already
                // separates two units, keep the CJK crop tight on that side.
                if (index > 0 && !spaces[index]) {
                    boxLeft = (units[index - 1].end + unit.start) / 2f
                }
                if (index < units.lastIndex && !spaces[index + 1]) {
                    boxRight = (unit.end + units[index + 1].start) / 2f
                }
            }
            val widthPx = boxRight - boxLeft
            if (widthPx < 0.5f) return null
            // ML Kit's line box can stop at the descender. Superscripts,
            // subscripts and decorative underline strokes may sit outside it;
            // grow only this token's crop, and only through ink adjacent to its
            // own columns. Crop top/bottom relative to lineTop still drives the
            // baseline offset in the flow renderer.
            val vertical = InkGeometry.extendVerticalBounds(
                luma = luma,
                bitmapWidth = bitmapWidth,
                bitmapHeight = bitmapHeight,
                threshold = threshold,
                left = unit.start,
                right = unit.end,
                lineTop = top,
                lineBottom = bottom,
                maxExtension = maxVerticalExtension,
                gapTolerance = verticalGapTolerance,
            )
            if (unit.text.length == 1 && LineHeightEstimator.isHanHeightCandidate(unit.text[0])) {
                val height = InkGeometry.glyphInkHeight(
                    luma = luma,
                    bitmapWidth = bitmapWidth,
                    threshold = threshold,
                    left = unit.start,
                    right = unit.end,
                    top = top,
                    bottom = bottom,
                    horizontalRuleRows = horizontalRules,
                )
                if (height != null) hanHeightsPx.add(height)
            }
            result.add(
                SourceElement(
                    text = unit.text,
                    bbox = RectF(boxLeft / scale, vertical.top / scale, boxRight / scale, vertical.bottom / scale),
                    spaceBefore = spaces[index],
                    preSplit = true,
                ),
            )
        }
        return RefinedLine(result, hanHeightsPx)
    }

    private fun isStandalone(c: Char): Boolean = TextUtil.isCjk(c) || TextUtil.isCjkPunctuation(c)

    private fun isOpeningPunctuation(c: Char): Boolean =
        c in "([{（【《「『〈〔〔｛"

    private fun isClosingPunctuation(c: Char): Boolean =
        c in ",.;:!?)]}，。；：！？）】》」』〉〕｝"

    private fun otsuThreshold(
        luma: IntArray,
        width: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ): Int {
        val histogram = IntArray(256)
        var total = 0
        for (y in top until bottom) {
            val row = y * width
            for (x in left until right) {
                histogram[luma[row + x]]++
                total++
            }
        }
        if (total == 0) return -1
        var totalSum = 0.0
        for (level in 0..255) totalSum += level.toDouble() * histogram[level]
        var backgroundWeight = 0
        var backgroundSum = 0.0
        var bestVariance = -1.0
        var bestThreshold = -1
        for (level in 0..255) {
            backgroundWeight += histogram[level]
            if (backgroundWeight == 0) continue
            val foregroundWeight = total - backgroundWeight
            if (foregroundWeight == 0) break
            backgroundSum += level.toDouble() * histogram[level]
            val backgroundMean = backgroundSum / backgroundWeight
            val foregroundMean = (totalSum - backgroundSum) / foregroundWeight
            val delta = backgroundMean - foregroundMean
            val between = backgroundWeight.toDouble() * foregroundWeight * delta * delta
            if (between > bestVariance) {
                bestVariance = between
                bestThreshold = level
            }
        }
        return if (bestVariance > 0.0 && bestThreshold < 252) bestThreshold else -1
    }

    override fun close() {
        try {
            recognizer.close()
        } catch (_: Exception) {
        }
    }
}

private data class OcrUnit(
    val text: String,
    val start: Int,
    val end: Int,
    val cjk: Boolean,
    val spaceHint: Boolean,
)

/**
 * Minimum-cost monotonic alignment of OCR characters to horizontal ink runs.
 * Besides 1:1 matches it may join adjacent runs for one character or assign
 * several characters to one touching run. Real scans need both: for example
 * bold "MV" can touch into one column run, while 扑 splits into 扌 and 卜.
 * A small per-extra penalty keeps ordinary text on the 1:1 path.
 */
internal fun alignGlyphs(
    characters: String,
    ocrSpaceBefore: BooleanArray,
    runs: List<InkRun>,
): List<GlyphBox>? {
    val charCount = characters.length
    val runCount = runs.size
    if (charCount == 0 || runCount == 0) return null
    val weights = DoubleArray(charCount) { widthWeight(characters[it]).toDouble() }
    val totalWeight = weights.sum().coerceAtLeast(0.01)
    val unitScale = (runs.last().end - runs.first().start).toDouble() / totalWeight

    val dp = Array(charCount + 1) { DoubleArray(runCount + 1) { Double.POSITIVE_INFINITY } }
    val previousChar = Array(charCount + 1) { IntArray(runCount + 1) { -1 } }
    val previousRun = Array(charCount + 1) { IntArray(runCount + 1) { -1 } }
    dp[0][0] = 0.0
    val maxMerged = 4
    val extraPenalty = 0.08

    fun relax(fromChar: Int, fromRun: Int, toChar: Int, toRun: Int, cost: Double) {
        val candidate = dp[fromChar][fromRun] + cost
        if (candidate < dp[toChar][toRun] - 1e-9) {
            dp[toChar][toRun] = candidate
            previousChar[toChar][toRun] = fromChar
            previousRun[toChar][toRun] = fromRun
        }
    }

    for (ci in 0..charCount) {
        for (ri in 0..runCount) {
            if (dp[ci][ri].isInfinite()) continue
            if (ci < charCount && ri < runCount) {
                val actual = (runs[ri].end - runs[ri].start).toDouble()
                val expected = weights[ci] * unitScale
                relax(ci, ri, ci + 1, ri + 1, abs(actual - expected) / unitScale)
            }
            if (ci < charCount) {
                val expected = weights[ci] * unitScale
                val limit = min(maxMerged, runCount - ri)
                for (used in 2..limit) {
                    val actual = (runs[ri + used - 1].end - runs[ri].start).toDouble()
                    val cost = abs(actual - expected) / unitScale + extraPenalty * (used - 1)
                    relax(ci, ri, ci + 1, ri + used, cost)
                }
            }
            if (ri < runCount) {
                val actual = (runs[ri].end - runs[ri].start).toDouble()
                val limit = min(maxMerged, charCount - ci)
                var weightSum = 0.0
                for (used in 1..limit) {
                    weightSum += weights[ci + used - 1]
                    if (used == 1) continue
                    val expected = weightSum * unitScale
                    val cost = abs(actual - expected) / unitScale + extraPenalty * (used - 1)
                    relax(ci, ri, ci + used, ri + 1, cost)
                }
            }
        }
    }
    if (dp[charCount][runCount].isInfinite()) return null

    val groups = ArrayList<GlyphBox>(charCount)
    var ci = charCount
    var ri = runCount
    while (ci > 0 && ri > 0) {
        val pi = previousChar[ci][ri]
        val pj = previousRun[ci][ri]
        if (pi < 0 || pj < 0) return null
        groups.add(
            GlyphBox(
                text = characters.substring(pi, ci),
                start = runs[pj].start,
                end = runs[ri - 1].end,
                spaceBefore = ocrSpaceBefore[pi],
            ),
        )
        ci = pi
        ri = pj
    }
    if (ci != 0 || ri != 0) return null
    groups.reverse()
    return groups
}

private fun widthWeight(c: Char): Float = when {
    c.isDigit() -> 0.50f
    c.isUpperCase() -> 0.58f
    c.isLowerCase() -> 0.48f
    TextUtil.isCjkPunctuation(c) || c in ",.;:!?)]}'-–—…·•/\\\"" -> 0.36f
    TextUtil.isCjk(c) -> 1.0f
    else -> 0.48f
}
