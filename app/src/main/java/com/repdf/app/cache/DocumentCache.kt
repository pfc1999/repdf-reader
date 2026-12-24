package com.repdf.app.cache

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import com.repdf.app.pdf.PageBitmapSource
import com.repdf.app.pdf.PageMeta
import com.repdf.app.pdf.PdfPageSource
import com.repdf.core.CropMargins
import com.repdf.core.DocumentAnalyzer
import com.repdf.core.DocumentLayout
import com.repdf.core.PageContent
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.ReflowBuilder
import com.repdf.core.ReflowDocument
import com.repdf.core.RectF
import com.repdf.core.RotationCorrectionMode
import com.repdf.core.PageRangeAction
import com.repdf.core.StandardPdfMode
import com.repdf.core.planFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import java.io.Serializable
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

/**
 * Incremental (v2) result cache:
 *
 * filesDir/repdf_cache/<sha256(source)>/
 *   source.pdf                 durable original
 *   manifest.bin               atomically replaced after every committed chunk
 *   generations/<gen>/chunks/<chunk>/payload.bin + page_NNNN.png
 *
 * A generation commits the first two pages as its first chunk and then ten
 * pages per chunk (last remainder included). A PROCESSING generation may be
 * opened for its committed prefix and resumed from the next page. During a
 * reprocess the complete old generation stays primary and the new one is
 * pending until its final chunk commits. Old v1 directories are ignored.
 */
object DocumentCache {
    const val FORMAT_VERSION = 2
    const val FIRST_CHUNK_PAGES = 2
    const val REGULAR_CHUNK_PAGES = 10
    private const val PAYLOAD_VERSION = 2

    private val manifestMutex = Mutex()

    private fun root(context: Context): File = File(context.filesDir, "repdf_cache")

    private fun isSafeId(id: String): Boolean = id.matches(Regex("[0-9a-f]{64}"))

    private fun entryDir(context: Context, id: String): File? {
        if (!isSafeId(id)) return null
        val root = root(context).canonicalFile
        val dir = File(root, id).canonicalFile
        return dir.takeIf { it.parentFile == root }
    }

    private fun generationDir(entryDir: File, generationId: String): File =
        File(entryDir, "generations/$generationId")

    private fun chunksDir(entryDir: File, generationId: String): File =
        File(generationDir(entryDir, generationId), "chunks")

