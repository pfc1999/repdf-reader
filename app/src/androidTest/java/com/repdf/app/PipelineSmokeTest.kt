package com.repdf.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.repdf.app.analysis.ReaderSession
import com.repdf.core.BlockType
import com.repdf.core.PageKind
import com.repdf.core.ScannedBlockContent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Device-side smoke tests: run the real MuPDF JNI extraction/rendering and the
 * bundled ML Kit Chinese OCR against the two sample PDFs.
 *
 * Run with: ./gradlew :app:connectedDebugAndroidTest
 */
@RunWith(AndroidJUnit4::class)
class PipelineSmokeTest {

    private fun copySample(context: Context, assetName: String): String {
        val target = File(context.cacheDir, "instrumented_" + assetName.replace('/', '_'))
        if (!target.exists() || target.length() == 0L) {
            context.assets.open(assetName).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return target.absolutePath
    }

    @Test
    fun lowQualityScanPipeline() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val session = ReaderSession(context)
        try {
            var lastDone = 0
            val result = session.analyze(copySample(context, "samples/low_quality_scan.pdf")) { done, _, _ ->
                lastDone = done
            }
            println(
                "SMOKE lowQuality: pages=${result.pageContents.size} blocks=${result.document.blocks.size} " +
                    "items=${result.document.items.size} " +
                    "kinds=${result.document.blocks.groupingBy { it.kind }.eachCount()}",
            )
            val allLines = result.pageContents.flatMap { it.lines }
            val measuredLines = allLines.count { it.referenceLineHeight > 0f }
            println("SMOKE lowQuality: measured line-height references=$measuredLines/${allLines.size}")
            val referenceRatios = allLines.filter { it.referenceLineHeight > 0f && it.bbox.height > 0f }
                .map { it.referenceLineHeight / it.bbox.height }.sorted()
            val medianRatio = referenceRatios.getOrNull(referenceRatios.size / 2) ?: 0f
            println("SMOKE lowQuality: calibrated reference/OCR-box median=$medianRatio")
            assertTrue("progress was reported", lastDone > 0)
            assertTrue("real OCR lines carry measured ink-height references", measuredLines > 0)
            assertTrue("ink reference stays calibrated to the existing em target", medianRatio in 0.70f..1.30f)
            assertTrue("every scanned page has OCR lines", result.pageContents.all { it.lines.isNotEmpty() })
            assertTrue("pages are scanned", result.pageContents.all { it.kind == PageKind.SCANNED })
            assertTrue("reflow items exist", result.document.items.isNotEmpty())
            assertTrue(
                "scanned text uses crop tokens",
                result.document.blocks.any { it.content is ScannedBlockContent },
            )
        } finally {
            session.close()
        }
    }

    @Test
    fun tablesFormulasPipeline() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val session = ReaderSession(context)
        try {
            val result = session.analyze(copySample(context, "samples/tables_formulas.pdf")) { _, _, _ -> }
            assertEquals("page count", 19, result.pageContents.size)
            assertTrue("all pages have OCR or text", result.pageContents.all { it.lines.isNotEmpty() || it.objects.isNotEmpty() })
            assertTrue(
                "on-device PP-DocLayout-S produced layout hints",
                result.pageContents.any { it.layoutHints.isNotEmpty() },
            )

            val tablePage = result.layout.pages[4]
            val tableObject = tablePage.blocks.firstOrNull {
                it.type == BlockType.FIGURE || it.type == BlockType.TABLE
            }
            assertNotNull("page 5 table image becomes an atomic crop", tableObject)

            val formulaPage = result.layout.pages[7]
            assertTrue(
                "page 8 keeps figures/formulas as atomic blocks",
                formulaPage.blocks.any {
                    it.type == BlockType.FIGURE || it.type == BlockType.TABLE || it.type == BlockType.FORMULA
                },
            )
            assertTrue("captions are detected", result.layout.blocks.any { it.type == BlockType.CAPTION })
            assertTrue("keep-together groups exist", result.layout.groups.isNotEmpty())
            assertTrue(
                "some keep-together group is rendered as one item",
                result.document.items.any { it.keepTogether && it.blocks.size >= 2 },
            )
            println(
                "SMOKE tables: pages=${result.pageContents.size} blocks=${result.document.blocks.size} " +
                    "items=${result.document.items.size} groups=${result.layout.groups.size}",
            )
            println(
                "SMOKE page8: " + formulaPage.blocks.joinToString {
                    "${it.type}(${it.text.take(10)})"
                },
            )
        } finally {
            session.close()
        }
    }
}
