package com.repdf.layout

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.repdf.core.LayoutHintType
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Desktop validation of the shared layout inference code against the rendered
 * sample pages. Writes build/validation/layout/<page>.tsv with columns:
 * classId, score, x0, y0, x1, y1 (page points) for tools/validation/build_tsv.py.
 * Skipped when the offline validation pages have not been rendered.
 */
class LayoutModelValidationTest {

    @Test
    fun detectLayoutOnRenderedSamplePages() {
        val root = File("..").absoluteFile
        val model = File(root, ".toolchain/layout_model/pp_doclayout_s.onnx")
        val pagesDir = File(root, "build/validation/pages")
        assumeTrue(model.exists() && pagesDir.isDirectory, "layout model or validation pages not available")

        val outDir = File(root, "build/validation/layout").apply { mkdirs() }
        val manifest = File(root, "build/validation/manifest.json").readText()
        val scales = Regex("\"name\"\\s*:\\s*\"([^\"]+)\"[\\s\\S]*?\"scale\"\\s*:\\s*([0-9.]+)")
            .findAll(manifest)
            .associate { it.groupValues[1] to it.groupValues[2].toFloat() }

        val env = OrtEnvironment.getEnvironment()
        OrtSession.SessionOptions().use { options ->
            env.createSession(model.absolutePath, options).use { session ->
                val detector = LayoutDetector(env, session)
                val pngFiles = pagesDir.listFiles { f -> f.name.endsWith(".png") }?.sortedBy { it.name } ?: emptyList()
                assertTrue(pngFiles.isNotEmpty())
                var totalDetections = 0
                var tablePages = 0
                var formulaPages = 0
                for (png in pngFiles) {
                    val name = png.nameWithoutExtension
                    val scale = scales[name] ?: continue
                    val source = ImageIO.read(png)
                    val rgb = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_ARGB)
                    val g = rgb.createGraphics()
                    g.drawImage(source, 0, 0, null)
                    g.dispose()
                    val argb = rgb.getRGB(0, 0, rgb.width, rgb.height, null, 0, rgb.width)
                    val hints = detector.detect(argb, rgb.width, rgb.height, scale)
                    totalDetections += hints.size
                    if (hints.any { it.type == LayoutHintType.TABLE }) tablePages++
                    if (hints.any { it.type == LayoutHintType.FORMULA }) formulaPages++
                    val tsv = hints.joinToString("\n") { hint ->
                        val id = hint.type.ordinal
                        "%d\t%.4f\t%.2f\t%.2f\t%.2f\t%.2f".format(
                            id, hint.score, hint.bbox.left, hint.bbox.top, hint.bbox.right, hint.bbox.bottom,
                        )
                    }
                    File(outDir, "$name.tsv").writeText(tsv + "\n")
                    println("LAYOUT $name: ${hints.size} detections " +
                        hints.joinToString { "${it.type}:${"%.2f".format(it.score)}" })
                }
                println("LAYOUT summary: pages=${pngFiles.size} detections=$totalDetections tablePages=$tablePages formulaPages=$formulaPages")
                assertTrue(totalDetections > 0, "model produced no detections")
                assertTrue(tablePages >= 1, "expected at least one page with a table detection")
                assertTrue(formulaPages >= 1, "expected at least one page with a formula detection")
            }
        }
    }
}
