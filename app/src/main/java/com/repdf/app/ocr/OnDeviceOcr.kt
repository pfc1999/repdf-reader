package com.repdf.app.ocr

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.repdf.core.RectF
import com.repdf.core.SourceElement
import com.repdf.core.SourceLine
import kotlinx.coroutines.tasks.await
import java.io.Closeable
import kotlin.math.max

/**
 * Bundled ML Kit Chinese text recognizer. Runs fully on device and works
 * offline. It returns line and word ("element") bounding boxes which become the
 * positions used for crop-token reflow and for reading-order analysis. The
 * recognized characters are never used to re-typeset scanned pages; only the
 * geometry is authoritative.
 */
class OnDeviceOcr : Closeable {

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    suspend fun recognize(pageIndex: Int, bitmap: Bitmap, scale: Float): List<SourceLine> {
        val input = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(input).await()
        val lines = ArrayList<SourceLine>()
        var order = 0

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
        return lines
    }

    override fun close() {
        try {
            recognizer.close()
        } catch (_: Exception) {
        }
    }
}
