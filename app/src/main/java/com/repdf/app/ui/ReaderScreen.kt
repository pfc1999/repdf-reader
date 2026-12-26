package com.repdf.app.ui

import android.app.Application
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.repdf.app.render.CropLoader
import com.repdf.app.render.TokenCrop
import com.repdf.core.FlowToken
import com.repdf.core.NativeBlockContent
import com.repdf.core.OcrToken
import com.repdf.core.ReflowBlock
import com.repdf.core.ReflowBlockType
import com.repdf.core.ReflowContent
import com.repdf.core.ReflowDocument
import com.repdf.core.ReflowItem
import com.repdf.core.ScannedBlockContent
import com.repdf.core.TextAlignment
import com.repdf.core.TokenFlowEngine
import com.repdf.core.CropBlockContent
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.GlyphDisplayMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
fun ReaderRoute(
    path: String,
    title: String,
    onBack: () -> Unit,
    cachedEntryId: String? = null,
    reprocessEntryId: String? = null,
    initialPreprocess: PagePreprocessSettings? = null,
    sessionKey: String? = null,
) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: ReaderViewModel = viewModel(
        key = sessionKey ?: "$path|${cachedEntryId.orEmpty()}|${reprocessEntryId.orEmpty()}|${initialPreprocess?.hashCode() ?: 0}",
        factory = viewModelFactory {
            initializer {
                ReaderViewModel(
                    application = application,
                    path = path,
                    documentTitle = title,
                    cachedEntryId = cachedEntryId,
                    initialPreprocess = initialPreprocess,
                    reprocessEntryId = reprocessEntryId,
                    startInPreprocess = cachedEntryId == null,
                )
            }
        },
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler {
        when {
            state.awaitingPreprocess -> {
                viewModel.cancelPreprocessSetup()
                onBack()
            }
            state.debugPage != null -> viewModel.closeDebug()
            else -> onBack()
        }
    }
    ReaderScreen(
        state = state,
        title = title,
        cropLoader = viewModel.cropLoader,
        onBack = onBack,
        onUpdateSettings = viewModel::updateSettings,
        onOpenDebug = viewModel::openDebug,
        onCloseDebug = viewModel::closeDebug,
        onSetDebugPage = viewModel::setDebugPage,
        onApplyPreprocess = viewModel::applyPreprocess,
        onPreviewProcessed = viewModel::previewProcessed,
        onCancelPreprocessSetup = viewModel::cancelPreprocessSetup,
        onRetry = viewModel::load,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReaderScreen(
    state: ReaderUiState,
    title: String,
    cropLoader: CropLoader?,
    onBack: () -> Unit,
    onUpdateSettings: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onOpenDebug: (Int) -> Unit,
    onCloseDebug: () -> Unit,
    onSetDebugPage: (Int) -> Unit,
    onApplyPreprocess: (PagePreprocessSettings) -> Unit,
    onPreviewProcessed: suspend (Int, PagePreprocessSettings) -> ImageBitmap?,
    onCancelPreprocessSetup: () -> Unit,
    onRetry: () -> Unit,
) {
    var showSettings by remember { mutableStateOf(false) }
    var showPreprocess by remember { mutableStateOf(false) }
    val eInk = LocalEInkMode.current
    val background = if (eInk) Color.White else Color(state.settings.theme.backgroundArgb)
    val foreground = if (eInk) Color.Black else Color(state.settings.theme.textArgb)
    val inDebug = state.debugPage != null

    val setupMode = state.awaitingPreprocess
    if (showPreprocess || setupMode) {
        PreprocessScreen(
            initialSettings = state.settings.preprocess,
            pageCount = state.sourcePageCount.coerceAtLeast(state.totalPages).coerceAtLeast(1),
            onCancel = {
                if (setupMode) {
                    onCancelPreprocessSetup()
                    onBack()
                } else {
                    showPreprocess = false
                }
            },
            onApply = { settings ->
                showPreprocess = false
                onApplyPreprocess(settings)
            },
            onPreview = onPreviewProcessed,
            applyLabel = if (setupMode) "应用并开始解析" else "应用并重新解析",
        )
        return
    }

    Scaffold(
        containerColor = background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = if (inDebug) "调试图层 · 第 ${(state.debugPage ?: 0) + 1} 页" else title,
                        maxLines = 1,
                        fontSize = 17.sp,
                    )
                },
                navigationIcon = {
                    TopAction("返回", foreground, onBack)
                },
                actions = {
                    if (state.document != null) {
                        if (inDebug) {
                            TopAction("回到重排", foreground, onCloseDebug)
                        } else {
                            TopAction("调试图层", foreground) { onOpenDebug(0) }
                            TopAction("Aa 设置", foreground) { showSettings = true }
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    titleContentColor = foreground,
                    navigationIconContentColor = foreground,
                    actionIconContentColor = foreground,
                ),
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .background(background),
        ) {
            val document = state.document
            when {
                state.error != null -> ErrorView(state.error, onRetry, onBack, foreground)
                state.loading -> LoadingView(state)
                !state.processing && state.totalPages == 0 && document == null -> EmptyDocumentView(
                    foreground = foreground,
                    onOpenPreprocess = { showPreprocess = true },
                )
                inDebug && state.layout != null && cropLoader != null -> DebugOverlay(
                    state = state,
                    cropLoader = cropLoader,
                    onSetPage = onSetDebugPage,
                )
                document != null && cropLoader != null -> ReflowReader(
                    state = state,
                    document = document,
                    cropLoader = cropLoader,
                )
                else -> LoadingView(state)
            }
        }
    }

    if (showSettings) {
        SettingsDialog(
            settings = state.settings,
            preprocessEnabled = !state.processing,
            onUpdate = onUpdateSettings,
            onOpenPreprocess = {
                showSettings = false
                showPreprocess = true
            },
            onDismiss = { showSettings = false },
        )
    }
}

@Composable
private fun EmptyDocumentView(
    foreground: Color,
    onOpenPreprocess: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("所有页面已被移除", color = foreground, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(12.dp))
        Text(
            "当前预处理规则移除了原 PDF 的全部页面，因此没有可排版或展示的内容。缓存已按 0 页完成，不会运行 OCR。",
            color = foreground.copy(alpha = 0.7f),
            fontSize = 14.sp,
            lineHeight = 22.sp,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        OutlinedButton(onClick = onOpenPreprocess) {
            Text("调整移除规则")
        }
    }
}

@Composable
private fun TopAction(text: String, color: Color, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        colors = ButtonDefaults.textButtonColors(contentColor = color),
    ) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun LoadingView(state: ReaderUiState) {
    val eInk = LocalEInkMode.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (eInk) {
            Text("正在载入…", fontSize = 17.sp, fontWeight = FontWeight.Medium, color = Color.Black)
        } else {
            CircularProgressIndicator()
        }
        Spacer(Modifier.height(20.dp))
        Text("正在分析文档…", fontSize = 17.sp, fontWeight = FontWeight.Medium)
        if (state.totalPages > 0) {
            Spacer(Modifier.height(8.dp))
            Text(
                "第 ${state.donePages.coerceAtMost(state.totalPages)} / ${state.totalPages} 页 · ${state.stage}",
                fontSize = 13.sp,
                color = Color(0xFF6B5A45),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "进度 ${(100 * state.donePages / state.totalPages).coerceIn(0, 100)}%",
                fontSize = 12.sp,
                color = Color(0xFF8A7C68),
            )
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "OCR、版面分析与重排全部在设备上完成，无需联网。",
            fontSize = 12.sp,
            color = Color(0xFF8A7C68),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ErrorView(message: String, onRetry: () -> Unit, onBack: () -> Unit, color: Color) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("打开或解析失败", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = color)
        Spacer(Modifier.height(10.dp))
        Text(message, fontSize = 13.sp, color = color.copy(alpha = 0.75f), textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = onBack) { Text("返回首页") }
            TextButton(onClick = onRetry) { Text("重试") }
        }
    }
}

