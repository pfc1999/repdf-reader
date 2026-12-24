package com.repdf.app.ui

import android.app.Application
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.repdf.app.analysis.PageAnalysis
import com.repdf.app.analysis.PreparedPage
import com.repdf.app.analysis.ReaderSession
import com.repdf.app.cache.CachedPageSource
import com.repdf.app.cache.DocumentCache
import com.repdf.app.cache.ProcessingTicket
import com.repdf.app.pdf.PageBitmapSource
import com.repdf.app.pdf.PageMeta
import com.repdf.app.pdf.PdfPageSource
import com.repdf.app.render.CropLoader
import com.repdf.core.DocumentAnalyzer
import com.repdf.core.DocumentLayout
import com.repdf.core.GlyphDisplayMode
import com.repdf.core.PageContent
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.ReflowBuilder
import com.repdf.core.ReflowDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ReaderTheme(val backgroundArgb: Long, val textArgb: Long) {
    PAPER(0xFFF7F2E7, 0xFF2B2721),
    GREEN(0xFFE4EEDF, 0xFF223122),
    SEPIA(0xFFF1E2C3, 0xFF4A3826),
    NIGHT(0xFF141414, 0xFFD9D5CC),
}

fun ReaderTheme.isDark(): Boolean = this == ReaderTheme.NIGHT

data class ReaderSettings(
    val fontSizeSp: Float = 18f,
    val lineSpacing: Float = 1.65f,
    /** Size of a level-1 heading relative to body text; lower levels derive from it. */
    val headingScale: Float = 1.30f,
    val horizontalPaddingDp: Float = 20f,
    val theme: ReaderTheme = ReaderTheme.PAPER,
    val removePaperBackground: Boolean = true,
    val preprocess: PagePreprocessSettings = PagePreprocessSettings(),
    /** How scanned/OCR cut glyphs are painted; analysis/OCR input is unchanged. */
    val glyphDisplay: GlyphDisplayMode = GlyphDisplayMode.ORIGINAL_IMAGE,
)

data class ReaderUiState(
    val loading: Boolean = true,
    val donePages: Int = 0,
    val totalPages: Int = 0,
    /** Physical pages in the original PDF before any REMOVE rules; used by the rule editor. */
    val sourcePageCount: Int = 0,
    val stage: String = "",
    val error: String? = null,
    val document: ReflowDocument? = null,
    val layout: DocumentLayout? = null,
    val pageContents: List<PageContent> = emptyList(),
    val pageMetas: List<PageMeta> = emptyList(),
    val settings: ReaderSettings = ReaderSettings(),
    val debugPage: Int? = null,
    /** True while more pages are being analyzed or the final cache chunk is still being written. */
    val processing: Boolean = true,
    /** First-page analysis has not started; the full-screen preprocessing setup is shown. */
    val awaitingPreprocess: Boolean = false,
)

private data class CacheWritePage(
    val content: PageContent,
    val meta: PageMeta,
    val bitmap: Bitmap,
)

/**
 * Progressive reader pipeline:
 *   renderer/prefetch (MuPDF) -> analyzer (ML Kit + ONNX) -> cache writer (PNG/serialize/commit)
 * The channels are bounded; analysis emits the readable prefix as it grows and
 * the writer commits the first 2 / then 10-page chunks independently.
 */
