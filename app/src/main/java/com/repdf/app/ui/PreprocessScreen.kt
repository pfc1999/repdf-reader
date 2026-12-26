package com.repdf.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.repdf.core.BinarizationConfig
import com.repdf.core.CropMargins
import com.repdf.core.PageProcessPlan
import com.repdf.core.PagePreprocessSettings
import com.repdf.core.PageRangeRule
import com.repdf.core.PageRangeAction
import com.repdf.core.PageScope
import com.repdf.core.StandardPdfMode
import com.repdf.core.RotationCorrection
import com.repdf.core.RotationCorrectionMode
import com.repdf.core.planFor
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val preprocessMuted = Color(0xFF6B5A45)

/**
 * Full-screen editor for per-page crop rules and optional binarization.
 * The preview calls the same [com.repdf.app.render.PageImageProcessor] as the
 * analyzer, so what is shown here is the bitmap that will be OCR'd.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PreprocessScreen(
    initialSettings: PagePreprocessSettings,
    pageCount: Int,
    onCancel: () -> Unit,
    onApply: (PagePreprocessSettings) -> Unit,
    onPreview: suspend (Int, PagePreprocessSettings) -> ImageBitmap?,
    applyLabel: String = "应用并重新解析",
) {
    val total = pageCount.coerceAtLeast(1)
    val eInk = LocalEInkMode.current
    val paper = if (eInk) Color.White else Color(0xFFF7F2E7)
    val card = if (eInk) Color.White else Color(0xFFFDF9F1)
    var draft by remember { mutableStateOf(initialSettings) }
    var nextRuleId by remember {
        mutableStateOf((initialSettings.rules.maxOfOrNull { it.id } ?: 0L) + 1L)
    }
    var previewPage by remember {
        mutableStateOf(
            (initialSettings.rules.firstOrNull()?.let { it.startPage.coerceIn(1, total) } ?: 1),
        )
    }
    var showPreviewJump by remember { mutableStateOf(false) }
    BackHandler(onBack = onCancel)

    val previewRemoved = remember(draft, previewPage) { draft.planFor(previewPage)?.removePage == true }
    val previewState by produceState<Pair<Boolean, ImageBitmap?>>(
        initialValue = false to null,
        previewPage,
        draft,
    ) {
        value = false to null
        if (previewRemoved) {
            value = true to null
            return@produceState
        }
        delay(140)
        value = true to onPreview(previewPage - 1, draft)
    }
    val selectedPlan = remember(draft, previewPage) { draft.planFor(previewPage) }
    val selectedRuleIndex = selectedPlan?.ruleId?.let { id -> draft.rules.indexOfFirst { it.id == id } } ?: -1

    Scaffold(
        containerColor = paper,
        topBar = {
            TopAppBar(
                title = { Text("页面预处理", fontSize = 18.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = onCancel) { Text("取消") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = paper,
                    titleContentColor = if (eInk) Color.Black else Color(0xFF2B2721),
                    navigationIconContentColor = if (eInk) Color.Black else Color(0xFF2B2721),
                ),
            )
        },
        bottomBar = {
            Surface(
                color = card,
                tonalElevation = if (eInk) 0.dp else 3.dp,
                modifier = Modifier.navigationBarsPadding(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f)) { Text("取消") }
                    Button(onClick = { onApply(draft) }, modifier = Modifier.weight(1.6f)) {
                Text(applyLabel)
                    }
                }
            }
        },
    ) { padding ->
        Column(
            modifier = Modifier.padding(padding).fillMaxSize().background(paper),
        ) {
            PreviewPanel(
                image = previewState.second,
                ready = previewState.first,
                page = previewPage,
                total = total,
                plan = selectedPlan,
                removed = previewRemoved,
                standardPdfMode = draft.standardPdfMode,
                ruleOrdinal = selectedRuleIndex + 1,
                onPageChange = { previewPage = it.coerceIn(1, total) },
                onRequestJump = { showPreviewJump = true },
            )
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Text(
                        "规则按添加顺序匹配；同一页被多个范围覆盖时，以先添加的规则为准。处理规则先旋转再按百分比裁切，最后二值化；移除规则命中的页面不参与解析、OCR、缓存或展示。页码范围始终按原 PDF 页号填写。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = preprocessMuted,
                    )
                }
                if (draft.rules.isEmpty()) {
                    item {
                        Text(
                            "尚未添加规则，目前不裁切或移除任何页面。仍可单独启用下方二值化处理保留页面。",
                            fontSize = 13.sp,
                            color = preprocessMuted,
                        )
                    }
                }
                itemsIndexed(draft.rules, key = { _, rule -> rule.id }) { index, rule ->
                    RuleCard(
                        index = index,
                        rule = rule,
                        totalPages = total,
                        onChange = { updated ->
                            draft = draft.copy(rules = draft.rules.map { if (it.id == updated.id) updated else it })
                        },
                        onDelete = {
                            draft = draft.copy(rules = draft.rules.filterNot { it.id == rule.id })
                        },
                    )
                }
                item {
                    OutlinedButton(
                        onClick = {
                            val rule = PageRangeRule(
                                id = nextRuleId++,
                                startPage = previewPage,
                                endPage = total,
                            )
                            draft = draft.copy(rules = draft.rules + rule)
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("+ 添加页码范围")
                    }
                }
                item {
                    BinarizationCard(
                        config = draft.binarization,
                        onChange = { draft = draft.copy(binarization = it) },
                    )
                }
                item {
                    StandardPdfModeCard(
                        mode = draft.standardPdfMode,
                        onChange = { draft = draft.copy(standardPdfMode = it) },
                    )
                }
            }
        }
    }
    if (showPreviewJump) {
        PageJumpDialog(
            totalPages = total,
            initialPage = previewPage,
            onDismiss = { showPreviewJump = false },
            onJump = { requested ->
                previewPage = requested.coerceIn(1, total)
                showPreviewJump = false
            },
        )
    }
}

@Composable
private fun PreviewPanel(
    image: ImageBitmap?,
    ready: Boolean,
    page: Int,
    total: Int,
    plan: PageProcessPlan?,
    removed: Boolean,
    standardPdfMode: StandardPdfMode,
    ruleOrdinal: Int,
    onPageChange: (Int) -> Unit,
    onRequestJump: () -> Unit,
) {
    val eInk = LocalEInkMode.current
    val surface = if (eInk) Color.White else Color(0xFF202020)
    val onSurface = if (eInk) Color.Black else Color.White
    Column(
        modifier = Modifier.fillMaxWidth().background(surface).padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            TextButton(
                onClick = { onPageChange(page - 1) },
                enabled = page > 1,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = onSurface,
                    disabledContentColor = Color(0xFF666666),
                ),
            ) { Text("上一页", fontSize = 12.sp) }
            Text("第 $page / $total 页", color = onSurface, fontSize = 13.sp)
            TextButton(
                onClick = { onPageChange(page + 1) },
                enabled = page < total,
                colors = ButtonDefaults.textButtonColors(
                    contentColor = onSurface,
                    disabledContentColor = Color(0xFF666666),
                ),
            ) { Text("下一页", fontSize = 12.sp) }
            TextButton(
                onClick = onRequestJump,
                contentPadding = PaddingValues(horizontal = 6.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = onSurface),
            ) { Text("跳转", fontSize = 12.sp) }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(230.dp)
                .background(if (eInk) Color.White else Color(0xFF2B2B2B)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                !ready -> if (eInk) {
                    Text("正在生成预览…", color = Color.Black, fontSize = 13.sp)
                } else {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.width(28.dp).height(28.dp))
                }
                removed -> Text(
                    "此页命中移除规则\n不会进入 OCR、版面分析、缓存或阅读结果",
                    color = if (eInk) Color.Black else Color(0xFFE0B080),
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                    textAlign = TextAlign.Center,
                )
                image != null -> Image(
                    bitmap = image,
                    contentDescription = "处理后的第 $page 页预览",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit,
                )
                else -> Text("无法生成预览", color = if (eInk) Color.Black else Color(0xFFBDBDBD), fontSize = 13.sp)
            }
        }
        val parts = ArrayList<String>()
        if (plan?.hasCrop == true) parts.add("裁切")
        if (plan?.rotation?.isActive == true) {
            parts.add(
                if (plan.rotation.mode == RotationCorrectionMode.MANUAL) {
                    val degrees = plan.rotation.normalizedManualDegrees.roundToInt()
                    "手动旋转 ${if (degrees > 0) "+" else ""}${degrees}°"
                } else {
                    "自动旋转"
                },
            )
        }
        if (plan?.binarize == true) parts.add("二值化")
        if (standardPdfMode == StandardPdfMode.RENDERED_IMAGE) parts.add("标准PDF按图像处理")
        val summary = when {
            plan?.removePage == true -> "命中规则 $ruleOrdinal · 移除页面（不参与输出）"
            (plan == null || !plan.changesImage) && standardPdfMode != StandardPdfMode.RENDERED_IMAGE ->
                "未应用任何处理"
            else -> {
                val prefix = if (plan?.ruleId != null) "命中规则 $ruleOrdinal" else "全部页面"
                "$prefix · ${parts.joinToString(" + ")}"
            }
        }
        Text(
            summary,
            color = if (eInk) Color.Black else Color(0xFFBDBDBD),
            fontSize = 11.sp,
            modifier = Modifier.fillMaxWidth().padding(top = 5.dp),
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun RuleCard(
    index: Int,
    rule: PageRangeRule,
    totalPages: Int,
    onChange: (PageRangeRule) -> Unit,
    onDelete: () -> Unit,
) {
    val eInk = LocalEInkMode.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = if (eInk) Color.White else Color(0xFFFDF9F1)),
        elevation = CardDefaults.cardElevation(defaultElevation = if (eInk) 0.dp else 1.dp),
    ) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "规则 ${index + 1}" + if (index == 0) " · 优先" else "",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDelete, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("删除", fontSize = 12.sp)
                }
            }
            Text("页码范围（含起止页）", fontSize = 12.sp, color = preprocessMuted)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PageStepper(
                    label = "起始",
                    value = rule.startPage,
                    decrementEnabled = rule.startPage > 1,
                    incrementEnabled = rule.startPage < rule.endPage,
                    totalPages = totalPages,
                    onValueChange = { value ->
                        onChange(rule.copy(startPage = value, endPage = maxOf(rule.endPage, value)))
                    },
                    onDecrement = { onChange(rule.copy(startPage = rule.startPage - 1)) },
                    onIncrement = { onChange(rule.copy(startPage = rule.startPage + 1)) },
                    modifier = Modifier.weight(1f),
                )
                PageStepper(
                    label = "结束",
                    value = rule.endPage,
                    decrementEnabled = rule.endPage > rule.startPage,
                    incrementEnabled = rule.endPage < totalPages,
                    totalPages = totalPages,
                    onValueChange = { value ->
                        onChange(rule.copy(endPage = value, startPage = minOf(rule.startPage, value)))
                    },
                    onDecrement = { onChange(rule.copy(endPage = rule.endPage - 1)) },
                    onIncrement = { onChange(rule.copy(endPage = rule.endPage + 1)) },
                    modifier = Modifier.weight(1f),
                )
            }
            Text("生效页面", fontSize = 12.sp, color = preprocessMuted, modifier = Modifier.padding(top = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                PageScope.entries.forEach { scope ->
                    FilterChip(
                        selected = rule.scope == scope,
                        onClick = { onChange(rule.copy(scope = scope)) },
                        label = {
                            Text(
                                when (scope) {
                                    PageScope.ALL -> "全部"
                                    PageScope.ODD -> "奇数页"
                                    PageScope.EVEN -> "偶数页"
                                },
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
            }
            Text("页面操作", fontSize = 12.sp, color = preprocessMuted, modifier = Modifier.padding(top = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(
                    selected = rule.action == PageRangeAction.PROCESS,
                    onClick = { onChange(rule.copy(action = PageRangeAction.PROCESS)) },
                    label = { Text("裁切/校正后保留", fontSize = 12.sp) },
                )
                FilterChip(
                    selected = rule.action == PageRangeAction.REMOVE,
                    onClick = { onChange(rule.copy(action = PageRangeAction.REMOVE)) },
                    label = { Text("移除页面", fontSize = 12.sp) },
                )
            }
            if (rule.action == PageRangeAction.REMOVE) {
                Text(
                    "命中的页面在分析前直接移除：不渲染、不 OCR、不写入结果缓存，也不再展示。页码范围仍按原 PDF 的页号计算。",
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = preprocessMuted,
                    modifier = Modifier.padding(top = 2.dp),
                )
            } else {
            Text(
                "页面旋转校正（±45°内，先旋转后裁切）",
                fontSize = 12.sp,
                color = preprocessMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                RotationCorrectionMode.entries.forEach { mode ->
                    FilterChip(
                        selected = rule.rotation.mode == mode,
                        onClick = {
                            onChange(rule.copy(rotation = rule.rotation.copy(mode = mode)))
                        },
                        label = {
                            Text(
                                when (mode) {
                                    RotationCorrectionMode.OFF -> "关闭"
                                    RotationCorrectionMode.AUTO -> "自动"
                                    RotationCorrectionMode.MANUAL -> "手动"
                                },
                                fontSize = 12.sp,
                            )
                        },
                    )
                }
            }
            when (rule.rotation.mode) {
                RotationCorrectionMode.AUTO -> Text(
                    "自动分析页面文字行倾斜方向，校正 ±45° 内的旋转；预览会显示实际校正结果。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = preprocessMuted,
                )
                RotationCorrectionMode.MANUAL -> {
                    val angle = rule.rotation.normalizedManualDegrees.roundToInt()
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("旋转角度", fontSize = 12.sp, modifier = Modifier.weight(1f))
                            Text(
                                if (angle > 0) "+${angle}°" else "${angle}°",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        Slider(
                            value = rule.rotation.normalizedManualDegrees,
                            onValueChange = { value ->
                                onChange(
                                    rule.copy(
                                        rotation = rule.rotation.copy(manualDegrees = value.roundToInt().toFloat()),
                                    ),
                                )
                            },
                            valueRange = -45f..45f,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "范围 -45°～+45°；正角度顺时针旋转，负角度逆时针旋转。",
                            fontSize = 11.sp,
                            lineHeight = 16.sp,
                            color = preprocessMuted,
                        )
                    }
                }
                RotationCorrectionMode.OFF -> Unit
            }
            Text(
                "裁切边距（旋转后页面宽高百分比）",
                fontSize = 12.sp,
                color = preprocessMuted,
                modifier = Modifier.padding(top = 2.dp),
            )
            MarginSlider("上边距", rule.margins.topPercent) {
                onChange(rule.copy(margins = rule.margins.copy(topPercent = it)))
            }
            MarginSlider("下边距", rule.margins.bottomPercent) {
                onChange(rule.copy(margins = rule.margins.copy(bottomPercent = it)))
            }
            MarginSlider("左边距", rule.margins.leftPercent) {
                onChange(rule.copy(margins = rule.margins.copy(leftPercent = it)))
            }
            MarginSlider("右边距", rule.margins.rightPercent) {
                onChange(rule.copy(margins = rule.margins.copy(rightPercent = it)))
            }
            }
        }
    }
}

@Composable
private fun PageStepper(
    label: String,
    value: Int,
    decrementEnabled: Boolean,
    incrementEnabled: Boolean,
    totalPages: Int,
    onValueChange: (Int) -> Unit,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, color = preprocessMuted)
        Spacer(Modifier.width(3.dp))
        TextButton(
            onClick = onDecrement,
            enabled = decrementEnabled,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.width(34.dp),
        ) { Text("-", fontSize = 20.sp) }
        PageNumberField(
            value = value,
            totalPages = totalPages,
            onValueChange = onValueChange,
        )
        TextButton(
            onClick = onIncrement,
            enabled = incrementEnabled,
            contentPadding = PaddingValues(0.dp),
            modifier = Modifier.width(34.dp),
        ) { Text("+", fontSize = 20.sp) }
    }
}

@Composable
private fun PageNumberField(value: Int, totalPages: Int, onValueChange: (Int) -> Unit) {
    val eInk = LocalEInkMode.current
    var text by remember(value, totalPages) { mutableStateOf(value.toString()) }
    var focused by remember { mutableStateOf(false) }
    val parsed = text.toIntOrNull()
    val valid = parsed != null && parsed in 1..totalPages
    val shape = RoundedCornerShape(7.dp)
    BasicTextField(
        value = text,
        onValueChange = { replacement ->
            if (replacement.length <= 5 && replacement.all { it.isDigit() }) {
                text = replacement
                val number = replacement.toIntOrNull()
                if (number != null && number in 1..totalPages) onValueChange(number)
            }
        },
        modifier = Modifier
            .width(52.dp)
            .onFocusChanged { state ->
                if (focused && !state.isFocused) text = value.toString()
                focused = state.isFocused
            },
        singleLine = true,
        textStyle = TextStyle(
            color = Color(0xFF2B2721),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { innerTextField ->
            Box(
                modifier = Modifier
                    .background(if (eInk) Color.White else Color(0xFFF3E9D8), shape)
                    .border(
                        1.dp,
                        if (text.isNotEmpty() && !valid) MaterialTheme.colorScheme.error
                        else if (eInk) Color.Black else Color(0xFFB8A98F),
                        shape,
                    )
                    .padding(vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                innerTextField()
            }
        },
    )
}

@Composable
private fun MarginSlider(label: String, value: Int, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.sp, modifier = Modifier.width(56.dp))
        Slider(
            value = value.coerceIn(0, 100).toFloat(),
            onValueChange = { onChange(it.roundToInt().coerceIn(0, 100)) },
            valueRange = 0f..100f,
            modifier = Modifier.weight(1f),
        )
        PercentField(value, onChange)
    }
}

@Composable
private fun PercentField(value: Int, onValueChange: (Int) -> Unit) {
    val eInk = LocalEInkMode.current
    var text by remember(value) { mutableStateOf(value.toString()) }
    var focused by remember { mutableStateOf(false) }
    val parsed = text.toIntOrNull()
    val valid = parsed != null && parsed in 0..100
    val shape = RoundedCornerShape(7.dp)
    BasicTextField(
        value = text,
        onValueChange = { replacement ->
            if (replacement.length <= 3 && replacement.all { it.isDigit() }) {
                text = replacement
                val number = replacement.toIntOrNull()
                if (number != null && number in 0..100) onValueChange(number)
            }
        },
        modifier = Modifier
            .width(58.dp)
            .onFocusChanged { state ->
                if (focused && !state.isFocused) text = value.toString()
                focused = state.isFocused
            },
        singleLine = true,
        textStyle = TextStyle(
            color = Color(0xFF2B2721),
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        ),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .background(if (eInk) Color.White else Color(0xFFF3E9D8), shape)
                    .border(
                        1.dp,
                        if (text.isNotEmpty() && !valid) MaterialTheme.colorScheme.error
                        else if (eInk) Color.Black else Color(0xFFB8A98F),
                        shape,
                    )
                    .padding(vertical = 6.dp, horizontal = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                innerTextField()
                Text("%", fontSize = 11.sp, color = preprocessMuted)
            }
        },
    )
}

@Composable
private fun StandardPdfModeCard(
    mode: StandardPdfMode,
    onChange: (StandardPdfMode) -> Unit,
) {
    val eInk = LocalEInkMode.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = if (eInk) Color.White else Color(0xFFFDF9F1)),
        elevation = CardDefaults.cardElevation(defaultElevation = if (eInk) 0.dp else 1.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text("标准 PDF（带文本层）处理来源", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(
                "适用于有可用文本层的标准 PDF；扫描件仍按图像/OCR 流程处理。",
                fontSize = 12.sp,
                color = preprocessMuted,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(top = 6.dp),
            ) {
                FilterChip(
                    selected = mode == StandardPdfMode.SOURCE_TEXT,
                    onClick = { onChange(StandardPdfMode.SOURCE_TEXT) },
                    label = { Text("从源文件处理", fontSize = 12.sp) },
                )
                FilterChip(
                    selected = mode == StandardPdfMode.RENDERED_IMAGE,
                    onClick = { onChange(StandardPdfMode.RENDERED_IMAGE) },
                    label = { Text("从字体渲染图像处理", fontSize = 12.sp) },
                )
            }
            Text(
                if (mode == StandardPdfMode.SOURCE_TEXT) {
                    "优先直接读取 PDF 原生文字并保留字体、粗斜体与位置。若该页命中裁切、旋转或二值化处理规则，为正确应用像素处理仍会自动转为图像处理；移除规则命中的页面始终优先移除。"
                } else {
                    "即使没有裁切/旋转/二值化规则，也先把标准 PDF 按字体渲染成整页图像，再走 OCR 与切割字符拼接（较慢）。适合希望有文本层的页面也统一使用图像字形处理的场景；移除规则仍优先。"
                },
                fontSize = 11.sp,
                lineHeight = 17.sp,
                color = preprocessMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun BinarizationCard(
    config: BinarizationConfig,
    onChange: (BinarizationConfig) -> Unit,
) {
    val eInk = LocalEInkMode.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = if (eInk) Color.White else Color(0xFFFDF9F1)),
        elevation = CardDefaults.cardElevation(defaultElevation = if (eInk) 0.dp else 1.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("二值化", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "亮度不高于阈值的像素变黑，其余变白；开启后应用于所有保留页面（已移除页面不处理）。",
                        fontSize = 12.sp,
                        color = preprocessMuted,
                    )
                }
                Switch(
                    checked = config.enabled,
                    onCheckedChange = { onChange(config.copy(enabled = it)) },
                )
            }
            if (config.enabled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("二值化阈值", fontSize = 12.sp, modifier = Modifier.width(92.dp))
                    Slider(
                        value = config.threshold.toFloat(),
                        onValueChange = { onChange(config.copy(threshold = it.roundToInt().coerceIn(0, 255))) },
                        valueRange = 0f..255f,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${config.threshold}", fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.width(36.dp))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("最小污点像素", fontSize = 12.sp, modifier = Modifier.width(92.dp))
                    Slider(
                        value = config.minSpecklePixels.toFloat(),
                        onValueChange = {
                            onChange(config.copy(minSpecklePixels = it.roundToInt().coerceIn(0, 200)))
                        },
                        valueRange = 0f..200f,
                        modifier = Modifier.weight(1f),
                    )
                    Text("${config.minSpecklePixels}", fontSize = 12.sp, textAlign = TextAlign.End, modifier = Modifier.width(36.dp))
                }
                Text(
                    "清除连通面积小于 ${config.minSpecklePixels} 像素的孤立墨点；0 或 1 表示不过滤。调整后上方预览会更新。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = preprocessMuted,
                )
            }
        }
    }
}