@Composable
private fun ReflowReader(
    state: ReaderUiState,
    document: ReflowDocument,
    cropLoader: CropLoader,
) {
    val settings = state.settings
    val eInk = LocalEInkMode.current
    val background = if (eInk) Color.White else Color(settings.theme.backgroundArgb)
    val foreground = if (eInk) Color.Black else Color(settings.theme.textArgb)
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var showJump by remember { mutableStateOf(false) }
    val totalPages = state.totalPages.coerceAtLeast(document.pageCount).coerceAtLeast(1)
    val itemPages = remember(document) {
        document.items.map { item ->
            item.blocks.minOfOrNull { it.pageIndex + 1 } ?: 1
        }
    }
    val currentPage by remember(listState, itemPages, totalPages) {
        derivedStateOf {
            val index = listState.firstVisibleItemIndex
            if (index >= itemPages.size) totalPages else itemPages.getOrNull(index) ?: totalPages
        }
    }

    fun jumpToPage(requested: Int) {
        val target = requested.coerceIn(1, totalPages)
        val itemIndex = itemPages.indexOfFirst { it >= target }
        val destination = if (itemIndex < 0) (document.items.size - 1).coerceAtLeast(0) else itemIndex
        scope.launch {
            if (document.items.isNotEmpty()) listState.scrollToItem(destination)
        }
        showJump = false
    }

    Box(Modifier.fillMaxSize().background(background)) {
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .background(background),
            contentPadding = PaddingValues(
                start = settings.horizontalPaddingDp.dp,
                end = settings.horizontalPaddingDp.dp,
                top = 18.dp,
                bottom = 86.dp,
            ),
        ) {
            items(document.items, key = { it.id }) { item ->
                ReflowItemView(item, settings, cropLoader, foreground)
            }
            item(key = "repdf-footer") {
                Text(
                    text = if (state.processing) {
                        "— 已显示前 ${state.donePages.coerceAtMost(totalPages)} / $totalPages 页，后续页面继续解析中 —"
                    } else {
                        "— 全文完 —"
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 26.dp),
                    textAlign = TextAlign.Center,
                    fontSize = 12.sp,
                    color = foreground.copy(alpha = 0.45f),
                )
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(background)
                .padding(horizontal = 18.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "第 $currentPage / $totalPages 页",
                    color = foreground,
                    fontSize = 13.sp,
                )
                if (state.processing) {
                    Text(
                        "已就绪 ${state.donePages.coerceAtMost(totalPages)} / $totalPages 页 · 后台继续解析",
                        color = foreground.copy(alpha = 0.68f),
                        fontSize = 11.sp,
                    )
                }
            }
            TextButton(onClick = { showJump = true }) {
                Text("跳转页码", color = foreground, fontSize = 13.sp)
            }
        }
    }
    if (showJump) {
        PageJumpDialog(
                totalPages = totalPages,
                initialPage = currentPage,
                readyPages = state.donePages.coerceAtMost(totalPages),
            onDismiss = { showJump = false },
            onJump = ::jumpToPage,
        )
    }
}

