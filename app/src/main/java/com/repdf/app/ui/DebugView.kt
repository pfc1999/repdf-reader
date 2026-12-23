package com.repdf.app.ui

import android.graphics.Paint
import android.graphics.PathEffect
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect as ComposePathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.repdf.app.render.CropLoader
import com.repdf.core.BlockType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

@Composable
fun DebugOverlay(
    state: ReaderUiState,
    cropLoader: CropLoader,
    onSetPage: (Int) -> Unit,
) {
    val pageIndex = state.debugPage ?: return
    val pageLayout = state.layout?.pages?.getOrNull(pageIndex) ?: return
    val pageContent = state.pageContents.getOrNull(pageIndex)
    val total = state.pageMetas.size
    var showJump by remember { mutableStateOf(false) }
    val bitmap by produceState<ImageBitmap?>(initialValue = null, pageIndex) {
        value = withContext(Dispatchers.Default) { cropLoader.loadPageImage(pageIndex) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF202020)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LegendBlock(BlockType.HEADING)
            LegendBlock(BlockType.PARAGRAPH)
            LegendBlock(BlockType.CAPTION)
            LegendBlock(BlockType.FIGURE)
            LegendBlock(BlockType.TABLE)
            LegendBlock(BlockType.FORMULA)
            LegendBlock(BlockType.LIST)
            Text("数字=块顺序 虚线=保持同组", color = Color(0xFFBDBDBD), fontSize = 11.sp)
        }

        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(8.dp),
            contentAlignment = Alignment.Center,
        ) {
            val density = LocalDensity.current
            val pageAspect = (pageLayout.width / max(1f, pageLayout.height)).coerceAtLeast(0.05f)
            val maxW = with(density) { maxWidth.toPx() }
            val maxH = constraints.maxHeight.toFloat()
            val displayW = min(maxW, maxH * pageAspect)
            val displayH = displayW / pageAspect

            Box(
                modifier = Modifier
                    .width(with(density) { displayW.toDp() })
                    .height(with(density) { displayH.toDp() }),
            ) {
                val pageImage = bitmap
                if (pageImage != null) {
                    Image(
                        bitmap = pageImage,
                        contentDescription = "原始页面",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                }
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val sx = size.width / max(1f, pageLayout.width)
                    val sy = size.height / max(1f, pageLayout.height)
                    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.WHITE
                        textSize = 11.sp.toPx()
                        isFakeBoldText = true
                        setShadowLayer(3f, 0f, 0f, android.graphics.Color.BLACK)
                    }
                    val nativeCanvas = drawContext.canvas.nativeCanvas

                    // Raw OCR / text-layer lines (thin blue).
                    pageContent?.lines?.forEach { line ->
                        val r = line.bbox
                        drawRect(
                            color = Color(0x663F9BFF),
                            topLeft = Offset(r.left * sx, r.top * sy),
                            size = Size(r.width * sx, r.height * sy),
                            style = Stroke(width = 1f),
                        )
                    }

                    // Removed headers/footers/page numbers.
                    pageLayout.excludedLines.forEach { excluded ->
                        val r = excluded.bbox
                        drawRect(
                            color = Color(0xAA9E9E9E),
                            topLeft = Offset(r.left * sx, r.top * sy),
                            size = Size(r.width * sx, r.height * sy),
                            style = Stroke(width = 1.5f),
                        )
                        nativeCanvas.drawText(
                            "x:${excluded.reason}",
                            r.left * sx + 3f,
                            r.top * sy - 3f,
                            labelPaint,
                        )
                    }

                    // Keep-together connectors between consecutive member blocks.
                    pageLayout.blocks
                        .mapIndexedNotNull { index, block -> block.groupId?.let { it to index } }
                        .groupBy({ it.first }, { it.second })
                        .forEach { (_, indices) ->
                            if (indices.size >= 2) {
                                for (k in 0 until indices.size - 1) {
                                    val a = pageLayout.blocks[indices[k]].bbox
                                    val b = pageLayout.blocks[indices[k + 1]].bbox
                                    drawLine(
                                        color = Color(0xFF00E5FF),
                                        start = Offset(a.centerX * sx, a.centerY * sy),
                                        end = Offset(b.centerX * sx, b.centerY * sy),
                                        strokeWidth = 2f,
                                        pathEffect = ComposePathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                                    )
                                }
                            }
                        }

                    // Semantic blocks.
                    for (block in pageLayout.blocks) {
                        val color = debugColor(block.type)
                        val topLeft = Offset(block.bbox.left * sx, block.bbox.top * sy)
                        val rectSize = Size(block.bbox.width * sx, block.bbox.height * sy)
                        drawRect(color.copy(alpha = 0.13f), topLeft, rectSize)
                        drawRect(color, topLeft, rectSize, style = Stroke(width = 2f))
                        val label = "${block.order} ${debugLabel(block.type)}"
                        nativeCanvas.drawText(label, topLeft.x + 4f, topLeft.y + 14f, labelPaint)
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { onSetPage(pageIndex - 1) }, enabled = pageIndex > 0) {
                Text("‹ 上一页", color = if (pageIndex > 0) Color.White else Color(0xFF666666))
            }
            Text(
                "第 ${pageIndex + 1} / $total 页",
                color = Color.White,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            TextButton(onClick = { onSetPage(pageIndex + 1) }, enabled = pageIndex < total - 1) {
                Text("下一页 ›", color = if (pageIndex < total - 1) Color.White else Color(0xFF666666))
            }
            TextButton(onClick = { showJump = true }) {
                Text("跳转页码", color = Color.White)
            }
        }
    }
    if (showJump) {
        PageJumpDialog(
            totalPages = total,
            initialPage = pageIndex + 1,
            onDismiss = { showJump = false },
            onJump = { requested ->
                onSetPage(requested - 1)
                showJump = false
            },
        )
    }
}

@Composable
private fun LegendBlock(type: BlockType) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .padding(end = 4.dp)
                .width(10.dp)
                .height(10.dp)
                .background(debugColor(type)),
        )
        Text(debugLabel(type), color = Color(0xFFE0E0E0), fontSize = 11.sp)
    }
}

private fun debugColor(type: BlockType): Color = when (type) {
    BlockType.HEADING -> Color(0xFFFFA726)
    BlockType.PARAGRAPH -> Color(0xFF66BB6A)
    BlockType.CAPTION -> Color(0xFF4FC3F7)
    BlockType.FIGURE -> Color(0xFFAB47BC)
    BlockType.TABLE -> Color(0xFFEC407A)
    BlockType.FORMULA -> Color(0xFFEF5350)
    BlockType.LIST -> Color(0xFF26C6DA)
    BlockType.FOOTNOTE -> Color(0xFF8D6E63)
}

private fun debugLabel(type: BlockType): String = when (type) {
    BlockType.HEADING -> "标题"
    BlockType.PARAGRAPH -> "段落"
    BlockType.CAPTION -> "图注"
    BlockType.FIGURE -> "图"
    BlockType.TABLE -> "表"
    BlockType.FORMULA -> "公式"
    BlockType.LIST -> "列表"
    BlockType.FOOTNOTE -> "脚注"
}
