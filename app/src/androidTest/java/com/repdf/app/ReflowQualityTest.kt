package com.repdf.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.repdf.app.analysis.ReaderSession
import com.repdf.app.render.CropLoader
import com.repdf.core.BlockType
import com.repdf.core.FlowToken
import com.repdf.core.ReflowBlockType
import com.repdf.core.ScannedBlockContent
import com.repdf.core.TextAlignment
import com.repdf.core.TokenFlowEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Regression guard for the structured-document sample. The sample is visually
 * image-only, so real OCR tokens and real crop bitmaps are used to check the
 * properties that were visibly broken on an API 35 emulator: whole-line
 * tokens painting off-screen, mixed English word spaces and fluctuating body
 * glyph sizes.
 */
@RunWith(AndroidJUnit4::class)
class ReflowQualityTest {

    @Test
    fun tablesSampleUsesPerGlyphWrappingAndStableTypography() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val target = File(context.cacheDir, "quality_tables_formulas.pdf")
        if (!target.exists() || target.length() == 0L) {
            context.assets.open("samples/tables_formulas.pdf").use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val session = ReaderSession(context)
        try {
            val result = session.analyze(target.absolutePath) { _, _, _ -> }
            val source = session.currentPageSource!!
            val loader = CropLoader(source, result.pageMetas)

            // The title was detected as two tightly stacked OCR lines; it must
            // reflow as one centered heading instead of showing a gap between
            // "电力电" and "子变压器".
            val title = result.layout.blocks.first {
                it.type == BlockType.HEADING && it.pageIndex == 0 && it.text.contains("面向")
            }
            assertEquals(2, title.lines.size)
            assertEquals(TextAlignment.CENTER, title.alignment)

            val density = context.resources.displayMetrics.density
            val bodyGlyphPx = 18f * density
            val lineHeightPx = bodyGlyphPx * 1.65f
            val maxWidthPx = context.resources.displayMetrics.widthPixels - 2 * 20f * density
            var totalOverflowTokens = 0
            var checkedBlocks = 0
            var checkedTokens = 0
            var captionsWithEnglishWords = 0

            for (block in result.document.blocks) {
                val content = block.content as? ScannedBlockContent ?: continue
                val nonSpaceTokens = content.tokens.filterNot { it.isWhitespace }
                val sourceLines = result.layout.blocks.firstOrNull { it.id == block.id }?.lines.orEmpty()
                assertTrue("non-empty OCR block", nonSpaceTokens.isNotEmpty())
                checkedBlocks++
                checkedTokens += nonSpaceTokens.size

                // Each source line keeps its measured ink-height reference;
                // all tokens on one line share it, while different lines no
                // longer collapse to one paragraph-wide OCR-box median.
                val refsByLine = nonSpaceTokens.groupBy { it.lineTop }
                for ((lineTop, tokens) in refsByLine) {
                    assertEquals(
                        "one reference per source line ${block.id}@$lineTop",
                        1,
                        tokens.map { it.lineHeight }.distinct().size,
                    )
                }
                val lineRefs = refsByLine.values.map { it.first().lineHeight }
                assertTrue("all references positive in ${block.id}", lineRefs.all { it > 0f })
                assertTrue(
                    "measured line references stay in one typographic band in ${block.id}",
                    lineRefs.max() / lineRefs.min() < 1.6f,
                )
                for (token in nonSpaceTokens) {
                    val sourceLine = sourceLines.firstOrNull { it.bbox.top == token.lineTop }
                    if (sourceLine != null && sourceLine.referenceLineHeight > 0f) {
                        assertEquals(
                            "source-line measurement reaches token in ${block.id}",
                            sourceLine.referenceLineHeight,
                            token.lineHeight,
                            0.001f,
                        )
                    }
                }

                val glyphPx = when (block.kind) {
                    ReflowBlockType.HEADING -> bodyGlyphPx * 1.30f
                    ReflowBlockType.CAPTION -> bodyGlyphPx * 0.86f
                    else -> bodyGlyphPx
                }
                val referenceLineHeightPx = glyphPx * 1.65f
                val crops = loader.loadTokenCrops(content.tokens, removePaper = true, invert = false)
                val flow = ArrayList<FlowToken>(content.tokens.size)
                for ((index, token) in content.tokens.withIndex()) {
                    if (token.isWhitespace) {
                        flow.add(FlowToken(" ", glyphPx * 0.30f, isSpace = true, canBreakBefore = false))
                        continue
                    }
                    val crop = crops[index] ?: error("missing crop for token $index in ${block.id}")
                    val factor = glyphPx / max(1f, token.lineHeight)
                    val naturalWidth = max(1f, crop.image.width * factor / crop.renderScale)
                    val naturalHeight = crop.image.height * factor / crop.renderScale
                    val fit = if (naturalWidth > maxWidthPx) maxWidthPx / naturalWidth else 1f
                    val topOffsetPx = ((token.crop?.top ?: token.lineTop) - token.lineTop) * factor * fit
                    flow.add(
                        FlowToken(
                            text = token.text,
                            widthPx = naturalWidth * fit,
                            heightPx = naturalHeight * fit,
                            topOffsetPx = topOffsetPx,
                            canBreakBefore = token.canBreakBefore,
                        ),
                    )
                }
                val layout = TokenFlowEngine.layout(
                    tokens = flow,
                    maxWidthPx = maxWidthPx,
                    lineHeightPx = referenceLineHeightPx,
                    firstLineIndentPx = glyphPx * block.firstLineIndentEm,
                    restLineIndentPx = glyphPx * block.hangingIndentEm,
                    alignment = block.alignment,
                )
                assertTrue("block ${block.id} produced lines", layout.lines.isNotEmpty())
                val overflow = layout.placed.count { it.x + flow[it.index].widthPx > maxWidthPx + 0.5f }
                totalOverflowTokens += overflow

                if (block.kind == ReflowBlockType.CAPTION && block.pageIndex == 1 &&
                    content.text.startsWith("Fig.")
                ) {
                    captionsWithEnglishWords++
                    val words = ArrayList<String>()
                    val current = StringBuilder()
                    for (token in flow) {
                        if (token.isSpace) {
                            if (current.isNotEmpty()) {
                                words.add(current.toString())
                                current.clear()
                            }
                        } else {
                            current.append(token.text)
                        }
                    }
                    if (current.isNotEmpty()) words.add(current.toString())
                    assertEquals(
                        listOf("Fig.", "1", "AC", "and", "DC", "hybrid", "distribution", "system", "in", "Tongli", "Suzhou"),
                        words,
                    )
                }
            }

            assertEquals("Fig. 1 caption checked for word spacing", 1, captionsWithEnglishWords)
            assertEquals("no token may paint outside the reading column", 0, totalOverflowTokens)
            println(
                "QUALITY tables: blocks=$checkedBlocks tokens=$checkedTokens " +
                    "overflow=$totalOverflowTokens titleLines=${title.lines.size}",
            )
        } finally {
            session.close()
        }
    }
}