@Composable
private fun ReflowItemView(
    item: ReflowItem,
    settings: ReaderSettings,
    cropLoader: CropLoader,
    foreground: Color,
) {
    if (item.keepTogether) {
        Column(Modifier.fillMaxWidth()) {
            item.blocks.forEach { block -> BlockView(block, settings, cropLoader, foreground) }
        }
    } else {
        item.blocks.forEach { block -> BlockView(block, settings, cropLoader, foreground) }
    }
}

@Composable
private fun BlockView(
    block: ReflowBlock,
    settings: ReaderSettings,
    cropLoader: CropLoader,
    foreground: Color,
) {
    val density = LocalDensity.current
    val baseSp = settings.fontSizeSp
    val isHeading = block.kind == ReflowBlockType.HEADING
    val isCaption = block.kind == ReflowBlockType.CAPTION
    val isAtomic = block.kind == ReflowBlockType.FIGURE || block.kind == ReflowBlockType.TABLE || block.kind == ReflowBlockType.FORMULA
    val titleRatio = settings.headingScale.coerceIn(1.0f, 2.0f)
    val headingScale = when (block.headingLevel ?: 3) {
        1 -> titleRatio
        2 -> 1f + (titleRatio - 1f) * 0.62f
        3 -> 1f + (titleRatio - 1f) * 0.34f
        else -> 1f + (titleRatio - 1f) * 0.25f
    }
    val sizeSp = when {
        isHeading -> baseSp * headingScale
        isCaption -> baseSp * 0.86f
        else -> baseSp
    }
    val topEm = when {
        isHeading -> max(block.spaceBeforeEm, 0.85f)
        isCaption -> 0.3f
        isAtomic -> 0.6f
        else -> max(block.spaceBeforeEm, 0.1f)
    }
    val bottomEm = when {
        isHeading -> 0.35f
        isCaption -> 0.75f
        isAtomic -> 0.6f
        block.kind == ReflowBlockType.PARAGRAPH || block.kind == ReflowBlockType.LIST -> 0.05f
        else -> 0.15f
    }
    val textColor = if (isCaption) foreground.copy(alpha = 0.72f) else foreground

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = with(density) { (baseSp * topEm).sp.toDp() },
                bottom = with(density) { (baseSp * bottomEm).sp.toDp() },
            ),
    ) {
        if (isAtomic) {
            CropBlockView(block, settings, cropLoader)
        } else {
            when (val content = block.content) {
                is NativeBlockContent -> NativeBlockText(block, content, sizeSp, settings, textColor, isHeading)
                is ScannedBlockContent -> OcrFlowText(block, content, sizeSp, settings, cropLoader, textColor)
                is CropBlockContent -> CropBlockView(block, settings, cropLoader)
            }
        }
    }
}

