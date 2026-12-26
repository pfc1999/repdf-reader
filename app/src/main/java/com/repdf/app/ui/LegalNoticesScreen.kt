package com.repdf.app.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val noticePaper = Color(0xFFF7F2E7)
private val noticeInk = Color(0xFF2B2721)
private val noticeMuted = Color(0xFF6B5A45)
private val noticeCard = Color(0xFFFDF9F1)

private sealed interface LegalRoute {
    data class AssetText(val title: String, val path: String, val monospace: Boolean = false) : LegalRoute
    data object MlKitIndex : LegalRoute
    data class MlKitEntry(val notice: MlKitNotice) : LegalRoute
}

private data class MlKitNotice(val name: String, val start: Int, val length: Int)

private const val ASSET_APACHE = "licenses/apache-2.0.txt"
private const val ASSET_AGPL = "licenses/agpl-3.0.txt"
private const val ASSET_ONNX_MIT = "licenses/onnxruntime-MIT.txt"
private const val ASSET_RUNTIME_COMPONENTS = "licenses/runtime-components.txt"
private const val ASSET_MLKIT_INDEX = "licenses/mlkit-third-party-index.json"
private const val ASSET_MLKIT_TEXT = "licenses/mlkit-third-party.txt"

@Composable
fun LegalNoticesScreen(onBack: () -> Unit) {
    var route by remember { mutableStateOf<LegalRoute?>(null) }
    val current = route
    BackHandler(enabled = current != null) {
        route = when (current) {
            is LegalRoute.MlKitEntry -> LegalRoute.MlKitIndex
            else -> null
        }
    }
    BackHandler(enabled = current == null, onBack = onBack)
    when (current) {
        null -> NoticeHome(
            onBack = onBack,
            onOpenAsset = { title, path, mono -> route = LegalRoute.AssetText(title, path, mono) },
            onOpenMlKit = { route = LegalRoute.MlKitIndex },
        )
        is LegalRoute.AssetText -> AssetNoticeScreen(
            title = current.title,
            path = current.path,
            monospace = current.monospace,
            onBack = { route = null },
        )
        LegalRoute.MlKitIndex -> MlKitIndexScreen(
            onBack = { route = null },
            onSelect = { route = LegalRoute.MlKitEntry(it) },
        )
        is LegalRoute.MlKitEntry -> MlKitNoticeScreen(
            notice = current.notice,
            onBack = { route = LegalRoute.MlKitIndex },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoticeScaffold(
    title: String,
    onBack: () -> Unit,
    content: @Composable (PaddingValues) -> Unit,
) {
    val background = if (LocalEInkMode.current) Color.White else noticePaper
    Scaffold(
        containerColor = background,
        topBar = {
            TopAppBar(
                title = {
                    Text(title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                },
                navigationIcon = { TextButton(onClick = onBack) { Text("返回") } },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = background,
                    titleContentColor = noticeInk,
                    navigationIconContentColor = noticeInk,
                ),
            )
        },
        content = content,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoticeHome(
    onBack: () -> Unit,
    onOpenAsset: (String, String, Boolean) -> Unit,
    onOpenMlKit: () -> Unit,
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val version = remember(context) {
        runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName
        }.getOrNull() ?: ""
    }
    fun openUrl(url: String) {
        runCatching { uriHandler.openUri(url) }
    }
    NoticeScaffold(title = "开源与第三方声明", onBack = onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Text(
                    "Repdf $version",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = noticeInk,
                )
                Text(
                    "本应用在设备本地处理 PDF。以下披露随 APK 分发的第三方软件、模型与许可证；测试专用依赖不在本页。",
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = noticeMuted,
                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
                )
            }
            item {
                NoticeCard(
                    title = "MuPDF",
                    version = "fitz 1.26.12",
                    license = "GNU AGPL-3.0 / Artifex 商业许可（双许可）",
                    description = "PDF 打开、StructuredText 提取、页面渲染与 native JNI。若分发闭源应用，需要遵守 AGPL 或向 Artifex 取得商业许可。",
                    actions = listOf(
                        "查看 AGPL-3.0 全文" to { onOpenAsset("GNU AGPL-3.0", ASSET_AGPL, false) },
                        "MuPDF 许可信息" to { openUrl("https://mupdf.com/license") },
                    ),
                )
            }
            item {
                NoticeCard(
                    title = "Google ML Kit 中文文字识别",
                    version = "text-recognition-chinese 16.0.1（bundled）",
                    license = "ML Kit Terms of Service",
                    description = "设备端离线 OCR 与随 APK 打包的 MLKit OCR 模型/运行时。ML Kit 不是 Apache/MIT 开源库。AAR 自带的第三方声明可离线查看；服务条款链接需要浏览器联网。",
                    actions = listOf(
                        "ML Kit 第三方声明（198 项）" to onOpenMlKit,
                        "ML Kit 服务条款" to { openUrl("https://developers.google.com/ml-kit/terms") },
                    ),
                )
            }
            item {
                NoticeCard(
                    title = "ONNX Runtime Android",
                    version = "onnxruntime-android 1.20.0",
                    license = "MIT License",
                    description = "端上 ONNX 模型推理运行时，用于版面检测模型。",
                    actions = listOf(
                        "查看 MIT 许可证" to { onOpenAsset("ONNX Runtime · MIT", ASSET_ONNX_MIT, false) },
                    ),
                )
            }
            item {
                NoticeCard(
                    title = "PP-DocLayout-S 模型",
                    version = "pp_doclayout_s.onnx · 随包模型",
                    license = "Apache License 2.0（上游模型卡）",
                    description = "PaddlePaddle/PaddleOCR 的版面检测模型，输出标题、段落、公式、图表等版面提示。模型文件：assets/models/pp_doclayout_s.onnx。",
                    actions = listOf(
                        "查看 Apache-2.0 全文" to { onOpenAsset("Apache License 2.0", ASSET_APACHE, false) },
                        "上游模型主页" to { openUrl("https://huggingface.co/PaddlePaddle/PP-DocLayout-S") },
                    ),
                )
            }
            item {
                NoticeCard(
                    title = "AndroidX、Jetpack Compose、Kotlin 与协程",
                    version = "Compose 1.7.3 / Material3 1.3.0 / Kotlin 2.0.21 / Coroutines 1.9.0",
                    license = "Apache License 2.0",
                    description = "界面、生命周期、状态流、协程与 Android 运行支撑。包含 material3、foundation、ui、activity-compose、lifecycle、kotlin-stdlib、kotlinx-coroutines 及其传递构件。",
                    actions = listOf(
                        "查看 Apache-2.0 全文" to { onOpenAsset("Apache License 2.0", ASSET_APACHE, false) },
                    ),
                )
            }
            item {
                NoticeCard(
                    title = "其他 Google 运行库",
                    version = "Play Services base / basement / tasks、ODML image",
                    license = "Android Software Development Kit License",
                    description = "由 ML Kit OCR 传递引入；随包包含相应运行库。完整坐标与声明许可证见运行时组件清单；ML Kit AAR 自带声明中也有对应第三方通知。",
                    actions = listOf(
                        "Android SDK 条款" to { openUrl("https://developer.android.com/studio/terms") },
                    ),
                )
            }
            item {
                OutlinedButton(
                    onClick = { onOpenAsset("运行时第三方组件清单", ASSET_RUNTIME_COMPONENTS, true) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                ) {
                    Text("查看完整运行时组件清单（115 项）", fontSize = 14.sp)
                }
            }
            item {
                Text(
                    "完整性说明：本页包含主要直接组件、许可证全文或官方声明以及全部运行时解析坐标。许可证原文来自 Apache Software Foundation、GNU、Microsoft ONNX Runtime 上游及 Google ML Kit OCR AAR；第三方名称与商标归各自权利人。本页是工程披露，不构成法律意见。",
                    fontSize = 11.sp,
                    lineHeight = 17.sp,
                    color = noticeMuted,
                    modifier = Modifier.padding(top = 2.dp, bottom = 24.dp),
                )
            }
        }
    }
}

@Composable
private fun NoticeCard(
    title: String,
    version: String,
    license: String,
    description: String,
    actions: List<Pair<String, () -> Unit>>,
) {
    val eInk = LocalEInkMode.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(15.dp),
        colors = CardDefaults.cardColors(containerColor = if (eInk) Color.White else noticeCard),
        elevation = CardDefaults.cardElevation(defaultElevation = if (eInk) 0.dp else 1.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 8.dp, top = 13.dp, bottom = 6.dp)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = noticeInk)
            Text(version, fontSize = 12.sp, color = noticeMuted, modifier = Modifier.padding(top = 3.dp))
            Text(
                license,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = Color(0xFF6B4E2E),
                modifier = Modifier.padding(top = 5.dp),
            )
            Text(
                description,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                color = noticeMuted,
                modifier = Modifier.padding(top = 5.dp, bottom = 2.dp),
            )
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                actions.forEach { (label, action) ->
                    TextButton(onClick = action) { Text(label, fontSize = 13.sp) }
                }
            }
        }
    }
}

