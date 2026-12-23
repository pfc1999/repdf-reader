package com.repdf.app.ui

import android.app.Application
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.repdf.app.analysis.ReaderSession
import com.repdf.app.pdf.PageMeta
import com.repdf.app.render.CropLoader
import com.repdf.core.DocumentLayout
import com.repdf.core.PageContent
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.ReflowDocument
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
)

data class ReaderUiState(
    val loading: Boolean = true,
    val donePages: Int = 0,
    val totalPages: Int = 0,
    val stage: String = "",
    val error: String? = null,
    val document: ReflowDocument? = null,
    val layout: DocumentLayout? = null,
    val pageContents: List<PageContent> = emptyList(),
    val pageMetas: List<PageMeta> = emptyList(),
    val settings: ReaderSettings = ReaderSettings(),
    val debugPage: Int? = null,
)

class ReaderViewModel(
    application: Application,
    private val path: String,
    val documentTitle: String,
) : AndroidViewModel(application) {

    private val _state = MutableStateFlow(ReaderUiState())
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var session: ReaderSession? = null
    private var loadJob: Job? = null

    var cropLoader: CropLoader? = null
        private set

    init {
        load()
    }

    fun load() {
        loadJob?.cancel()
        closeSession()
        val currentSettings = _state.value.settings
        _state.update {
            ReaderUiState(settings = currentSettings)
        }
        loadJob = viewModelScope.launch {
            val newSession = ReaderSession(getApplication())
            session = newSession
            try {
                val result = newSession.analyze(path, currentSettings.preprocess) { done, total, stage ->
                    _state.update { it.copy(donePages = done, totalPages = total, stage = stage) }
                }
                val source = newSession.currentPageSource
                if (source == null) {
                    _state.update { it.copy(loading = false, error = "页面渲染器初始化失败") }
                    return@launch
                }
                val loader = withContext(Dispatchers.Default) {
                    CropLoader(source, result.pageMetas)
                }
                cropLoader = loader
                _state.update {
                    it.copy(
                        loading = false,
                        document = result.document,
                        layout = result.layout,
                        pageContents = result.pageContents,
                        pageMetas = result.pageMetas,
                        donePages = result.pageMetas.size,
                        totalPages = result.pageMetas.size,
                        error = null,
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                _state.update {
                    it.copy(loading = false, error = t.message ?: t.javaClass.simpleName)
                }
            }
        }
    }

    fun updateSettings(transform: (ReaderSettings) -> ReaderSettings) {
        _state.update { it.copy(settings = transform(it.settings)) }
    }

    fun applyPreprocess(settings: PagePreprocessSettings) {
        _state.update { it.copy(settings = it.settings.copy(preprocess = settings)) }
        load()
    }

    /** Preview uses the original render plus the same bitmap processor as the actual pipeline. */
    suspend fun previewProcessed(pageIndex: Int, settings: PagePreprocessSettings): ImageBitmap? {
        val source = session?.currentPageSource ?: return null
        val meta = _state.value.pageMetas.getOrNull(pageIndex) ?: return null
        return try {
            withContext(Dispatchers.Default) {
                source.renderPreview(pageIndex, meta.analysisScale, settings).asImageBitmap()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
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

    private fun closeSession() {
        cropLoader = null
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