@Composable
private fun NativeBlockText(
    block: ReflowBlock,
    content: NativeBlockContent,
    sizeSp: Float,
    settings: ReaderSettings,
    color: Color,
    isHeading: Boolean,
) {
    val annotated = buildAnnotatedString {
        for (run in content.runs) {
            val style = SpanStyle(
                fontSize = (sizeSp * run.fontSizeEm).sp,
                fontWeight = if (isHeading || run.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (run.italic) FontStyle.Italic else FontStyle.Normal,
                fontFamily = if (run.monospace) FontFamily.Monospace else null,
            )
            withStyle(style) { append(run.text) }
        }
    }
    val textAlign = when (block.alignment) {
        TextAlignment.START -> TextAlign.Start
        TextAlignment.CENTER -> TextAlign.Center
        TextAlignment.END -> TextAlign.End
        TextAlignment.JUSTIFY -> TextAlign.Justify
    }
    Text(
        text = annotated,
        color = color,
        fontSize = sizeSp.sp,
        lineHeight = (sizeSp * settings.lineSpacing).sp,
        textAlign = textAlign,
        style = TextStyle(
            textIndent = TextIndent(
                firstLine = (block.firstLineIndentEm * sizeSp).sp,
                restLine = (block.hangingIndentEm * sizeSp).sp,
            ),
        ),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CropBlockView(
    block: ReflowBlock,
    settings: ReaderSettings,
    cropLoader: CropLoader,
) {
    val content = block.content as? CropBlockContent ?: return
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val availableDp = maxWidth.value
        val naturalDp = content.widthPt * 1.6f
        val minDp = if (block.kind == ReflowBlockType.FORMULA) 140f else 0f
        val desiredDp = min(availableDp, max(naturalDp, minDp))
        val loadWidthPx = with(density) { desiredDp.dp.toPx() } * 1.5f
        val image by produceState<ImageBitmap?>(initialValue = null, block.id, desiredDp) {
            value = withContext(Dispatchers.Default) {
                cropLoader.loadCropImage(block.pageIndex, content.crop, loadWidthPx)
            }
        }
        val aspect = (content.widthPt / max(1f, content.heightPt)).coerceAtLeast(0.05f)
        if (image != null) {
            Image(
                bitmap = image!!,
                contentDescription = block.kind.name,
                modifier = Modifier.width(desiredDp.dp),
                contentScale = ContentScale.FillWidth,
            )
        } else {
            Box(
                modifier = Modifier
                    .width(desiredDp.dp)
                    .aspectRatio(aspect)
                    .background(Color.Gray.copy(alpha = 0.10f)),
            )
        }
    }
}

@Composable
private fun OcrFlowText(
    block: ReflowBlock,
    content: ScannedBlockContent,
    sizeSp: Float,
    settings: ReaderSettings,
    cropLoader: CropLoader,
    color: Color,
) {
    val removePaper = settings.removePaperBackground || settings.theme.isDark()
    val invert = settings.theme.isDark()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val glyphPx = with(density) { sizeSp.sp.toPx() }
        val lineHeightPx = max(1f, glyphPx * settings.lineSpacing)
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val crops by produceState<List<TokenCrop?>?>(
            initialValue = null,
            block.id,
            removePaper,
            invert,
            settings.glyphDisplay,
            settings.preprocess.binarization.threshold,
            settings.preprocess.binarization.minSpecklePixels,
        ) {
            value = withContext(Dispatchers.Default) {
                cropLoader.loadTokenCrops(
                    content.tokens,
                    removePaper = removePaper,
                    invert = invert,
                    displayMode = settings.glyphDisplay,
                    binarization = settings.preprocess.binarization,
                )
            }
        }
        val firstIndentPx = glyphPx * block.firstLineIndentEm
        val restIndentPx = glyphPx * block.hangingIndentEm
        val flowTokens = remember(crops, glyphPx, maxWidthPx) {
            buildFlowTokens(content.tokens, crops, glyphPx, maxWidthPx)
        }
        val layout = remember(flowTokens, maxWidthPx, lineHeightPx, firstIndentPx, restIndentPx, block.alignment) {
            TokenFlowEngine.layout(
                tokens = flowTokens,
                maxWidthPx = maxWidthPx,
                lineHeightPx = lineHeightPx,
                firstLineIndentPx = firstIndentPx,
                restLineIndentPx = restIndentPx,
                alignment = block.alignment,
            )
        }
        if (crops == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { (lineHeightPx * 1.15f).toDp() }),
            )
        } else {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { layout.heightPx.toDp() }),
            ) {
                val loaded = crops ?: return@Canvas
                for (placed in layout.placed) {
                    val token = content.tokens.getOrNull(placed.index) ?: continue
                    if (token.isWhitespace) continue
                    val crop = loaded.getOrNull(placed.index) ?: continue
                    val flowToken = flowTokens.getOrNull(placed.index) ?: continue
                    val targetWidth = max(1, flowToken.widthPx.roundToInt())
                    val targetHeight = max(1, flowToken.heightPx.roundToInt())
                    drawImage(
                        image = crop.image,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(crop.image.width, crop.image.height),
                        dstOffset = IntOffset(placed.x.roundToInt(), placed.y.roundToInt()),
                        dstSize = IntSize(targetWidth, targetHeight),
                        filterQuality = FilterQuality.High,
                    )
                }
            }
        }
    }
}

