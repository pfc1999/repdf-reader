package com.repdf.app.cache

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.util.LruCache
import android.util.Log
import com.repdf.app.analysis.SessionResult
import com.repdf.app.pdf.PageBitmapSource
import com.repdf.app.pdf.PageMeta
import com.repdf.app.pdf.PdfPageSource
import com.repdf.core.BlockType
import com.repdf.core.CropMargins
import com.repdf.core.DocumentLayout
import com.repdf.core.PageContent
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.PageScope
import com.repdf.core.ReflowDocument
import com.repdf.core.RectF
import com.repdf.core.RotationCorrectionMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

data class CachedDocumentSummary(
    val id: String,
    val title: String,
    val sourcePath: String,
    val pageCount: Int,
    val processedAt: Long,
    val sourceBytes: Long,
    val cacheBytes: Long,
    val processingLabel: String,
)

/** Serialized analysis result; the rendered page PNGs live next to this payload. */
private data class CachedAnalysisPayload(
    val version: Int = PAYLOAD_VERSION,
    val document: ReflowDocument,
    val layout: DocumentLayout,
    val pageContents: List<PageContent>,
    val pageMetas: List<PageMeta>,
    val preprocess: PagePreprocessSettings,
) : Serializable

private const val PAYLOAD_VERSION = 1
private const val CACHE_FORMAT_VERSION = 1

data class CachedDocument(
    val summary: CachedDocumentSummary,
    val document: ReflowDocument,
    val layout: DocumentLayout,
    val pageContents: List<PageContent>,
    val pageMetas: List<PageMeta>,
    val preprocess: PagePreprocessSettings,
    val source: CachedPageSource,
)

/**
 * Local result cache. Each processed document owns a directory under
 * filesDir/repdf_cache/<sha256>/:
 *   source.pdf  analysis.bin  meta.json  pages/0000.png ...
 * Opening a cached entry only decodes these files; it does not run OCR/model
 * analysis again. Cache writes go through a staging directory and atomic
 * directory replacement so a partially written result is never listed.
 */
object DocumentCache {
    private val rootMutex = Mutex()
    private val saveMutex = Mutex()

    private fun root(context: Context): File = File(context.filesDir, "repdf_cache")

    private fun isSafeId(id: String): Boolean = id.matches(Regex("[0-9a-f]{64}"))

    private fun entryDir(context: Context, id: String): File? {
        if (!isSafeId(id)) return null
        val root = root(context).canonicalFile
        val dir = File(root, id).canonicalFile
        return dir.takeIf { it.parentFile == root }
    }

    suspend fun list(context: Context): List<CachedDocumentSummary> = withContext(Dispatchers.IO) {
        val root = root(context)
        if (!root.isDirectory) return@withContext emptyList()
        val entries = ArrayList<CachedDocumentSummary>()
        val children = root.listFiles() ?: return@withContext emptyList()
        for (dir in children) {
            if (!dir.isDirectory || dir.name.startsWith(".")) continue
            val meta = File(dir, "meta.json")
            if (!meta.isFile || !File(dir, "analysis.bin").isFile) continue
            try {
                entries.add(readSummary(meta))
            } catch (_: Throwable) {
                // Ignore incomplete/old-format directories; a new save rewrites them.
            }
        }
        entries.sortedByDescending { it.processedAt }
    }

