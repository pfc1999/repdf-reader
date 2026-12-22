package com.repdf.app.layout

import android.content.Context
import android.graphics.Bitmap
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.repdf.core.LayoutHint
import com.repdf.layout.LayoutDetector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * On-device page layout detector backed by the bundled PP-DocLayout-S ONNX
 * model (Apache-2.0, ~4.7MB). Runs fully offline through ONNX Runtime for
 * Android. Inference failures are the caller's responsibility: ReaderSession
 * treats a null/failed model as "no hints" and keeps the geometric analyzer.
 */
class OnDeviceLayoutModel(context: Context) : Closeable {

    private val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val detector: LayoutDetector

    init {
        val modelBytes = context.assets.open("models/pp_doclayout_s.onnx").use { it.readBytes() }
        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(2)
            options.setInterOpNumThreads(1)
        } catch (_: Throwable) {
            // Thread settings are only an optimization.
        }
        session = try {
            env.createSession(modelBytes, options)
        } finally {
            options.close()
        }
        detector = LayoutDetector(env, session)
    }

    suspend fun detect(bitmap: Bitmap, renderScale: Float): List<LayoutHint> =
        withContext(Dispatchers.Default) {
            val width = bitmap.width
            val height = bitmap.height
            if (width <= 0 || height <= 0) return@withContext emptyList()
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            detector.detect(
                argb = pixels,
                width = width,
                height = height,
                renderScale = renderScale,
                minScore = 0.30f,
            )
        }

    override fun close() {
        try {
            session.close()
        } catch (_: Throwable) {
        }
    }
}