private fun buildFlowTokens(
    tokens: List<OcrToken>,
    crops: List<TokenCrop?>?,
    glyphPx: Float,
    maxWidthPx: Float,
): List<FlowToken> {
    val result = ArrayList<FlowToken>(tokens.size)
    for ((index, token) in tokens.withIndex()) {
        if (token.isWhitespace) {
            result.add(
                FlowToken(
                    text = " ",
                    widthPx = glyphPx * 0.30f,
                    isSpace = true,
                    canBreakBefore = false,
                ),
            )
            continue
        }
        val crop = crops?.getOrNull(index)
        if (crop == null) {
            result.add(
                FlowToken(
                    text = token.text,
                    widthPx = max(1f, glyphPx * 0.6f),
                    heightPx = glyphPx,
                    canBreakBefore = token.canBreakBefore,
                ),
            )
        } else {
            val factor = glyphPx / max(1f, token.lineHeight)
            val naturalWidth = max(1f, crop.image.width * factor / crop.renderScale)
            val naturalHeight = crop.image.height * factor / crop.renderScale
            // Rare unbreakable runs (URLs, equations or a phrase ML Kit returns
            // as one element) must not paint outside the canvas. Scale only an
            // individually oversized token down to the available width.
            val fit = if (maxWidthPx > 0f && naturalWidth > maxWidthPx) maxWidthPx / naturalWidth else 1f
            val topOffsetPx = ((token.crop?.top ?: token.lineTop) - token.lineTop) * factor * fit
            result.add(
                FlowToken(
                    text = token.text,
                    widthPx = naturalWidth * fit,
                    heightPx = naturalHeight * fit,
                    topOffsetPx = topOffsetPx,
                    canBreakBefore = token.canBreakBefore,
                ),
            )
        }
    }
    return result
}