    private fun readManifest(entryDir: File): CacheManifest? {
        val file = File(entryDir, "manifest.bin")
        if (!file.isFile) return null
        return try {
            ObjectInputStream(BufferedInputStream(FileInputStream(file))).use {
                (it.readObject() as? CacheManifest)?.takeIf { m ->
                    m.formatVersion == FORMAT_VERSION && m.id == entryDir.name
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeManifest(entryDir: File, manifest: CacheManifest) {
        val bytes = ByteArrayOutputStream().use { buffer ->
            ObjectOutputStream(buffer).use { it.writeObject(manifest) }
            buffer.toByteArray()
        }
        val temp = File(entryDir, ".manifest-${UUID.randomUUID()}.tmp")
        FileOutputStream(temp).use { output ->
            output.write(bytes)
            output.flush()
            output.fd.sync()
        }
        try {
            Files.move(temp.toPath(), File(entryDir, "manifest.bin").toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Throwable) {
            Files.move(temp.toPath(), File(entryDir, "manifest.bin").toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
        if (temp.exists()) temp.delete()
    }

    suspend fun list(context: Context): List<CachedDocumentSummary> = withContext(Dispatchers.IO) {
        val root = root(context)
        if (!root.isDirectory) return@withContext emptyList()
        val entries = ArrayList<CachedDocumentSummary>()
        for (dir in root.listFiles() ?: emptyArray()) {
            if (!dir.isDirectory || dir.name.startsWith(".") || !isSafeId(dir.name)) continue
            val manifest = readManifest(dir) ?: continue
            entries.add(summaryOf(manifest, dir))
        }
        entries.sortedByDescending { it.processedAt }
    }

    private fun summaryOf(manifest: CacheManifest, entryDir: File): CachedDocumentSummary {
        val primary = manifest.primary
        val pending = manifest.pending
        return CachedDocumentSummary(
            id = manifest.id,
            title = manifest.title,
            sourcePath = File(entryDir, "source.pdf").absolutePath,
            pageCount = primary.totalPages,
            processedAt = primary.processedAt ?: manifest.updatedAt,
            sourceBytes = manifest.sourceBytes,
            cacheBytes = manifest.sourceBytes + primary.bytes + (pending?.bytes ?: 0L),
            processingLabel = primary.processingLabel,
            status = primary.status,
            readyPages = primary.completedPages,
            pendingReprocess = pending != null,
            pendingReadyPages = pending?.completedPages ?: 0,
            pendingTotalPages = pending?.totalPages ?: 0,
            updatedAt = manifest.updatedAt,
        )
    }

    private fun newGeneration(
        id: String,
        preprocessing: PagePreprocessSettings,
        totalPages: Int,
        now: Long,
        status: CacheGenerationStatus = CacheGenerationStatus.PROCESSING,
    ): CacheGenerationInfo = CacheGenerationInfo(
        id = id,
        preprocessing = preprocessing,
        processingLabel = describeProcessing(preprocessing),
        status = status,
        completedPages = 0,
        totalPages = totalPages,
        createdAt = now,
        processedAt = if (status == CacheGenerationStatus.COMPLETE) now else null,
    )

    /**
     * Begin (or resume) normal processing for a source file. If an interrupted
     * generation with the same preprocessing exists it is resumed. A complete
     * primary is kept untouched while the new generation is pending.
     */
    suspend fun beginFresh(
        context: Context,
        sourcePath: String,
        title: String,
        preprocessing: PagePreprocessSettings,
        totalPages: Int,
    ): ProcessingTicket = withContext(Dispatchers.IO) {
        val sourceFile = File(sourcePath)
        require(sourceFile.isFile) { "Source PDF does not exist" }
        val id = sha256(sourceFile)
        val root = root(context).apply { mkdirs() }
        val entryDir = File(root, id).apply { mkdirs() }
        val durableSource = File(entryDir, "source.pdf")
        if (durableSource.canonicalFile != sourceFile.canonicalFile) {
            if (!durableSource.isFile || durableSource.length() != sourceFile.length()) {
                val temp = File(entryDir, ".source-${UUID.randomUUID()}.tmp")
                sourceFile.inputStream().use { input ->
                    FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                        output.flush()
                        output.fd.sync()
                    }
                }
                atomicMove(temp, durableSource)
            }
        }
        manifestMutex.withLock {
            val existing = readManifest(entryDir)
            if (existing != null) {
                val pending = existing.pending
                if (pending != null && pending.status == CacheGenerationStatus.PROCESSING &&
                    pending.preprocessing == preprocessing && pending.totalPages == totalPages
                ) {
                    return@withLock ticketOf(existing, pending)
                }
                val primary = existing.primary
                if (primary.status == CacheGenerationStatus.PROCESSING &&
                    primary.preprocessing == preprocessing && primary.totalPages == totalPages &&
                    pending == null
                ) {
                    return@withLock ticketOf(existing, primary)
                }
            }
            val now = System.currentTimeMillis()
            val gen = newGeneration("g-${UUID.randomUUID()}", preprocessing, totalPages, now)
            val manifest: CacheManifest
            val stale: List<File>
            if (existing == null || existing.primary.status == CacheGenerationStatus.PROCESSING) {
                manifest = existing?.copy(primary = gen, pending = null, updatedAt = now)
                    ?: CacheManifest(FORMAT_VERSION, id, title, sourceFile.length(), gen, null, now)
                stale = listOfNotNull(existing?.primary?.id, existing?.pending?.id).map { generationDir(entryDir, it) }
            } else {
                manifest = existing.copy(pending = gen, updatedAt = now, title = title.ifBlank { existing.title })
                stale = listOfNotNull(existing.pending?.id).map { generationDir(entryDir, it) }
            }
            File(entryDir, "generations").mkdirs()
            chunksDir(entryDir, gen.id).mkdirs()
            writeManifest(entryDir, manifest)
            stale.filter { it.exists() }.forEach { it.deleteRecursively() }
            ticketOf(manifest, gen)
        }
    }

    /** Resume an interrupted pending reprocess, or start one using the primary's preprocessing. */
    suspend fun beginReprocess(
        context: Context,
        id: String,
        preprocessing: PagePreprocessSettings? = null,
    ): ProcessingTicket? = withContext(Dispatchers.IO) {
        val dir = entryDir(context, id) ?: return@withContext null
        val manifest = readManifest(dir) ?: return@withContext null
        val source = File(dir, "source.pdf").takeIf { it.isFile } ?: return@withContext null
        val preprocess = preprocessing ?: manifest.pending?.preprocessing ?: manifest.primary.preprocessing
        beginFresh(context, source.absolutePath, manifest.title, preprocess, manifest.primary.totalPages)
    }

    /** Prefill the initial setup page for a reprocess with the last saved preprocessing. */
    suspend fun suggestedReprocessPreprocess(context: Context, id: String): PagePreprocessSettings? =
        withContext(Dispatchers.IO) {
            val dir = entryDir(context, id) ?: return@withContext null
            val manifest = readManifest(dir) ?: return@withContext null
            manifest.pending?.preprocessing ?: manifest.primary.preprocessing
        }

    suspend fun ticketForGeneration(context: Context, id: String, generationId: String): ProcessingTicket? =
        withContext(Dispatchers.IO) {
            val dir = entryDir(context, id) ?: return@withContext null
            val manifest = readManifest(dir) ?: return@withContext null
            val gen = generationById(manifest, generationId) ?: return@withContext null
            ticketOf(manifest, gen)
        }

    private fun ticketOf(manifest: CacheManifest, gen: CacheGenerationInfo): ProcessingTicket = ProcessingTicket(
        manifestId = manifest.id,
        generationId = gen.id,
        title = manifest.title,
        preprocessing = gen.preprocessing,
        totalPages = gen.totalPages,
        completedPages = gen.completedPages,
        status = gen.status,
    )

    private fun generationById(manifest: CacheManifest, id: String): CacheGenerationInfo? = when {
        manifest.primary.id == id -> manifest.primary
        manifest.pending?.id == id -> manifest.pending
        else -> null
    }

    private data class CachedChunkPayload(
        val version: Int = PAYLOAD_VERSION,
        val pageContents: List<PageContent>,
        val pageMetas: List<PageMeta>,
    ) : Serializable

    suspend fun readGenerationPages(context: Context, id: String, generationId: String): LoadedCachedPages? =
        withContext(Dispatchers.IO) {
            val dir = entryDir(context, id) ?: return@withContext null
            val manifest = readManifest(dir) ?: return@withContext null
            val gen = generationById(manifest, generationId) ?: return@withContext null
            val pages = ArrayList<PageContent>(gen.completedPages)
            val metas = ArrayList<PageMeta>(gen.completedPages)
            try {
                for (chunk in gen.chunks.sortedBy { it.startPage }) {
                    val chunkDir = File(chunksDir(dir, generationId), chunk.name)
                    val payload = ObjectInputStream(BufferedInputStream(FileInputStream(File(chunkDir, "payload.bin")))).use {
                        it.readObject() as? CachedChunkPayload
                    } ?: return@withContext null
                    if (payload.version != PAYLOAD_VERSION) return@withContext null
                    if (payload.pageContents.size != chunk.endPage - chunk.startPage) return@withContext null
                    pages.addAll(payload.pageContents)
                    metas.addAll(payload.pageMetas)
                }
            } catch (_: Throwable) {
                return@withContext null
            }
            if (pages.size != gen.completedPages || metas.size != gen.completedPages) return@withContext null
            if (pages.withIndex().any { (i, page) -> page.pageIndex != i }) return@withContext null
            LoadedCachedPages(
                id = id,
                title = manifest.title,
                generationId = generationId,
                preprocessing = gen.preprocessing,
                totalPages = gen.totalPages,
                completedPages = gen.completedPages,
                status = gen.status,
                pageContents = pages,
                pageMetas = metas,
                sourceFile = File(dir, "source.pdf"),
            )
        }

    suspend fun load(context: Context, id: String): CachedDocument? = withContext(Dispatchers.IO) {
        val dir = entryDir(context, id) ?: return@withContext null
        val manifest = readManifest(dir) ?: return@withContext null
        val gen = manifest.primary
        val loaded = readGenerationPages(context, id, gen.id) ?: return@withContext null
        val layout = withContext(Dispatchers.Default) { DocumentAnalyzer.analyze(loaded.pageContents) }
        val document = withContext(Dispatchers.Default) { ReflowBuilder.build(layout) }
        val pageFiles = HashMap<Int, File>()
        for (chunk in gen.chunks) {
            val chunkDir = File(chunksDir(dir, gen.id), chunk.name)
            for (index in chunk.startPage until chunk.endPage) {
                pageFiles[index] = File(chunkDir, "page_%04d.png".format(index))
            }
        }
        val source = CachedPageSource(loaded.sourceFile.absolutePath, loaded.pageMetas, pageFiles, loaded.preprocessing)
        val sourcePageCount = runCatching { source.originalPageSource().pageCount }
            .getOrNull() ?: gen.totalPages
        CachedDocument(
            summary = summaryOf(manifest, dir),
            document = document,
            layout = layout,
            pageContents = loaded.pageContents,
            pageMetas = loaded.pageMetas,
            preprocess = loaded.preprocessing,
            source = source,
            generationId = gen.id,
            totalPages = gen.totalPages,
            sourcePageCount = sourcePageCount,
            completedPages = gen.completedPages,
            isComplete = gen.status == CacheGenerationStatus.COMPLETE && gen.completedPages == gen.totalPages,
        )
    }

    suspend fun remove(context: Context, id: String): Boolean = withContext(Dispatchers.IO) {
        manifestMutex.withLock {
            val dir = entryDir(context, id) ?: return@withLock false
            dir.deleteRecursively()
        }
    }

    suspend fun isGenerationComplete(context: Context, id: String, generationId: String): Boolean =
        withContext(Dispatchers.IO) {
            val dir = entryDir(context, id) ?: return@withContext false
            val manifest = readManifest(dir) ?: return@withContext false
            val gen = generationById(manifest, generationId) ?: return@withContext false
            gen.status == CacheGenerationStatus.COMPLETE && gen.completedPages == gen.totalPages
        }

    private suspend fun publishChunk(
        context: Context,
        manifestId: String,
        generationId: String,
        info: CacheChunkInfo,
    ): Boolean = withContext(Dispatchers.IO) {
        manifestMutex.withLock {
            val dir = entryDir(context, manifestId) ?: return@withLock false
            val manifest = readManifest(dir) ?: return@withLock false
            val now = System.currentTimeMillis()
            fun updated(g: CacheGenerationInfo): CacheGenerationInfo {
                val complete = info.endPage >= g.totalPages
                return g.copy(
                    chunks = g.chunks + info,
                    completedPages = info.endPage,
                    bytes = g.bytes + info.bytes,
                    status = if (complete) CacheGenerationStatus.COMPLETE else g.status,
                    processedAt = if (complete) now else g.processedAt,
                )
            }
            val next: CacheManifest
            var obsolete: File? = null
            when {
                manifest.primary.id == generationId -> {
                    val g = updated(manifest.primary)
                    next = manifest.copy(primary = g, updatedAt = now)
                }
                manifest.pending?.id == generationId -> {
                    val g = updated(manifest.pending)
                    if (g.status == CacheGenerationStatus.COMPLETE) {
                        obsolete = generationDir(dir, manifest.primary.id)
                        next = manifest.copy(primary = g, pending = null, updatedAt = now)
                    } else {
                        next = manifest.copy(pending = g, updatedAt = now)
                    }
                }
                else -> return@withLock false
            }
            writeManifest(dir, next)
            Log.d(
                "RepdfCache",
                "committed ${info.startPage}..${info.endPage} gen=$generationId " +
                    "next=${next.primary.id == generationId}:${next.primary.status}/${next.primary.completedPages}",
            )
            obsolete?.deleteRecursively()
            return@withLock true
        }
    }

    /** Checkpoint a generation that already contains all pages but was not marked complete. */
    private suspend fun markCompleteIfNeeded(context: Context, manifestId: String, generationId: String): Boolean =
        withContext(Dispatchers.IO) {
            manifestMutex.withLock {
                val dir = entryDir(context, manifestId) ?: return@withLock false
                val manifest = readManifest(dir) ?: return@withLock false
                val now = System.currentTimeMillis()
                when {
                    manifest.primary.id == generationId -> {
                        val g = manifest.primary
                        if (g.completedPages < g.totalPages) return@withLock false
                        val complete = g.copy(status = CacheGenerationStatus.COMPLETE, processedAt = g.processedAt ?: now)
                        writeManifest(dir, manifest.copy(primary = complete, updatedAt = now))
                        true
                    }
                    manifest.pending?.id == generationId -> {
                        val g = manifest.pending
                        if (g.completedPages < g.totalPages) return@withLock false
                        val complete = g.copy(status = CacheGenerationStatus.COMPLETE, processedAt = g.processedAt ?: now)
                        writeManifest(dir, manifest.copy(primary = complete, pending = null, updatedAt = now))
                        generationDir(dir, manifest.primary.id).deleteRecursively()
                        true
                    }
                    else -> false
                }
            }
        }

    private fun atomicMove(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Throwable) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun describeProcessing(settings: PagePreprocessSettings): String {
        val parts = ArrayList<String>()
        val activeRules = settings.rules.count {
            it.action == PageRangeAction.REMOVE || it.margins != CropMargins() ||
                it.rotation.mode != RotationCorrectionMode.OFF
        }
        if (activeRules > 0) parts.add("$activeRules 条规则")
        if (settings.binarization.enabled) {
            parts.add("二值化 ${settings.binarization.threshold}/污点 ${settings.binarization.minSpecklePixels}px")
        }
        if (settings.standardPdfMode == StandardPdfMode.RENDERED_IMAGE) parts.add("标准PDF按图像")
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

    /** Commit one bounded page range while the next pages are being analyzed. */
    class CacheChunkWriter(
        private val context: Context,
        ticket: ProcessingTicket,
    ) {
        private val manifestId = ticket.manifestId
        private val generationId = ticket.generationId
        private val totalPages = ticket.totalPages
        private var nextPageIndex = ticket.completedPages
        private var pending: PendingChunk? = null
        private var failed = false

        private data class PendingChunk(
            val startPage: Int,
            val dir: File,
            val pageContents: MutableList<PageContent> = ArrayList(),
            val pageMetas: MutableList<PageMeta> = ArrayList(),
        )

        /**
         * Encode the page PNG immediately into a hidden staging chunk. The chunk
         * becomes visible in the manifest only when its boundary is reached.
         */
        suspend fun appendPage(content: PageContent, meta: PageMeta, bitmap: Bitmap): Boolean = withContext(Dispatchers.IO) {
            if (failed) return@withContext false
            if (meta.pageIndex != nextPageIndex || content.pageIndex != nextPageIndex || nextPageIndex >= totalPages) {
                throw IOException("Unexpected cache page ${meta.pageIndex}, expected $nextPageIndex")
            }
            try {
                val root = root(context).apply { mkdirs() }
                val dir = File(root, manifestId)
                val targetDir = chunksDir(dir, generationId)
                val current = pending ?: createPending(targetDir, nextPageIndex).also { pending = it }
                val imageFile = File(current.dir, "page_%04d.png".format(nextPageIndex))
                FileOutputStream(imageFile).use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw IOException("PNG encode failed for page $nextPageIndex")
                    }
                    output.flush()
                    output.fd.sync()
                }
                current.pageContents.add(content)
                current.pageMetas.add(meta)
                nextPageIndex++
                val atBoundary = isChunkBoundary(nextPageIndex)
                if (atBoundary) commitPending(complete = nextPageIndex == totalPages)
                true
            } catch (t: Throwable) {
                failed = true
                Log.w("RepdfCache", "chunk append failed: ${t.javaClass.name}: ${t.message}", t)
                discardPending()
                false
            }
        }

        private fun createPending(chunksDir: File, startPage: Int): PendingChunk {
            val dir = File(chunksDir, ".tmp-${UUID.randomUUID()}")
            if (!dir.mkdirs()) throw IOException("cannot create chunk staging directory")
            return PendingChunk(startPage, dir)
        }

        private fun isChunkBoundary(completedPages: Int): Boolean {
            val first = minOf(FIRST_CHUNK_PAGES, totalPages)
            return completedPages >= totalPages ||
                completedPages == first ||
                (completedPages > first && (completedPages - first) % REGULAR_CHUNK_PAGES == 0)
        }

        private suspend fun commitPending(complete: Boolean) {
            val current = pending ?: return
            val entryDir = entryDir(context, manifestId) ?: throw IOException("Cache entry vanished")
            val chunks = chunksDir(entryDir, generationId)
            val payload = CachedChunkPayload(
                pageContents = ArrayList(current.pageContents),
                pageMetas = ArrayList(current.pageMetas),
            )
            val payloadFile = File(current.dir, "payload.bin")
            FileOutputStream(payloadFile).use { fos ->
                val stream = ObjectOutputStream(BufferedOutputStream(fos))
                stream.writeObject(payload)
                stream.flush()
                fos.fd.sync()
                stream.close()
            }
            val endPage = nextPageIndex
            val name = "chunk_%06d_%06d".format(current.startPage, endPage)
            val finalDir = File(chunks, name)
            if (finalDir.exists()) finalDir.deleteRecursively()
            atomicMove(current.dir, finalDir)
            val info = CacheChunkInfo(
                name = name,
                startPage = current.startPage,
                endPage = endPage,
                bytes = directoryBytes(finalDir),
            )
            val published = publishChunk(context, manifestId, generationId, info)
            if (!published) throw IOException("Cannot publish chunk manifest")
            pending = null
        }

        /** Flush a partially filled chunk. It remains PROCESSING and is resumable. */
        suspend fun flushPartial() {
            if (failed) {
                discardPending()
                return
            }
            try {
                if (pending != null) commitPending(complete = nextPageIndex == totalPages)
                if (nextPageIndex == totalPages) markCompleteIfNeeded(context, manifestId, generationId)
            } catch (t: Throwable) {
                failed = true
                Log.w("RepdfCache", "chunk flush failed: ${t.javaClass.name}: ${t.message}", t)
                discardPending()
            }
        }

        suspend fun finish(): Boolean {
            flushPartial()
            return !failed && isGenerationComplete(context, manifestId, generationId)
        }

        private fun discardPending() {
            try {
                pending?.dir?.deleteRecursively()
            } catch (_: Throwable) {
            }
            pending = null
        }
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
    private val pageFiles: Map<Int, File>,
    private val preprocessing: PagePreprocessSettings = PagePreprocessSettings(),
) : PageBitmapSource {
    private val metaByPage = metas.associateBy { it.pageIndex }
    private val cache = object : LruCache<Int, Bitmap>(64 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private var original: PdfPageSource? = null
    private var logicalPhysicalPages: IntArray? = null

    override suspend fun renderPage(pageIndex: Int, scale: Float): Bitmap {
        metaByPage[pageIndex] ?: throw IOException("missing cached page $pageIndex")
        synchronized(cache) {
            cache.get(pageIndex)?.let { return it }
        }
        val file = pageFiles[pageIndex] ?: throw IOException("missing cached page file $pageIndex")
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: throw IOException("cannot decode cached page image $pageIndex")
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
        val live = liveOriginal()
        return live.renderPreview(physicalIndex(live, pageIndex), scale, settings)
    }

    override suspend fun renderGlyphVariant(
        pageIndex: Int,
        scale: Float,
        binarize: Boolean,
        threshold: Int,
        minSpecklePixels: Int,
    ): Bitmap {
        val live = liveOriginal()
        return live.renderGlyphVariant(
            physicalIndex(live, pageIndex), scale, binarize, threshold, minSpecklePixels,
        )
    }

    /** Original physical PDF for previews indexed by original page number. */
    fun originalPageSource(): PdfPageSource = liveOriginal()

    private fun liveOriginal(): PdfPageSource {
        return original ?: PdfPageSource(sourcePath).also {
            it.preprocessing = preprocessing
            original = it
        }
    }

    private fun physicalIndex(live: PdfPageSource, logicalPageIndex: Int): Int {
        val mapping = logicalPhysicalPages ?: (0 until live.pageCount)
            .filter { physical -> preprocessing.planFor(physical + 1)?.removePage != true }
            .toIntArray()
            .also { logicalPhysicalPages = it }
        return mapping.getOrElse(logicalPageIndex) { logicalPageIndex }
    }

    override fun close() {
        cache.evictAll()
        try {
            original?.close()
        } catch (_: Throwable) {
        }
        original = null
        logicalPhysicalPages = null
    }
}

enum class CacheGenerationStatus { PROCESSING, COMPLETE }

data class CacheChunkInfo(
    val name: String,
    val startPage: Int,
    val endPage: Int,
    val bytes: Long,
) : Serializable

data class CacheGenerationInfo(
    val id: String,
    val preprocessing: PagePreprocessSettings,
    val processingLabel: String,
    val status: CacheGenerationStatus,
    val completedPages: Int,
    val totalPages: Int,
    val createdAt: Long,
    val processedAt: Long? = null,
    val chunks: List<CacheChunkInfo> = emptyList(),
    val bytes: Long = 0L,
) : Serializable

data class CacheManifest(
    val formatVersion: Int,
    val id: String,
    val title: String,
    val sourceBytes: Long,
    val primary: CacheGenerationInfo,
    val pending: CacheGenerationInfo?,
    val updatedAt: Long,
) : Serializable

data class ProcessingTicket(
    val manifestId: String,
    val generationId: String,
    val title: String,
    val preprocessing: PagePreprocessSettings,
    val totalPages: Int,
    val completedPages: Int,
    val status: CacheGenerationStatus,
)

data class LoadedCachedPages(
    val id: String,
    val title: String,
    val generationId: String,
    val preprocessing: PagePreprocessSettings,
    val totalPages: Int,
    val completedPages: Int,
    val status: CacheGenerationStatus,
    val pageContents: List<PageContent>,
    val pageMetas: List<PageMeta>,
    val sourceFile: File,
)

data class CachedDocumentSummary(
    val id: String,
    val title: String,
    val sourcePath: String,
    val pageCount: Int,
    val processedAt: Long,
    val sourceBytes: Long,
    val cacheBytes: Long,
    val processingLabel: String,
    val status: CacheGenerationStatus,
    val readyPages: Int,
    val pendingReprocess: Boolean,
    val pendingReadyPages: Int,
    val pendingTotalPages: Int,
    val updatedAt: Long,
)

data class CachedDocument(
    val summary: CachedDocumentSummary,
    val document: ReflowDocument,
    val layout: DocumentLayout,
    val pageContents: List<PageContent>,
    val pageMetas: List<PageMeta>,
    val preprocess: PagePreprocessSettings,
    val source: CachedPageSource,
    val generationId: String,
    val totalPages: Int,
    val sourcePageCount: Int = totalPages,
    val completedPages: Int,
    val isComplete: Boolean,
)
