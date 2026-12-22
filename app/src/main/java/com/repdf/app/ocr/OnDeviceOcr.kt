package com.repdf.app.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.repdf.core.RectF
import com.repdf.core.SourceElement
import com.repdf.core.SourceLine
import com.repdf.core.TextUtil
import kotlinx.coroutines.tasks.await
import java.io.Closeable
import kotlin.math.max
import kotlin.math.min

private data class InkRun(val start: Int, val end: Int)

private data class GlyphBox(
    val text: String,
    val start: Int,
    val end: Int,
    val spaceBefore: Boolean,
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
        var order = 0
        var refinedCount = 0
        var fallbackCount = 0

        for (block in result.textBlocks) {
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
                            elements = refined,
                            bold = false,
                            italic = false,
                            sourceOrder = order++,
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
    ): List<SourceElement>? {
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

        val columnInk = IntArray(right - left)
        for (y in top until bottom) {
            val row = y * bitmapWidth
            for (x in left until right) {
                if (luma[row + x] <= threshold) columnInk[x - left]++
            }
        }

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

        // Align recognized characters with physical glyph runs. Clean lines
        // have a 1:1 correspondence. For a missing/extra OCR character we
        // still keep the physical runs as indivisible visual units: merge the
        // closest runs when there are too many, or attach remaining characters
        // to the last run when OCR returned more characters than ink groups.
        val aligned = runs.size == characters.length
        val glyphs: List<GlyphBox> = when {
            runs.size == characters.length -> characters.mapIndexed { index, char ->
                GlyphBox(char.toString(), runs[index].start, runs[index].end, ocrSpaceBefore[index])
            }

            runs.size > characters.length -> {
                val merged = runs.map { InkRun(it.start, it.end) }.toMutableList()
                while (merged.size > characters.length) {
                    var bestIndex = 0
                    var bestGap = Int.MAX_VALUE
                    for (index in 0 until merged.size - 1) {
                        val gap = merged[index + 1].start - merged[index].end
                        if (gap < bestGap) {
                            bestGap = gap
                            bestIndex = index
                        }
                    }
                    merged[bestIndex] = InkRun(merged[bestIndex].start, merged[bestIndex + 1].end)
                    merged.removeAt(bestIndex + 1)
                }
                characters.mapIndexed { index, char ->
                    GlyphBox(char.toString(), merged[index].start, merged[index].end, ocrSpaceBefore[index])
                }
            }

            else -> runs.mapIndexed { index, run ->
                val text = if (index == runs.lastIndex) {
                    characters.substring(index)
                } else {
                    characters[index].toString()
                }
                GlyphBox(text, run.start, run.end, ocrSpaceBefore[index])
            }
        }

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
            result.add(
                SourceElement(
                    text = unit.text,
                    bbox = RectF(boxLeft / scale, top / scale, boxRight / scale, bottom / scale),
                    spaceBefore = spaces[index],
                    preSplit = true,
                ),
            )
        }
        return result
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