    suspend fun load(context: Context, id: String): CachedDocument? = withContext(Dispatchers.IO) {
        val dir = entryDir(context, id) ?: return@withContext null
        try {
            val summary = readSummary(File(dir, "meta.json"))
            val payload = ObjectInputStream(BufferedInputStream(FileInputStream(File(dir, "analysis.bin")))).use {
                it.readObject() as? CachedAnalysisPayload
            } ?: return@withContext null
            if (payload.version != PAYLOAD_VERSION) return@withContext null
            val sourceFile = File(dir, "source.pdf")
            if (!sourceFile.isFile) return@withContext null
            val source = CachedPageSource(sourceFile.absolutePath, payload.pageMetas, File(dir, "pages"))
            CachedDocument(
                summary = summary,
                document = payload.document,
                layout = payload.layout,
                pageContents = payload.pageContents,
                pageMetas = payload.pageMetas,
                preprocess = payload.preprocess,
                source = source,
            )
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun remove(context: Context, id: String): Boolean = withContext(Dispatchers.IO) {
        rootMutex.withLock {
            val dir = entryDir(context, id) ?: return@withLock false
            dir.deleteRecursively()
        }
    }

    /**
     * Persist source PDF, processed page renders and the complete analysis.
     * Called after the reader UI has its in-memory result; failures are
     * returned to the caller and never break reading.
     */
    suspend fun save(
        context: Context,
        sourcePath: String,
        title: String,
        preprocess: PagePreprocessSettings,
        result: SessionResult,
        source: PageBitmapSource,
    ): CachedDocumentSummary? = withContext(Dispatchers.IO) {
        saveMutex.withLock {
            val root = root(context).apply { mkdirs() }
            val sourceFile = File(sourcePath)
            if (!sourceFile.isFile) return@withLock null
            val id = sha256(sourceFile)
            val finalDir = File(root, id)
            val staging = File(root, ".$id.tmp-${UUID.randomUUID()}")
            val backup = File(root, ".$id.old-${UUID.randomUUID()}")
            try {
                if (!staging.mkdirs()) throw IOException("cannot create cache staging directory")
                val stagedSource = File(staging, "source.pdf")
                sourceFile.inputStream().use { input ->
                    stagedSource.outputStream().use { output -> input.copyTo(output) }
                }
                val pagesDir = File(staging, "pages").apply { mkdirs() }
                for (meta in result.pageMetas) {
                    val bitmap = source.renderPage(meta.pageIndex, meta.analysisScale)
                    val pageFile = File(pagesDir, "page_%04d.png".format(meta.pageIndex))
                    FileOutputStream(pageFile).use { output ->
                        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                            throw IOException("cannot cache page ${meta.pageIndex}")
                        }
                    }
                }
                val payload = CachedAnalysisPayload(
                    document = result.document,
                    layout = result.layout,
                    pageContents = result.pageContents,
                    pageMetas = result.pageMetas,
                    preprocess = preprocess,
                )
                ObjectOutputStream(BufferedOutputStream(FileOutputStream(File(staging, "analysis.bin")))).use {
                    it.writeObject(payload)
                }
                val now = System.currentTimeMillis()
                val summary = CachedDocumentSummary(
                    id = id,
                    title = title.ifBlank { sourceFile.name },
                    sourcePath = File(finalDir, "source.pdf").absolutePath,
                    pageCount = result.pageMetas.size,
                    processedAt = now,
                    sourceBytes = sourceFile.length(),
                    cacheBytes = directoryBytes(staging),
                    processingLabel = describeProcessing(preprocess),
                )
                File(staging, "meta.json").writeText(summary.toJson().toString(2), Charsets.UTF_8)
                rootMutex.withLock {
                    var movedOld = false
                    if (finalDir.exists()) {
                        if (finalDir.renameTo(backup)) movedOld = true else finalDir.deleteRecursively()
                    }
                    if (!staging.renameTo(finalDir)) {
                        if (movedOld) backup.renameTo(finalDir)
                        throw IOException("cannot publish cache directory")
                    }
                    if (movedOld) backup.deleteRecursively()
                }
                summary
            } catch (t: Throwable) {
                Log.w("RepdfCache", "cache save failed: ${t.javaClass.name}: ${t.message}", t)
                staging.deleteRecursively()
                null
            } finally {
                if (staging.exists()) staging.deleteRecursively()
            }
        }
    }

    private fun readSummary(file: File): CachedDocumentSummary {
        val json = JSONObject(file.readText(Charsets.UTF_8))
        require(json.optInt("formatVersion", -1) == CACHE_FORMAT_VERSION) { "unsupported cache format" }
        return CachedDocumentSummary(
            id = json.getString("id"),
            title = json.getString("title"),
            sourcePath = json.getString("sourcePath"),
            pageCount = json.getInt("pageCount"),
            processedAt = json.getLong("processedAt"),
            sourceBytes = json.optLong("sourceBytes", 0L),
            cacheBytes = json.optLong("cacheBytes", 0L),
            processingLabel = json.optString("processingLabel", "原样识别"),
        )
    }

    private fun CachedDocumentSummary.toJson(): JSONObject = JSONObject().apply {
        put("formatVersion", CACHE_FORMAT_VERSION)
        put("id", id)
        put("title", title)
        put("sourcePath", sourcePath)
        put("pageCount", pageCount)
        put("processedAt", processedAt)
        put("sourceBytes", sourceBytes)
        put("cacheBytes", cacheBytes)
        put("processingLabel", processingLabel)
    }

    private fun describeProcessing(settings: PagePreprocessSettings): String {
        val parts = ArrayList<String>()
        val activeRules = settings.rules.count {
            it.margins != CropMargins() || it.rotation.mode != RotationCorrectionMode.OFF
        }
        if (activeRules > 0) parts.add("$activeRules 条处理规则")
        if (settings.binarization.enabled) {
            parts.add("二值化 ${settings.binarization.threshold}/污点 ${settings.binarization.minSpecklePixels}px")
        }
        return if (parts.isEmpty()) "原样识别" else parts.joinToString(" · ")
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun directoryBytes(dir: File): Long =
        dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/**
 * Renders cached page PNGs through the same drawing-facing interface as the
 * live MuPDF document. Preview/new preprocessing still uses the durable
 * original PDF via [PdfPageSource], so reprocessing sees the original page.
 */
class CachedPageSource(
    private val sourcePath: String,
    private val metas: List<PageMeta>,
    private val pagesDir: File,
) : PageBitmapSource {
    private val metaByPage = metas.associateBy { it.pageIndex }
    private val cache = object : LruCache<Int, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private var original: PdfPageSource? = null

    override suspend fun renderPage(pageIndex: Int, scale: Float): Bitmap {
        val meta = metaByPage[pageIndex] ?: throw IOException("missing cached page $pageIndex")
        synchronized(cache) {
            cache.get(pageIndex)?.let { return it }
        }
        val bitmap = BitmapFactory.decodeFile(File(pagesDir, "page_%04d.png".format(pageIndex)).absolutePath)
            ?: throw IOException("missing cached page image $pageIndex")
        synchronized(cache) { cache.put(pageIndex, bitmap) }
        return bitmap
    }

    override suspend fun cropPage(
        pageIndex: Int,
        bbox: RectF,
        scale: Float,
        pageWidth: Float,
        pageHeight: Float,
    ): Bitmap {
        val page = renderPage(pageIndex, scale)
        val s = metaByPage[pageIndex]?.analysisScale ?: scale
        val left = floor(bbox.left * s).toInt().coerceIn(0, max(0, page.width - 1))
        val top = floor(bbox.top * s).toInt().coerceIn(0, max(0, page.height - 1))
        val right = ceil(bbox.right * s).toInt().coerceIn(left + 1, page.width)
        val bottom = ceil(bbox.bottom * s).toInt().coerceIn(top + 1, page.height)
        return Bitmap.createBitmap(page, left, top, right - left, bottom - top)
    }

    override suspend fun renderPreview(
        pageIndex: Int,
        scale: Float,
        settings: PagePreprocessSettings,
    ): Bitmap {
        val live = original ?: PdfPageSource(sourcePath).also { original = it }
        return live.renderPreview(pageIndex, scale, settings)
    }

    override fun close() {
        cache.evictAll()
        try {
            original?.close()
        } catch (_: Throwable) {
        }
        original = null
    }
}
