package com.repdf.layout

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.repdf.core.LayoutHint
import com.repdf.core.LayoutHintType
import com.repdf.core.RectF
import java.nio.FloatBuffer
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * On-device PP-DocLayout-S inference (PicoDet/GFL, 480x480 input, 23 classes).
 * The same class runs under onnxruntime-android (asset model) and the desktop
 * JVM onnxruntime (validation tests).
 *
 * Input contract (from the exported model card):
 *   image        float32 [1,3,480,480]  ImageNet-normalised, stretched (no keep-ratio)
 *   scale_factor float32 [1,2]          [480 / inputHeight, 480 / inputWidth]
 * Outputs:
 *   detections   float32 [M,6]          class_id, score, x1, y1, x2, y2 (in input-frame pixels)
 *   num_dets     int scalar             number of valid rows (NMS already baked in)
 */
class LayoutDetector(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) {
    private val inputSize = 480
    private val outputNames: List<String> = session.outputNames.toList()

    fun detect(
        argb: IntArray,
        width: Int,
        height: Int,
        renderScale: Float,
        minScore: Float = 0.32f,
    ): List<LayoutHint> {
        if (width <= 0 || height <= 0 || argb.size < width * height) return emptyList()
        val data = buildInput(argb, width, height)
        val imageTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(data),
            longArrayOf(1, 3, inputSize.toLong(), inputSize.toLong()),
        )
        val scaleFactor = floatArrayOf(
            inputSize.toFloat() / height.toFloat(),
            inputSize.toFloat() / width.toFloat(),
        )
        val scaleTensor = OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(scaleFactor),
            longArrayOf(1, 2),
        )
        try {
            val inputs = mapOf("image" to imageTensor, "scale_factor" to scaleTensor)
            session.run(inputs).use { result ->
                val detTensor = findDetectionTensor(result)
                val rows = toRows(detTensor.value)
                val count = findDetectionCount(result, rows.size)
                val hints = ArrayList<LayoutHint>(min(count, rows.size))
                for (i in 0 until min(count, rows.size)) {
                    val row = rows[i]
                    if (row.size < 6) continue
                    val score = row[1]
                    if (score < minScore) continue
                    val classId = row[0].roundToInt()
                    val type = LayoutHintType.entries.getOrNull(classId) ?: continue
                    val x1 = row[2] / renderScale
                    val y1 = row[3] / renderScale
                    val x2 = row[4] / renderScale
                    val y2 = row[5] / renderScale
                    val bbox = RectF(min(x1, x2), min(y1, y2), maxOf(x1, x2), maxOf(y1, y2))
                    if (!bbox.isValid()) continue
                    hints.add(LayoutHint(type = type, bbox = bbox, score = score))
                }
                return hints.sortedByDescending { it.score }
            }
        } finally {
            imageTensor.close()
            scaleTensor.close()
        }
    }

    private fun findDetectionTensor(result: OrtSession.Result): OnnxTensor {
        // Prefer the output whose tensor shape is [M, 6]; fall back to index 0.
        for (name in outputNames) {
            val value = result.get(name).orElse(null) ?: continue
            if (value is OnnxTensor) {
                val shape = value.info.shape
                if (shape.size == 2 && shape[1] == 6L) return value
            }
        }
        val fallback = result.get(0)
        return fallback as OnnxTensor
    }

    private fun findDetectionCount(result: OrtSession.Result, rowCount: Int): Int {
        for (name in outputNames) {
            val value = result.get(name).orElse(null) ?: continue
            if (value is OnnxTensor) {
                val shape = value.info.shape
                if (shape.size == 2 && shape[1] == 6L) continue
            }
            val raw = value.value
            val count = when (raw) {
                is Number -> raw.toInt()
                is LongArray -> raw.firstOrNull()?.toInt()
                is IntArray -> raw.firstOrNull()
                is Array<*> -> (raw.firstOrNull() as? Number)?.toInt()
                else -> null
            }
            if (count != null) return count.coerceIn(0, rowCount)
        }
        return rowCount
    }

    private fun toRows(value: Any?): List<FloatArray> {
        return when (value) {
            is Array<*> -> value.mapNotNull { row ->
                when (row) {
                    is FloatArray -> row
                    is DoubleArray -> FloatArray(row.size) { row[it].toFloat() }
                    is Array<*> -> FloatArray(row.size) { i -> (row[i] as? Number)?.toFloat() ?: 0f }
                    else -> null
                }
            }
            is FloatArray -> value.toList().chunked(6).map { it.toFloatArray() }
            else -> emptyList()
        }
    }

    /** Stretch to 480x480 with bilinear sampling, scale to [0,1], ImageNet-normalise (CHW). */
    private fun buildInput(argb: IntArray, width: Int, height: Int): FloatArray {
        val size = inputSize
        val plane = size * size
        val out = FloatArray(3 * plane)
        for (oy in 0 until size) {
            val fy = ((oy + 0.5f) * height / size - 0.5f).coerceIn(0f, (height - 1).toFloat())
            val y0 = floor(fy).toInt()
            val y1 = min(y0 + 1, height - 1)
            val wy = fy - y0
            for (ox in 0 until size) {
                val fx = ((ox + 0.5f) * width / size - 0.5f).coerceIn(0f, (width - 1).toFloat())
                val x0 = floor(fx).toInt()
                val x1 = min(x0 + 1, width - 1)
                val wx = fx - x0
                val p00 = argb[y0 * width + x0]
                val p10 = argb[y0 * width + x1]
                val p01 = argb[y1 * width + x0]
                val p11 = argb[y1 * width + x1]
                val w00 = (1f - wx) * (1f - wy)
                val w10 = wx * (1f - wy)
                val w01 = (1f - wx) * wy
                val w11 = wx * wy
                val r = (((p00 ushr 16) and 0xff) * w00 + ((p10 ushr 16) and 0xff) * w10 +
                    ((p01 ushr 16) and 0xff) * w01 + ((p11 ushr 16) and 0xff) * w11) / 255f
                val g = (((p00 ushr 8) and 0xff) * w00 + ((p10 ushr 8) and 0xff) * w10 +
                    ((p01 ushr 8) and 0xff) * w01 + ((p11 ushr 8) and 0xff) * w11) / 255f
                val b = ((p00 and 0xff) * w00 + (p10 and 0xff) * w10 +
                    (p01 and 0xff) * w01 + (p11 and 0xff) * w11) / 255f
                val index = oy * size + ox
                out[index] = (r - 0.485f) / 0.229f
                out[plane + index] = (g - 0.456f) / 0.224f
                out[2 * plane + index] = (b - 0.406f) / 0.225f
            }
        }
        return out
    }
}