@Composable
private fun AssetNoticeScreen(
    title: String,
    path: String,
    monospace: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val text by produceState<String?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                context.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
            }.getOrNull()
        }
    }
    when (val value = text) {
        null -> NoticeLoading(title, onBack)
        else -> NoticeDocument(title, value, monospace, onBack)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoticeLoading(title: String, onBack: () -> Unit) {
    NoticeScaffold(title, onBack) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            if (LocalEInkMode.current) {
                Text("正在读取…", color = Color.Black, fontSize = 13.sp)
            } else {
                CircularProgressIndicator()
            }
        }
    }
}

@Composable
private fun NoticeDocument(
    title: String,
    text: String,
    monospace: Boolean,
    onBack: () -> Unit,
) {
    val lines = remember(text) { text.replace("\r\n", "\n").replace('\r', '\n').split('\n') }
    NoticeScaffold(title = title, onBack = onBack) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        ) {
            itemsIndexed(lines) { _, line ->
                if (line.isEmpty()) {
                    Text(" ", fontSize = 7.sp, lineHeight = 7.sp, color = noticeInk)
                } else {
                    Text(
                        text = line,
                        color = noticeInk,
                        fontFamily = if (monospace) FontFamily.Monospace else FontFamily.SansSerif,
                        fontSize = if (monospace) 11.sp else 12.sp,
                        lineHeight = if (monospace) 17.sp else 19.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun MlKitIndexScreen(onBack: () -> Unit, onSelect: (MlKitNotice) -> Unit) {
    val context = LocalContext.current
    val notices by produceState<List<MlKitNotice>?>(initialValue = null) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val raw = context.assets.open(ASSET_MLKIT_INDEX).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(raw)
                val result = ArrayList<MlKitNotice>()
                val names = json.keys()
                while (names.hasNext()) {
                    val name = names.next()
                    val item = json.getJSONObject(name)
                    result.add(MlKitNotice(name, item.getInt("start"), item.getInt("length")))
                }
                result.sortedBy { it.name.lowercase() }
            }.getOrNull()
        }
    }
    NoticeScaffold(title = "ML Kit 第三方声明", onBack = onBack) { padding ->
        when (val list = notices) {
            null -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (LocalEInkMode.current) {
                    Text("正在读取…", color = Color.Black, fontSize = 13.sp)
                } else {
                    CircularProgressIndicator()
                }
            }
            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 20.dp),
            ) {
                item {
                    Text(
                        "以下 ${list.size} 项来自随包的 Google ML Kit OCR AAR 自带 third_party_licenses.txt。点击名称离线查看对应许可证/声明原文；Google ML Kit 本身适用 ML Kit Terms of Service。",
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = noticeMuted,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
                items(list, key = { it.name }) { notice ->
                    Text(
                        notice.name,
                        fontSize = 14.sp,
                        color = noticeInk,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(notice) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MlKitNoticeScreen(notice: MlKitNotice, onBack: () -> Unit) {
    val context = LocalContext.current
    val text by produceState<String?>(initialValue = null, notice.name) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = context.assets.open(ASSET_MLKIT_TEXT).use { it.readBytes() }
                val start = notice.start.coerceIn(0, bytes.size)
                val end = (notice.start + notice.length).coerceIn(start, bytes.size)
                String(bytes, start, end - start, Charsets.UTF_8)
            }.getOrNull()
        }
    }
    when (val value = text) {
        null -> NoticeLoading("ML Kit · ${notice.name}", onBack)
        else -> NoticeDocument("ML Kit · ${notice.name}", value, monospace = false, onBack = onBack)
    }
}
