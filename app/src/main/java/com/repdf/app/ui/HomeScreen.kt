package com.repdf.app.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.repdf.app.R

private const val REPOSITORY_URL = "https://github.com/pfc1999/repdf-reader"

@Composable
fun HomeScreen(
    busy: Boolean,
    error: String?,
    cachedCount: Int,
    eInkEnabled: Boolean,
    onEInkEnabledChange: (Boolean) -> Unit,
    onOpenCacheList: () -> Unit,
    onOpenNotices: () -> Unit,
    onOpenUri: (Uri) -> Unit,
    onOpenSample: (String) -> Unit,
) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onOpenUri(uri)
    }
    val eInk = LocalEInkMode.current
    val background = if (eInk) Color.White else Color(0xFFF7F2E7)
    val ink = if (eInk) Color.Black else Color(0xFF2B2721)
    val muted = if (eInk) Color.Black else Color(0xFF6B5A45)
    val context = LocalContext.current
    val versionName = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "未知"
    }
    val showSamples = context.resources.getBoolean(R.bool.show_builtin_samples)
    val uriHandler = LocalUriHandler.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
    ) {
        Spacer(Modifier.height(48.dp))
        Text(
            "Repdf",
            fontSize = 40.sp,
            fontWeight = FontWeight.Bold,
            color = if (eInk) Color.Black else Color(0xFF3B2A18),
        )
        Text("把 PDF 重排成电子书", fontSize = 18.sp, color = muted, modifier = Modifier.padding(top = 4.dp))
        Spacer(Modifier.height(16.dp))
        Text(
            "面向双栏论文、扫描件与含图表公式的文档：保住阅读顺序、图文对应、对象完整与段落属性，让文本按屏幕宽度重新排版。",
            fontSize = 14.sp,
            lineHeight = 22.sp,
            color = ink.copy(alpha = 0.78f),
        )
        Spacer(Modifier.height(32.dp))
        Button(
            onClick = { picker.launch(arrayOf("application/pdf")) },
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(if (busy) "正在打开…" else "打开 PDF 文件", fontSize = 17.sp)
        }
        if (error != null) {
            Text(
                error,
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onOpenCacheList,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text("缓存列表（$cachedCount）", fontSize = 15.sp)
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onOpenNotices,
            enabled = !busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text("开源与第三方声明", fontSize = 15.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("墨水屏模式", fontSize = 15.sp, fontWeight = FontWeight.Medium, color = ink)
                Text(
                    "纯白无底色 · 黑色文字 · 去除界面动画",
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    color = muted,
                )
            }
            Switch(
                checked = eInkEnabled,
                onCheckedChange = onEInkEnabledChange,
            )
        }
        if (showSamples) {
            Spacer(Modifier.height(30.dp))
            Text("示例文档", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = ink)
            Spacer(Modifier.height(10.dp))
            SampleCard(
                title = "低质扫描件",
                description = "手机拍摄的书页：纸张底色、背面透印、轻微歪斜。演示端上 OCR + 字符切图重排。",
                busy = busy,
                onClick = { onOpenSample("scan") },
            )
            Spacer(Modifier.height(10.dp))
            SampleCard(
                title = "带表格公式",
                description = "含标题、公式、矢量图和表格的论文：图文绑定、公式表格整体保留、混合渲染。",
                busy = busy,
                onClick = { onOpenSample("tables") },
            )
            Spacer(Modifier.height(26.dp))
        } else {
            Spacer(Modifier.height(24.dp))
        }
        Text(
            "版本 $versionName",
            fontSize = 12.sp,
            color = muted.copy(alpha = 0.8f),
        )
        Spacer(Modifier.height(4.dp))
        Text(
            "端上处理 · 无需联网 · MuPDF + 设备端 OCR",
            fontSize = 12.sp,
            color = muted.copy(alpha = 0.8f),
        )
        TextButton(onClick = { runCatching { uriHandler.openUri(REPOSITORY_URL) } }) {
            Text(
                "项目源代码 · GitHub · pfc1999/repdf-reader",
                fontSize = 12.sp,
            )
        }
        if (busy && !eInk) {
            Spacer(Modifier.height(16.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun SampleCard(
    title: String,
    description: String,
    busy: Boolean,
    onClick: () -> Unit,
) {
    val eInk = LocalEInkMode.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (eInk) Color.White else Color(0xFFFDF9F1),
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (eInk) 0.dp else 1.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 14.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    title,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (eInk) Color.Black else Color(0xFF2B2721),
                )
                Text(
                    description,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    color = if (eInk) Color.Black else Color(0xFF6B5A45),
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            TextButton(onClick = onClick, enabled = !busy) {
                Text("打开")
            }
        }
    }
}
