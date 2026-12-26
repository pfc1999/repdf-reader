package com.repdf.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.repdf.app.cache.CachedDocumentSummary
import com.repdf.app.cache.CacheGenerationStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CacheListScreen(
    entries: List<CachedDocumentSummary>,
    busyId: String?,
    onBack: () -> Unit,
    onOpen: (CachedDocumentSummary) -> Unit,
    onReprocess: (CachedDocumentSummary) -> Unit,
    onClear: (CachedDocumentSummary) -> Unit,
) {
    BackHandler(onBack = onBack)
    val eInk = LocalEInkMode.current
    val background = if (eInk) Color.White else Color(0xFFF7F2E7)
    val ink = if (eInk) Color.Black else Color(0xFF2B2721)
    val muted = if (eInk) Color.Black else Color(0xFF6B5A45)
    Scaffold(
        containerColor = background,
        topBar = {
            TopAppBar(
                title = { Text("处理缓存", fontSize = 19.sp, fontWeight = FontWeight.SemiBold) },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    titleContentColor = ink,
                    navigationIconContentColor = ink,
                ),
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(background)) {
            if (entries.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("还没有处理缓存", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = ink)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "从首页打开 PDF 或示例，处理完成后会自动缓存在本机。\n下次可以在缓存列表中直接打开，无需重新识别。",
                        fontSize = 13.sp,
                        lineHeight = 20.sp,
                        color = muted,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item {
                        Text(
                            "处理结果按块保存在设备本地。完整缓存直接打开不重新识别；处理中断的缓存可先读已就绪页并自动续读剩余页。重新处理只影响当前文件。",
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            color = muted,
                            modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                        )
                    }
                    items(entries, key = { it.id }) { entry ->
                        CacheEntryCard(
                            entry = entry,
                            busy = busyId == entry.id,
                            anyBusy = busyId != null,
                            onOpen = { onOpen(entry) },
                            onReprocess = { onReprocess(entry) },
                            onClear = { onClear(entry) },
                        )
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun CacheEntryCard(
    entry: CachedDocumentSummary,
    busy: Boolean,
    anyBusy: Boolean,
    onOpen: () -> Unit,
    onReprocess: () -> Unit,
    onClear: () -> Unit,
) {
    val date = rememberFormatter().format(Date(entry.processedAt))
    val eInk = LocalEInkMode.current
    val ink = if (eInk) Color.Black else Color(0xFF2B2721)
    val muted = if (eInk) Color.Black else Color(0xFF6B5A45)
    val secondary = if (eInk) Color(0xFF333333) else Color(0xFF8A7C68)
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = if (eInk) Color.White else Color(0xFFFDF9F1)),
        elevation = CardDefaults.cardElevation(defaultElevation = if (eInk) 0.dp else 1.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 10.dp, top = 12.dp, bottom = 6.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(
                    entry.title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ink,
                    modifier = Modifier.weight(1f),
                )
                val badge = when {
                    busy -> "处理中…"
                    entry.status == CacheGenerationStatus.PROCESSING -> "部分可读 ${entry.readyPages}/${entry.pageCount}"
                    entry.pendingReprocess -> "重新处理待续 ${entry.pendingReadyPages}/${entry.pendingTotalPages}"
                    else -> "已缓存"
                }
                Text(
                    badge,
                    fontSize = 11.sp,
                    color = if (eInk) Color.Black else Color(0xFF6B4E2E),
                    modifier = Modifier.padding(start = 8.dp, top = 2.dp),
                )
            }
            Text(
                "${entry.pageCount} 页 · $date · ${mb(entry.sourceBytes)}",
                fontSize = 12.sp,
                color = muted,
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                "处理：${entry.processingLabel} · 缓存 ${mb(entry.cacheBytes)}",
                fontSize = 11.sp,
                color = secondary,
                modifier = Modifier.padding(top = 3.dp),
            )
            if (entry.status == CacheGenerationStatus.PROCESSING) {
                Text(
                    "已落盘前 ${entry.readyPages} 页。打开后会先显示这些页面，再从第 ${entry.readyPages + 1} 页继续解析。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = secondary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            } else if (entry.pendingReprocess) {
                Text(
                    "旧缓存仍可直接打开；新的重新处理已保存 ${entry.pendingReadyPages} / ${entry.pendingTotalPages} 页，点“继续处理”从断点继续。",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = secondary,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onOpen, enabled = !anyBusy) {
                    Text(if (entry.status == CacheGenerationStatus.PROCESSING) "继续读取" else "打开缓存", fontSize = 13.sp)
                }
                TextButton(onClick = onReprocess, enabled = !anyBusy) {
                    Text(if (entry.pendingReprocess) "继续处理" else "重新处理", fontSize = 13.sp)
                }
                TextButton(
                    onClick = onClear,
                    enabled = !anyBusy,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("清除缓存", fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun rememberFormatter(): SimpleDateFormat =
    androidx.compose.runtime.remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()) }

private fun mb(bytes: Long): String = String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