@Composable
private fun SettingsDialog(
    settings: ReaderSettings,
    preprocessEnabled: Boolean,
    onUpdate: ((ReaderSettings) -> ReaderSettings) -> Unit,
    onOpenPreprocess: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("阅读设置", fontSize = 18.sp) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenPreprocess,
                    enabled = preprocessEnabled,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
            if (preprocessEnabled) "页面预处理：裁切 / 旋转 / 移除页面 / 二值化 / 标准PDF来源"
                        else "页面预处理（等待当前文档解析完成）",
                        fontSize = 13.sp,
                    )
                }
                Text("字号 ${settings.fontSizeSp.roundToInt()} sp", fontSize = 14.sp)
                Slider(
                    value = settings.fontSizeSp,
                    onValueChange = { value -> onUpdate { it.copy(fontSizeSp = value) } },
                    valueRange = 13f..30f,
                    steps = 16,
                )
                Text(
                    "行距 ${String.format(Locale.US, "%.2f", settings.lineSpacing)}",
                    fontSize = 14.sp,
                )
                Slider(
                    value = settings.lineSpacing,
                    onValueChange = { value -> onUpdate { it.copy(lineSpacing = value) } },
                    valueRange = 1.2f..2.2f,
                    steps = 9,
                )
                Text(
                    "标题/正文比例 ${String.format(Locale.US, "%.2f", settings.headingScale)}×",
                    fontSize = 14.sp,
                )
                Slider(
                    value = settings.headingScale.coerceIn(1f, 2f),
                    onValueChange = { value -> onUpdate { it.copy(headingScale = value) } },
                    valueRange = 1f..2f,
                    steps = 19,
                )
                Text("阅读背景", fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ReaderTheme.entries.forEach { theme ->
                        FilterChip(
                            selected = settings.theme == theme,
                            onClick = { onUpdate { it.copy(theme = theme) } },
                            label = { Text(themeLabel(theme), fontSize = 12.sp) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("扫描件去纸底", fontSize = 14.sp)
                        Text(
                            "去除纸张灰底与背面透印（夜间模式自动开启）",
                            fontSize = 11.sp,
                            color = Color(0xFF8A7C68),
                        )
                    }
                    Switch(
                        checked = settings.removePaperBackground,
                        onCheckedChange = { value -> onUpdate { it.copy(removePaperBackground = value) } },
                    )
                }
                Text("OCR 切字显示", fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    GlyphDisplayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.glyphDisplay == mode,
                            onClick = { onUpdate { it.copy(glyphDisplay = mode) } },
                            label = {
                                Text(
                                    if (mode == GlyphDisplayMode.BINARY) "二值化" else "原始图像",
                                    fontSize = 12.sp,
                                )
                            },
                        )
                    }
                }
                Text(
                    "仅改变扫描/OCR 切割字符的显示来源，不改变 OCR 输入，也不会重新解析。二值化使用预处理中的阈值和最小污点面积；原生矢量文字不受此项影响。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = Color(0xFF8A7C68),
                )
            }
        },
    )
}

private fun themeLabel(theme: ReaderTheme): String = when (theme) {
    ReaderTheme.PAPER -> "纸白"
    ReaderTheme.GREEN -> "护眼绿"
    ReaderTheme.SEPIA -> "羊皮纸"
    ReaderTheme.NIGHT -> "夜间黑"
}