class ReaderViewModel(
    application: Application,
    private val path: String,
    val documentTitle: String,
    private val cachedEntryId: String? = null,
    initialPreprocess: PagePreprocessSettings? = null,
    private val reprocessEntryId: String? = null,
    private val startInPreprocess: Boolean = false,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(
        ReaderUiState(settings = ReaderSettings(preprocess = initialPreprocess ?: PagePreprocessSettings())),
    )
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var session: ReaderSession? = null
    private var cachedSource: CachedPageSource? = null
    private var previewSource: PdfPageSource? = null
    private val setupPreviewScales = HashMap<Int, Float>()
    private var loadJob: Job? = null

    var cropLoader: CropLoader? = null
        private set

    init {
        when {
            cachedEntryId != null -> loadFromCache(cachedEntryId)
            startInPreprocess -> preparePreprocessSetup(initialPreprocess)
            reprocessEntryId != null -> loadForReprocess(reprocessEntryId)
            else -> load()
        }
    }

    /**
     * Open only a lightweight MuPDF source for the preprocessing preview. No
     * page is extracted for analysis, OCR'd, sent to the layout model or written
     * to the result cache until the user confirms this setup page.
     */
    private fun preparePreprocessSetup(initial: PagePreprocessSettings?) {
        loadJob?.cancel()
        closeSession()
        val currentSettings = _state.value.settings
        _state.value = ReaderUiState(
            settings = currentSettings.copy(preprocess = initial ?: PagePreprocessSettings()),
            loading = true,
            processing = false,
            stage = "打开文件",
        )
        loadJob = viewModelScope.launch {
            try {
                val suggested = if (initial == null && reprocessEntryId != null) {
                    withContext(Dispatchers.IO) {
                        DocumentCache.suggestedReprocessPreprocess(getApplication(), reprocessEntryId)
                    }
                } else {
                    initial
                }
                val source = withContext(Dispatchers.IO) { PdfPageSource(path) }
                previewSource = source
                _state.value = ReaderUiState(
                    settings = _state.value.settings.copy(preprocess = suggested ?: PagePreprocessSettings()),
                    loading = false,
                    processing = false,
                    totalPages = source.pageCount,
                    sourcePageCount = source.pageCount,
                    awaitingPreprocess = true,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    /** Close preview-only state when the user backs out of the initial setup page. */
    fun cancelPreprocessSetup() {
        loadJob?.cancel()
        try {
            previewSource?.close()
        } catch (_: Throwable) {
        }
        previewSource = null
        setupPreviewScales.clear()
        _state.update { it.copy(awaitingPreprocess = false, loading = false, processing = false) }
    }

    /** Fresh analysis. If the same preprocessing was interrupted, its committed prefix is resumed. */
    fun load() {
        loadJob?.cancel()
        closeSession()
        val currentSettings = _state.value.settings
        _state.value = ReaderUiState(settings = currentSettings)
        loadJob = viewModelScope.launch {
            val newSession = ReaderSession(getApplication())
            session = newSession
            try {
                val total = newSession.initialize(path, currentSettings.preprocess)
                _state.update {
                    it.copy(
                        totalPages = total,
                        sourcePageCount = newSession.originalPageSource?.pageCount ?: total,
                        stage = "准备本地缓存",
                    )
                }
                val ticket = withContext(Dispatchers.IO) {
                    DocumentCache.beginFresh(
                        getApplication(), path, documentTitle, currentSettings.preprocess, total,
                    )
                }
                val resumed = if (ticket.completedPages > 0) {
                    withContext(Dispatchers.IO) {
                        DocumentCache.readGenerationPages(getApplication(), ticket.manifestId, ticket.generationId)
                    }
                } else {
                    null
                }
                if (ticket.completedPages > 0 && (resumed == null || resumed.completedPages != ticket.completedPages)) {
                    _state.update { it.copy(loading = false, processing = false, error = "缓存断点不完整，请重试重新处理") }
                    return@launch
                }
                val source = newSession.currentPageSource ?: error("页面渲染器初始化失败")
                val pages = ArrayList<PageContent>().apply { resumed?.let { addAll(it.pageContents) } }
                val metas = ArrayList<PageMeta>().apply { resumed?.let { addAll(it.pageMetas) } }
                val loader = withContext(Dispatchers.Default) { CropLoader(source, metas) }
                cropLoader = loader
                if (resumed != null && resumed.pageContents.isNotEmpty()) {
                    publishPrefix(
                        pages.toList(), metas.toList(), total,
                        processing = true, stage = "从断点恢复 ${pages.size} 页，继续解析",
                    )
                }
                runPipeline(newSession, ticket, pages, metas, loader)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    /** Restore cached committed pages immediately; a partial primary continues in the background. */
    private fun loadFromCache(entryId: String) {
        loadJob?.cancel()
        closeSession()
        val currentSettings = _state.value.settings
        _state.value = ReaderUiState(settings = currentSettings)
        loadJob = viewModelScope.launch {
            try {
                val cached = withContext(Dispatchers.IO) { DocumentCache.load(getApplication(), entryId) }
                if (cached == null) {
                    _state.update { it.copy(loading = false, processing = false, error = "缓存不存在或已失效，请返回后重新处理") }
                    return@launch
                }
                cachedSource = cached.source
                val initialLoader = withContext(Dispatchers.Default) { CropLoader(cached.source, cached.pageMetas) }
                cropLoader = initialLoader
                _state.value = ReaderUiState(
                    loading = cached.pageMetas.isEmpty() && !cached.isComplete,
                    donePages = cached.pageMetas.size,
                    totalPages = cached.totalPages,
                    sourcePageCount = cached.sourcePageCount,
                    stage = if (cached.isComplete) "" else "从缓存恢复已就绪页面，继续解析",
                    document = cached.document.takeIf { cached.pageMetas.isNotEmpty() },
                    layout = cached.layout.takeIf { cached.pageMetas.isNotEmpty() },
                    pageContents = cached.pageContents,
                    pageMetas = cached.pageMetas,
                    settings = currentSettings.copy(preprocess = cached.preprocess),
                    processing = !cached.isComplete,
                    error = null,
                )
                if (cached.isComplete) return@launch

                val ticket = withContext(Dispatchers.IO) {
                    DocumentCache.ticketForGeneration(getApplication(), entryId, cached.generationId)
                } ?: error("缓存断点信息不存在")
                val newSession = ReaderSession(getApplication())
                session = newSession
                val total = newSession.initialize(path, cached.preprocess)
                if (total != cached.totalPages) error("缓存页数与源文件不一致")
                _state.update {
                    it.copy(sourcePageCount = newSession.originalPageSource?.pageCount ?: it.sourcePageCount)
                }
                val liveSource = newSession.currentPageSource ?: error("页面渲染器初始化失败")
                val liveLoader = withContext(Dispatchers.Default) { CropLoader(liveSource, cached.pageMetas) }
                cropLoader = liveLoader
                // Existing pages are already represented by cached metadata; now use the live source
                // for newly analyzed pages and on-demand rendering of the restored prefix.
                cachedSource = null
                cached.source.close()
                val pages = ArrayList(cached.pageContents)
                val metas = ArrayList(cached.pageMetas)
                runPipeline(newSession, ticket, pages, metas, liveLoader)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    /** Explicit single-file reprocess from the cache list; resumes a pending generation if present. */
    private fun loadForReprocess(entryId: String, overridePreprocess: PagePreprocessSettings? = null) {
        loadJob?.cancel()
        closeSession()
        val currentSettings = _state.value.settings
        _state.value = ReaderUiState(settings = currentSettings)
        loadJob = viewModelScope.launch {
            val newSession = ReaderSession(getApplication())
            session = newSession
            try {
                val ticket = withContext(Dispatchers.IO) {
                    DocumentCache.beginReprocess(getApplication(), entryId, overridePreprocess)
                }
                    ?: error("缓存条目不存在")
                val total = ticket.totalPages
                _state.update {
                    it.copy(
                        totalPages = total,
                        settings = it.settings.copy(preprocess = ticket.preprocessing),
                        stage = "准备重新处理",
                        processing = true,
                    )
                }
                val resumed = if (ticket.completedPages > 0) {
                    withContext(Dispatchers.IO) {
                        DocumentCache.readGenerationPages(getApplication(), ticket.manifestId, ticket.generationId)
                    }
                } else {
                    null
                }
                if (ticket.completedPages > 0 && (resumed == null || resumed.completedPages != ticket.completedPages)) {
                    error("缓存断点不完整，请重试")
                }
                val actualTotal = newSession.initialize(path, ticket.preprocessing)
                if (actualTotal != total) error("缓存页数与源文件不一致")
                _state.update {
                    it.copy(sourcePageCount = newSession.originalPageSource?.pageCount ?: total)
                }
                val source = newSession.currentPageSource ?: error("页面渲染器初始化失败")
                val pages = ArrayList<PageContent>().apply { resumed?.let { addAll(it.pageContents) } }
                val metas = ArrayList<PageMeta>().apply { resumed?.let { addAll(it.pageMetas) } }
                val loader = withContext(Dispatchers.Default) { CropLoader(source, metas) }
                cropLoader = loader
                if (pages.isNotEmpty()) {
                    publishPrefix(
                        pages.toList(), metas.toList(), total,
                        processing = true, stage = "从缓存恢复重新处理进度，继续解析",
                    )
                }
                runPipeline(newSession, ticket, pages, metas, loader)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                fail(t)
            }
        }
    }

    private suspend fun publishPrefix(
        pages: List<PageContent>,
        metas: List<PageMeta>,
        total: Int,
        processing: Boolean,
        stage: String,
    ) {
        val (layout, document) = withContext(Dispatchers.Default) {
            val analyzed = DocumentAnalyzer.analyze(pages)
            analyzed to ReflowBuilder.build(analyzed)
        }
        cropLoader?.updateMetas(metas)
        _state.update {
            it.copy(
                loading = false,
                processing = processing,
                stage = stage,
                error = null,
                document = document,
                layout = layout,
                pageContents = ArrayList(pages),
                pageMetas = ArrayList(metas),
                donePages = metas.size,
                totalPages = total,
            )
        }
        Log.d("RepdfProgress", "published ${metas.size}/$total processing=$processing stage=$stage")
    }

    /**
     * Run the bounded three-stage pipeline for pages [ProcessingTicket.completedPages]..total.
     * Buffers: one prefetched rendered page, two analyzed pages waiting for the writer.
     */
    private suspend fun runPipeline(
        newSession: ReaderSession,
        ticket: ProcessingTicket,
        pages: ArrayList<PageContent>,
        metas: ArrayList<PageMeta>,
        loader: CropLoader,
    ) {
        val total = ticket.totalPages
        val startPage = ticket.completedPages
        var lastPublished = metas.size
        var cacheHealthy = true
        try {
            coroutineScope {
                val writeChannel = Channel<CacheWritePage>(capacity = 2)
                val writer = DocumentCache.CacheChunkWriter(getApplication(), ticket)
                val writerJob = launch(Dispatchers.IO) {
                    try {
                        for (item in writeChannel) {
                            if (cacheHealthy) {
                                val ok = writer.appendPage(item.content, item.meta, item.bitmap)
                                if (!ok) cacheHealthy = false
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (t: Throwable) {
                        cacheHealthy = false
                        Log.w("RepdfCache", "cache writer failed; reading continues", t)
                    } finally {
                        withContext(NonCancellable + Dispatchers.IO) {
                            try {
                                writer.flushPartial()
                            } catch (t: Throwable) {
                                Log.w("RepdfCache", "cache flush failed", t)
                            }
                        }
                    }
                }
                val prefetch = Channel<PreparedPage>(capacity = 1)
                val rendererJob = launch(Dispatchers.IO) {
                    try {
                        for (index in startPage until total) {
                            ensureActive()
                            val prepared = newSession.preparePage(index)
                            prefetch.send(prepared)
                        }
                    } finally {
                        prefetch.close()
                    }
                }
                try {
                    for (prepared in prefetch) {
                        currentCoroutineContext().ensureActive()
                        _state.update {
                            it.copy(
                                totalPages = total,
                                stage = "OCR / 版面分析：第 ${prepared.pageIndex + 1} / $total 页",
                            )
                        }
                        val analyzed: PageAnalysis = newSession.analyzePrepared(prepared)
                        pages.add(analyzed.content)
                        metas.add(analyzed.meta)
                        val ready = metas.size
                        loader.updateMetas(metas)
                        _state.update {
                            it.copy(
                                donePages = ready,
                                totalPages = total,
                                stage = "已解析第 $ready / $total 页，继续处理后续页面",
                            )
                        }
                        val shouldPublish = lastPublished == 0 || ready - lastPublished >= 2 || ready == total
                        if (shouldPublish) {
                            publishPrefix(
                                pages.toList(), metas.toList(), total,
                                processing = true,
                                stage = if (ready < total) "后台继续解析 $ready / $total 页" else "正在写入本地缓存",
                            )
                            lastPublished = ready
                        }
                        writeChannel.send(CacheWritePage(analyzed.content, analyzed.meta, prepared.bitmap))
                    }
                    rendererJob.join()
                } finally {
                    prefetch.cancel()
                    rendererJob.cancel()
                    writeChannel.close()
                    withContext(NonCancellable) { writerJob.join() }
                }
            }
            newSession.closeAnalysisEngines()
            currentCoroutineContext().ensureActive()
            if (lastPublished != total && metas.size == total) {
                publishPrefix(
                    pages.toList(), metas.toList(), total,
                    processing = true, stage = "正在写入本地缓存",
                )
            }
            _state.update {
                it.copy(
                    loading = false,
                    processing = false,
                    stage = "",
                    donePages = total,
                    totalPages = total,
                    error = null,
                )
            }
            Log.d("RepdfProgress", "reader ready pages=$total cacheHealthy=$cacheHealthy")
        } finally {
            newSession.closeAnalysisEngines()
        }
    }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        _state.update { it.copy(settings = transform(it.settings)) }
    }

    fun applyPreprocess(settings: PagePreprocessSettings) {
        val wasSetup = _state.value.awaitingPreprocess
        _state.update {
            it.copy(
                settings = it.settings.copy(preprocess = settings),
                awaitingPreprocess = false,
                loading = if (wasSetup) true else it.loading,
            )
        }
        if (wasSetup && reprocessEntryId != null) {
            loadForReprocess(reprocessEntryId, settings)
        } else {
            load()
        }
    }

    /** Preview uses the original render plus the same bitmap processor as the actual pipeline. */
    suspend fun previewProcessed(pageIndex: Int, settings: PagePreprocessSettings): ImageBitmap? {
        // Rule editing always uses original PDF page numbers, before REMOVE
        // mapping. Never feed a logical kept-page index to the preview source.
        val source: PdfPageSource = session?.originalPageSource
            ?: cachedSource?.originalPageSource()
            ?: previewSource
            ?: return null
        return try {
            val scale = previewScale(source, pageIndex) ?: return null
            withContext(Dispatchers.Default) {
                source.renderPreview(pageIndex, scale, settings).asImageBitmap()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun previewScale(source: PageBitmapSource, pageIndex: Int): Float? {
        if (source !is PdfPageSource) return null
        synchronized(setupPreviewScales) { setupPreviewScales[pageIndex] }?.let { return it }
        val extracted = source.extractPage(pageIndex)
        val scale = source.analysisScale(extracted.width, extracted.height)
        synchronized(setupPreviewScales) { setupPreviewScales[pageIndex] = scale }
        return scale
    }

    fun openDebug(pageIndex: Int = 0) {
        val total = _state.value.pageMetas.size
        if (total == 0) return
        _state.update { it.copy(debugPage = pageIndex.coerceIn(0, total - 1)) }
    }

    fun setDebugPage(pageIndex: Int) {
        val total = _state.value.pageMetas.size
        if (total == 0) return
        _state.update { it.copy(debugPage = pageIndex.coerceIn(0, total - 1)) }
    }

    fun closeDebug() {
        _state.update { it.copy(debugPage = null) }
    }

    private fun fail(t: Throwable) {
        Log.w("RepdfReader", "reader pipeline failed: ${t.message}", t)
        _state.update {
            it.copy(
                loading = false,
                processing = false,
                awaitingPreprocess = false,
                error = t.message ?: t.javaClass.simpleName,
            )
        }
    }

    private fun closeSession() {
        cropLoader = null
        try {
            cachedSource?.close()
        } catch (_: Exception) {
        }
        cachedSource = null
        try {
            previewSource?.close()
        } catch (_: Exception) {
        }
        previewSource = null
        setupPreviewScales.clear()
        try {
            session?.close()
        } catch (_: Exception) {
        }
        session = null
    }

    override fun onCleared() {
        loadJob?.cancel()
        closeSession()
        super.onCleared()
    }
}
