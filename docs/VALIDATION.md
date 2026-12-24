# 样例验证记录

## 环境与范围

- **历史环境（旧机器离线验证）**：Windows（无 Android 虚拟化加速；真机未连接）。模拟器尝试：API 33 x86_64
  强制 TCG 后 6 分钟仍未 boot；API 26 x86 强制 TCG 后 qemu 直接以 `1073741845` 退出。因此当时无法进行
  设备端运行期验收；下述离线样例结果均来自该环境。
- **当前环境（2026-12-22 设备端模拟器验收）**：Windows 10 19045，AMD Ryzen 5 PRO 2500U，安装 Android Studio
  Rabbit 2 2026.2.2 Patch 3；Android Emulator 37.3.10.0（build 16970787），
  `system-images;android-35;default;x86_64` rev 2，AVD `repdf_api35`（Pixel 6 配置，Android 15/API 35，
  x86_64，RAM 3 GB）。`emulator-check accel` 确认 WHPX 可用。使用真实 APK、MuPDF JNI、ML Kit OCR 与
  ONNX Runtime Android 跑 `PipelineSmokeTest`，首轮 **2/2 通过**；加入专项回归后 **3/3 通过**（见下）。
- 验证对象：真正的 `:core` 代码（`DocumentAnalyzer` + `PageAnalyzer` + `ReflowBuilder`）。
- 输入：用 PyMuPDF 按与 App 相同的分析倍率渲染两个样例 PDF 的全部页面，导出页面尺寸与图片对象
  bbox；用 Windows 自带 OCR（zh-Hans-CN，词级 bbox）代替 ML Kit，将结果换算为页面 pt 坐标。
- 版面模型：`layoutonnx` 的 `LayoutDetector` 通过桌面 ONNX Runtime 加载同一份
  `pp_doclayout_s.onnx`（与 Android 用同一份 Kotlin 推理代码）；结果写成每页 `layout/*.tsv`，
  与 OCR TSV 一起输入 `:core`。
- 工具：`tools/validation/render_pages.py`、`winocr.ps1`、`build_tsv.py`，
  `:layoutonnx:test`、`:core:validateSamples`（`ValidationCli.kt`）。
- 产物：`build/validation/core_report.txt`。
- 结论边界：离线结果验证的是**读序/段落/标题/列表/表格/公式/图注/分组**这些核心逻辑在真实样例页面上的表现。
  MuPDF JNI 取像素、ML Kit OCR、ONNX Runtime Android 现已在模拟器上通过 `PipelineSmokeTest`；物理真机及
  人工视觉/交互验收仍未完成。

## 最新结果（2026-12-24 第十轮，0.2.1）：应用内GitHub仓库链接与发布归档

- 首页底部新增“项目源代码 · GitHub · pfc1999/repdf-reader”按钮，通过Compose `LocalUriHandler`调用系统
  外部浏览器打开仓库URL；不需要新增网络权限。模拟器截图`build/feature-github-link.png`显示按钮位于首页页脚、
  与背景/文字对比清晰。实际点击后前台Activity为`org.chromium.webview_shell/.WebViewBrowserActivity`，地址栏文本
  精确为`https://github.com/pfc1999/repdf-reader`；按返回后回到`com.repdf.app/.MainActivity`。
- README顶部加入仓库链接；`docs/RELEASING.md`归档为完整的GitHub发布手册（触发器/版本/Secrets/权限/
  签名/验收/故障处理）。手册更新和README链接只提交本地，不推送、不触发Actions。
- 版本升**0.2.1 / versionCode 4**，同步当前版本文本、应用内随包组件清单标题和发布说明
  `docs/release-notes/v0.2.1.md`。第三方依赖/许可证集合未变（115坐标、6个随包license资源）。
- 发布前回归：core JVM **58/58**、app JVM **4/4**、API35设备 **12/12**，设备测试时间**122.44秒**，
  0 failures/0 errors/0 skipped。第一次设备任务遇到模拟器进程已退出（No connected devices），重启
  `repdf_api35`后完整重跑通过；不记录为代码失败。
- 发布动作：提交/推送`main`后等CI成功以缓存Gradle依赖，再推`v0.2.1`标签；Release工作流在ubuntu-latest
  构建、生产密钥签名、apksigner验签并创建GitHub Release。**已成功**：CI #5和Release #5完成，Release用时
  2分22秒；Release页含`repdf-0.2.1-release.apk`（约158MB）、`SHA256SUMS.txt`及两个源码包。APK的GitHub
  asset SHA-256为`c78b06f7e2fd5a9befdff9218d78c6a2d31fce9ee1f60f547175b8b343b6728b`，下载的SHA256SUMS.txt
  与APK文件名/哈希一致。标签v0.2.1指向提交634bd12。

## 2026-12-24 第九轮结果（0.2.0）：段落接续与孤立列表纠错

- **满行/近满行未终止续段**：`PageAnalyzer.isNearlyFullLine` 以当前分栏两侧为基准，容差=字号×2.25（约2个字宽），
  同时要求行宽覆盖栏宽减容差、右边界距栏右不超容差。上一行满足该几何条件且无结束标点，后续只在同一leaf、
  字号/间距/缩进等其他检查通过时继续同段；下一行的假首行缩进不再单独切断。明显段距/pitch、字号变化、终止标点、
  真正短行、列表新项仍分别按原逻辑处理。`lastLineNearlyFull` 记入布局块并传到Reflow块供后续/跨页阶段使用。
- **孤立列表误判**：一段中一行以短横线/编号等列表标记开头时，只有“上一行满行且未结束 + 下一非空文本存在且不是
  另一个列表标记”才视作普通段落的续行。判断发生在`PageAnalyzer`的段落builder中，因此得到的`LayoutBlock.type`
  直接是PARAGRAPH，debug覆盖层和Reflow产物一致；没有事后删块或拼扫描token。前瞻支持同leaf及相邻reading-order leaf；
  图片/公式/表格的`FlowItem.Obj`是屏障。连续列表项、结束标点（含冒号）之后的单条列表保留LIST；未满足正向证据的
  孤立列表仍保守保留，不因“夹在两个段落之间”这一条条件就强行吞并。
- 新增5个core用例：①满行未终止后接假缩进仍1段；②句号终止/无满行证据的短行仍各自成段；③只差约2字宽（475/500，
  容差27）仍续段；④P–孤立LIST–P中短横线误判行被吸收回上段，布局块无LIST、后续独立段不被吞；⑤冒号后单条列表、
  连续两项列表保持LIST。原列表参考条目、跨页续段、OCR等用例全部保留。
- 自动回归：`:core:test` **58/58**、`:app:testDebugUnitTest` **4/4**、`:app:connectedDebugAndroidTest --offline`
  **12/12**通过，设备测试总计 **123.321秒**（0 failures/errors/skips）。版本未改，仍 `versionName=0.2.0`、`versionCode=3`。
- release重新离线构建成功，路径不变`app/build/outputs/apk/release/app-release-unsigned.apk`，165757472字节，新SHA256
  `8C00FD0C31EDA17F83C32CE9866915BEE0DA61752FFC464DA5A57F0011ABF8B4`；aapt2确认0.2.0/code3，sample条目0、licenses 6项。
  产物仍unsigned，正式发布须生产签名。

## 2026-12-24 第八轮结果（0.2.0）：标题比例、移除页、边距、标准PDF来源、切字显示

### 自动回归

- JVM：`:core:test` **53/53**、`:app:testDebugUnitTest` **4/4**。新增3个core用例覆盖0–100%四向边界/至少1像素、
  REMOVE优先且不触发像素处理、STANDARD默认SOURCE与渲染选项；app新增 `ReaderSettingsTest` 2项验证 glyphDisplay 独立于预处理二值化。
- 设备（API35 debug，含测试样例）：`:app:connectedDebugAndroidTest --offline` **12/12**通过，147.858秒。
  新增 `AnalysisSettingsTest` 3项使用1,189字节的两页原生文本PDF fixture（Helvetica Type1，pypdf生成，位于androidTest assets，
  不随APK）：① SOURCE_TEXT页`PageKind.NATIVE`且forceRaster=false，RENDERED_IMAGE同页forceRaster=true并OCR为`SCANNED`；
  ② 规则移除原第1页后initialize返回1，prepare逻辑页0实际读取原第2页，输出content/meta.pageIndex=0且原生文字为page two；
  ③ 两页全移除时initialize返回0。原9项设备测试继续通过。

### 手工UI验证（debug，API35）

1. **标题比例**：Aa设置显示 `标题/正文比例 1.30×`，滑块代码范围改为1.00–2.00×、19个中间步进（0.05），渲染coerce同步；
   非标题/标题层级公式仍可调，1.0时均回到1.0基准。
2. **边距**：规则卡四向滑块0–100；上边距数字框实际输入`100`后显示100、预览摘要出现“裁切”，失焦保留；左右/下结构相同。
   `CropMargins(100,…)`的JVM断言返回至少1×1的合法像素矩形。
3. **移除规则**：规则卡“页面操作”出现“裁切/校正后保留 / 移除页面”。选中移除后旋转/边距区隐藏，预览原页替换为
   “此页命中移除规则\n不会进入 OCR、版面分析、缓存或阅读结果”，摘要“命中规则1 · 移除页面（不参与输出）”
   （`build/feature-remove-rule.png`）。
4. **移除流程/空文档**：默认规则1–2页移除全部，点应用后缓存完成0页；重开缓存显示“所有页面已被移除”及“调整移除规则”，
   不再卡在“正在分析”（`build/feature-all-pages-removed.png`）。点调整仍显示原PDF“第1/2页”，预览占位；把结束页减到1并应用，
   解析进度“第0/1页→1/1”，既保留的仅原第2页且界面显示“第1/1页”，logcat `reader ready pages=1 cacheHealthy=true`。
5. **标准PDF处理来源**：预处理页可见“从源文件处理 / 从字体渲染图像处理”双Chip，选中后说明由原生提取切为“渲染整页→OCR/切字”，
   预览摘要出现“标准PDF按图像处理”（扫描样例仍走raster）。实际native两页PDF在仪器测试中验证SOURCE得到NATIVE、RENDERED得到SCANNED。
6. **OCR切字显示**：当前仅保留原第2页的扫描阅读页，Aa设置显示“OCR 切字显示：原始图像 / 二值化”。默认原始图为淡灰扫描字形
   （`build/feature-glyph-original.png`）；切二值化无需重新解析，约数秒后字形为纯黑粗字（`build/feature-glyph-binary.png`），
   页面/总页数不变，无FATAL。对照两截图内容和字形位置一致，仅切字来源像素变化。

### 0.2.0 release产物

- `versionCode=3 / versionName=0.2.0`；离线`:app:assembleRelease`成功，`app/build/outputs/apk/release/app-release-unsigned.apk`
  165757472字节，SHA256 `B98C7B2D74E01F489A9F4A33A51AB07A57E4AF5BCD67E1E2BA0F2E908FB1E89F`。
- aapt2：`versionName='0.2.0'`、`versionCode='3'`、release `bool/show_builtin_samples=()false`；tar：`assets/licenses/**`6项齐全、
  `assets/samples/**`0项。`app/build/`下debug key临时签名副本安装验证：Home无示例文档，声明页显示`Repdf 0.2.0`。
  正式发布需生产签名；当前产物仍是unsigned。

## 2026-12-24 第七轮结果：APK内声明页、release移除测试PDF

### 1. 应用内声明页面

- 首页新增“开源与第三方声明”。`LegalNoticesScreen` 可按设备实际安装包显示 `Repdf 0.1.1`，卡片披露 MuPDF（AGPL-3.0/商业）、
  Google ML Kit OCR（Terms of Service）、ONNX Runtime Android（MIT）、PP-DocLayout-S（Apache-2.0）、AndroidX/Compose/Kotlin/协程
  （Apache-2.0）、Play Services/ODML（Android SDK License）；外部链接只供用户浏览器打开，离线页本身不依赖网络。
- `app/src/main/assets/licenses/` 随debug/release一起打包：官方Apache-2.0全文11358字节、GNU官方AGPL-3.0全文34523字节、
  ONNX Runtime v1.20.0 MIT原文1073字节、运行时清单8170字节（115坐标，含版本/直接传递/许可证）、ML Kit官方第三方声明
  txt2382265字节 + json索引10706字节。ML Kit txt/json直接从随包`text-recognition-chinese:16.0.1` AAR提取；
  索引198项，UI按UTF-8字节start/length切片查看每项原文，不在主线程读2.4MB，不需要网络。
- 模拟器手工验证（debug APK）：主页“开源与第三方声明”进入声明主页面（截图`build/feature-third-party-notices-main.png`）；
  ML Kit索引实际显示198项（`build/feature-third-party-mlkit-index.png`）；点击Abseil显示Apache2原文（`build/feature-third-party-mlkit-notice.png`）；
  返回后点击MuPDF全文成功显示GNU AGPL3（`build/feature-third-party-agpl.png`）；滚到底查看组件清单显示115坐标
  （`build/feature-third-party-components.png`）。期间无FATAL。
- 该页只是工程披露，并非法律意见；`docs/THIRD_PARTY_LIBRARIES.md`已更新审计状态，页面与资产合并了此前“APK无独立通知交付”的缺口。

### 2. release移除两个内置测试PDF

- 用`git mv`把 `low_quality_scan.pdf`（907900字节）、`tables_formulas.pdf`（7076981字节）从`app/src/main/assets/samples/`
  移到`app/src/debug/assets/samples/`，只进入debug。新增`values/bools.xml`默认true与`src/release/res/values/bools.xml`false；
  HomeScreen按`R.bool.show_builtin_samples`决定是否渲染“示例文档”两张卡，release只保留打开PDF、缓存列表和声明入口。
- 实际构建`:app:assembleRelease --offline`成功（`lint.checkReleaseBuilds=false`，因为本机离线缓存缺lint-gradle31.7.3；
  发布CI仍应联网跑lint）。aapt2确认release `versionCode=2/versionName=0.1.1`、`bool/show_builtin_samples=()false`；
  debug对应`()true`。用tar检查：
  - debug APK 176413131字节：含`assets/licenses/**`与`assets/samples/{low_quality_scan.pdf,tables_formulas.pdf}`；
  - release APK `app/build/outputs/apk/release/app-release-unsigned.apk` 165741084字节：含`assets/licenses/**`，不含`assets/samples/**`；
    SHA256 `1B8888396916BD76A5A9DAD2F521740FE29D0C2936BE0434DBC55A68DE1D91CE`。
- 为验证release UI，使用Android debug keystore在`build/`临时签名同一release产物并安装（仅测试，`build/`忽略，不是正式发布签名）；
  首页只显示“打开PDF/缓存列表/开源与第三方声明”与说明页脚，不显示“示例文档/低质扫描件/带表格公式”（截图`build/feature-release-home-no-samples.png`）。
  **正式发布需由发布方用生产密钥签名**，当前仓库未配置生产release signing。
- 自动回归（debug，保留测试样例）：`:core:test` **50/50**、`:app:testDebugUnitTest` **2/2**、
  `:app:connectedDebugAndroidTest --offline` **9/9**通过（119.764秒，tests=9 failures=0 errors=0 skipped=0）。

## 2026-12-23 第五轮结果：页码范围直接输入、扫描上下标/下划线完整保留

环境：`repdf_api35` 可见模拟器，Android 15/API35；真机未连接。

### 1. 起止页码直接键入

- `PreprocessScreen.PageStepper` 的数字显示改为 `PageNumberField`（Compose BasicTextField）：数字键盘、最多5位、
  合法范围1..totalPages；非法/超范围红框不提交，失焦恢复当前有效值；合法输入即时更新规则并触发防抖预览。
  保留原 +/- 按钮。改起始时若新起始>旧结束，结束自动提高到新起始；改结束时若新结束<旧起始，起始自动降低到新结束。
- 模拟器在首次打开的预处理设置页点“+添加页码范围”后uiautomator看到两个 `android.widget.EditText`（无标签文本）：
  初值 `[1]`、`[2]`，截图 `build/feature-page-range-input.png`。键盘聚焦起始，清除后输入2，两字段变 `[2]`、`[2]`；
  再把结束清空输入1，两字段自动变 `[1]`、`[1]`，截图 `build/feature-page-range-typed.png`。
  此时仍停留在首次打开设置阶段，logcat无 `RepdfOcr/RepdfCache`，没有开始处理第一页。

### 2. 扫描字母上标/下标/下划线

- **问题来源**：`OnDeviceOcr.refineLine` 以像素列投影切字，但每个 `SourceElement` 的 y 范围一直是 MLKit OCR line box 的
  top/bottom；line box 常在下划线/下沉前的边界截断，且长下划线在列投影中填满字母间空隙，会把相邻字母并成一个run。
  UI `TokenFlowEngine` 又按固定行槽 y=`lineIndex*lineHeightPx+topOffsetPx` 绘制、Canvas高度=行数×lineHeightPx，
  负topOffset的上升字形会从首行顶丢出、超出lineHeight的下沉部分会在末行被裁或盖住下一行。
- **新增纯JVM `core/InkGeometry.kt`**：
  - `columnInkCounts`: 基础列投影照旧，但行高64%以下的底部区域，如果某行有连续暗像素长度≥max(8, round(0.85×行高))，
    视作下划线等横向装饰，仅不在水平分字的column逐列计数中累加该行；字形本身其他行仍计数，crop像素/垂直范围仍保留下划线。
    合成测试：下划线贯穿两个分离字母列时，未过滤 gap列计数>0；过滤后gap=0而两列字形仍>0。
  - `extendVerticalBounds`: 对每个OCR unit的实际x列范围，从原始line box上/下逐行向页面边界寻找该列范围内的暗像素。
    允许最多 max(2, round(0.16×行高)) 的空白间隔（跨过字形与下划线/偏移字母间的细缝），上下最多延伸
    max(3, round(0.38×行高))；连续空白超过tolerance即停止，不会一直拉到相邻正文行。只扩展line box外的墨迹，不收缩正常框。
    `refineLine`生成SourceElement时用扩展后的top/bottom /scale作为bbox；normal token不变，扩展token会在`OcrToken.crop`
    中保留 `crop.top<lineTop` 或 `crop.bottom>lineBottom`，CropLoader按新bbox重新裁切（InkMatte同样处理完整像素）。
    合成测试：上行外raised字形top=5（lineTop10）被保留；下行外lowered bottom=36（lineBottom30）与下划线bottom=34均保留。
- **`TokenFlowEngine` 垂直分配**：每行先算 `extraTop=max(0,-topOffsetPx)`、`extraBottom=max(0,topOffsetPx+heightPx-lineHeightPx)`；
  行origin = 上一行origin + lineHeight + 上一行extraBottom + 本行extraTop；placed.y=origin+topOffset；
  FlowLine.heightPx=lineHeight+extraTop+extraBottom；结果总高度=最后一行真实底。OcrFlowText的Canvas高度直接用layout.heightPx，
  drawImage仍按crop自然宽高/偏移绘制。普通无偏移token的extra=0，既有换行、标点禁则、居中、缩进高度不变。
- **纯JVM测试 45→50**：
  - `InkGeometryTest` 2项（下划线列过滤；上标/下标/下划线扩展边界）；
  - `TokenFlowEngineTest` +3项：首行负topOffset=-6的上标将行origin/正常token下移6，上标绘制y=0，总高36不裁；
    下标top26+高10超行槽6像素，首行占36并把下一行推到y=36，总高66；末行下划线token高35>行槽30时总高35仍完整。
  - 原TokenFlow8项、其他core35项全部通过；没有修改换行宽度算法。

### 最终回归

- `:core:test` **50 / 50** 通过；`:app:testDebugUnitTest` **2 / 2** 通过。
- `:app:connectedDebugAndroidTest --offline` **9 / 9** 通过（`tests=9 failures=0 errors=0 skipped=0`，170.202秒）：
  真实新扫描OCR/预处理、真实排版质量、缓存分块断点、旋转等全部回归通过。定向真实OCR测试 `PreprocessPipelineTest` 4项+
  `PipelineSmokeTest.lowQualityScanPipeline` 通过，`pixel-split lines/fallback`仍正常（默认新扫描38/35 fallback0）。
- 说明范围：本轮解决扫描OCR裁切图的上下标/下划线垂直截断；原生矢量字体run的baselineShift/文字装饰与真实PDF下划线专项
  未包含。上标/下标通常与所属拉丁词共用同一crop，按原像素相对位置保留；若OCR单独切出，也通过topOffset保留上浮/下沉。

## 2026-12-23 第四轮结果：首次处理第一页前必须经过预处理设置

环境同上，API35 可见模拟器。真机未连接，未做真机复测。

### 行为与实现

- **入口分流**：`ReaderRoute` 中 `startInPreprocess = cachedEntryId == null`。从首页选 PDF/示例（cachedId为空）以及
  缓存列表“重新处理”进入设置阶段；缓存列表“打开缓存/继续读取”有 cachedId，不进入设置，保持直接还原/续读。
- `ReaderViewModel.preparePreprocessSetup`：只创建 `PdfPageSource(path)` 作为预览源并读 pageCount；状态为
  `loading=false, processing=false, awaitingPreprocess=true, totalPages=N, settings.preprocess=初始/保存值`。
  不调用 ReaderSession.initialize/preparePage/analyzePrepared，不初始化 OCR/布局，不调用 DocumentCache.beginFresh/save，不做第一页分析。
  从“重新处理”进入时 `DocumentCache.suggestedReprocessPreprocess` 取 pending（若有）或 primary 最近保存的预处理设置预填。
- `ReaderViewModel.previewProcessed`：设置阶段没有 pageMetas，则对 `PdfPageSource` 每页首次调用 extractPage 取宽高、按
  `analysisScale` 缓存预览倍率，再走既有 `renderPreview`（原页+草稿 plan 的同一 PageImageProcessor）。后续每次滑块/开关只重算显示预览。
- `ReaderScreen`：`awaitingPreprocess` 时早返回全屏 `PreprocessScreen`，底部按钮为“应用并开始解析”；取消/系统返回调用
  `cancelPreprocessSetup`（取消 loadJob、关闭 previewSource、清预览倍率）后回首页。`applyPreprocess` 收到确认后清 awaiting
  并走正常 `load()`（首页 fresh）或 `loadForReprocess(entryId, overridePreprocess)`（重新处理，按本次设置创建/恢复pending）；
  `PreprocessScreen.applyLabel` 支持开始/重新解析两种文案。只有确认后才创建缓存目录、OCR与第一页进度。
- 处理中 `Aa 设置→页面预处理`仍禁用；完成后可从设置再次调整重解析。取消初始设置或取消重新处理设置不会产生任何新缓存。

### 手工验证（logs + 文件系统）

1. 安装新 APK、`pm clear` 后打开“低质扫描件”：约3秒后直接显示全屏页面预处理，预览为原扫描第一页，摘要“未应用任何处理”，
   顶部有上一页/下一页/第1/2页/跳转，底部“取消 / 应用并开始解析”。等待期间 logcat 过滤 RepdfOcr/RepdfCache/RepdfProgress
   全部为空；`run-as ls files`只有profileInstalled，没有 `repdf_cache`。这证明不是处理第一页后再弹出设置。
   截图：`build/feature-preprocess-before-first-page.png`。
2. 在设置页点底部“取消”：回到首页，仍“缓存列表（0）”，logcat 无 OCR/缓存/发布日志，files仍无repdf_cache。
3. 再次打开示例并在设置页点“应用并开始解析”：点击后约6秒首次出现 `RepdfOcr: page 0`，随即 `published 1/2 processing=true`，
   最终 `reader ready pages=2`、阅读页底部第1/2页，`files/repdf_cache/<sha256>/{manifest.bin,source.pdf}`出现；确认设置阶段已完成。
4. 返回首页（缓存列表1）→ 打开缓存：3秒后直接读到“第1/2页/低质扫描件”，没有 preprocessing 界面，无 RepdfOcr。
5. 缓存列表对已完成项点“重新处理”：进入页面预处理（预填已保存设置），按钮“应用并开始解析”，期间无OCR；点取消回首页，
   缓存列表仍1项，磁盘只有原manifest/source（无pending新generation），旧缓存完好。

### 最终自动回归

- `:core:test`：**45 / 45** 通过；`:app:testDebugUnitTest`：**2 / 2** 通过。
- `:app:connectedDebugAndroidTest --offline`：**9 / 9** 通过（`tests=9 failures=0 errors=0 skipped=0`，144.718秒）。
  本轮是 ViewModel/Compose 交互入口改动，原增量缓存、旋转、预处理、真实OCR/排版回归全部保持通过；
  设置阶段手动冒烟覆盖了“尚未处理/取消不产生缓存/确认才开始/缓存直接打开/重新处理可取消”这些ViewModel行为。

## 2026-12-23 第三轮结果：分块缓存、渐进发布、断点续读、三阶段流水线

环境：`repdf_api35` 可见窗口模拟器（Android 15 / API 35）。以下为当前最终实现；真机仍未连接，未做真机复测。

### 实现结构

- **缓存 v2**：`DocumentCache` 改为 generation + chunk，旧 v1 `pages/analysis.bin/meta.json` 不列出。目录：
  `filesDir/repdf_cache/<sha256(source)>/source.pdf`、`manifest.bin`、
  `generations/<gen>/chunks/chunk_<start6>_<end6>/{payload.bin,page_NNNN.png}`。
  `payload.bin` 保存该块每页的 `PageContent` 和 `PageMeta`（及格式版本），生效位图 PNG 同块。
  `CacheManifest` 保存 primary/pending 两个 `CacheGenerationInfo`，含预处理、状态、completedPages、chunks、bytes、时间。
- **提交协议**：writer 收到一页就在 `chunks/.tmp-UUID` 中编码 PNG，累计到边界后补写 payload，`FileDescriptor.sync`
  文件后把临时目录 rename 为正式 chunk，再在互斥区读 manifest→生产新 immutable manifest→临时文件写入+fsync→
  NIO `ATOMIC_MOVE, REPLACE_EXISTING` 替换 manifest。暂存或未入 manifest 的 chunk 永不参与 restore。
  首块 2 页；之后边界满足 `completed == 2 + k*10`，最后 `total` 提前收块；实测chunk names见测试。
  优雅取消的 writer `finally` 在 `NonCancellable+IO` 中 `flushPartial()`，未满块可落为 PROCESSING 断点。
- **断点模型**：primary 为唯一直接打开来源；primary PROCESSING 或 pending PROCESSING 可续。
  正常新处理若已有同预处理/页数 PROCESSING，就返回同 generation/completedPages；不同预处理重启并替换 partial primary。
  重新处理已有 COMPLETE primary 时创建 pending，旧版仍可正常打开；pending 每个块可续；完成最后一块时 manifest 原子
  将 pending 提升 primary/清空 pending，之后删除旧 generation（最后块提交前旧目录都保留）。清除只按安全 id 删条目。
- **读取**：`readGenerationPages` 只读 manifest 引用的 chunks，验证 payload版本/每页index/总 completedPages；
  `DocumentCache.load` 在 Default 上用页面级内容重算 `DocumentAnalyzer`+`ReflowBuilder`，不是持久化整本最终对象。
  完整缓存不启动 OCR/布局引擎；`CachedPageSource` 按 manifest 的每页 PNG 文件映射懒解码（64MB LRU），裁剪/调试图层同样可用；
  新预处理预览按需打开持久 source.pdf 的原始页。
- **三阶段并行**：`ReaderSession.initialize/preparePage/analyzePrepared` 将 MuPDF extract/render（含预处理）
  与 MLKit/ONNX 解耦；旧 `analyze` 仍顺序调用同一套阶段 API。`ReaderViewModel.runPipeline`：
  renderer（IO协程，预取下一页）→ `Channel<PreparedPage>(capacity=1)` → 单路 analyzer（每页OCR后layout）
  → 发布前缀 → `Channel<CacheWritePage>(capacity=2)` → writer（IO协程 PNG编码/序列化/落盘）。
  writer/渲染器可与下一轮 analyst 重叠，队列有界提供回压；不并行多个 OCR/ONNX 调用。`NONCANCELLABLE` finally
  在取消时冲刷并等待writer结束。
- **渐进发布**：ViewModel 在每页分析后更新 donePages/阶段；首张分析完立即发布，此后新增≥2页或末页发布
  `DocumentAnalyzer.analyze(prefix)+ReflowBuilder.build` 的前缀；发布与缓存块边界独立。第一张可读后 loading=false，
  state.processing=true 仍继续；底栏“已就绪 N/M 页 · 后台继续解析”，列表尾占位说明，最后才“全文完”。
  `CropLoader.updateMetas` 在同一实例/同一 token缓存上增加页元数据。Partial cache打开先发布已有页，再启动live session
  从 completedPages 继续。阅读器跳转在processing时只允许已就绪页；设置中预处理入口禁用直到完成。

### 手工运行证据（模拟器）

1. **首次打开先显示一部分**：清数据后打开“低质扫描件”（2页）。日志：
   `RepdfOcr: page 0: ...lines=38` → `RepdfProgress: published 1/2 processing=true`（底栏已就绪1/2、后台继续解析）→
   约5.7s后 page1 OCR → `published 2/2 ...正在写入本地缓存` → `committed 0..2 ... COMPLETE/2` → `reader ready pages=2`。
   在“已就绪1/2”阶段截图为 `build/feature-progressive-partial-content.png`：正文图已显示，底部明确显示
   “已就绪 1 / 2 页 · 后台继续解析”，不是整本完成页。发布后约0.5秒的早期截图 `build/feature-progressive-partial-reading.png`
   显示逐字裁切图仍在异步加载（浅灰占位）；约2.2秒的截图已实显。进入阅读页的时刻早于整本OCR完成。
2. **进程中断 + 缓存列表**：打开19页“带表格公式”，等日志首次 `committed 0..2 ... PROCESSING/2`（约17秒）后立刻
   `adb shell am force-stop com.repdf.app`。`run-as find files/repdf_cache` 只见source、manifest和一个正式chunk0..2（两PNG+payload），
   没有暂存目录。重启后首页“缓存列表（1）”；打开列表截图 `build/feature-cache-partial-resumable.png`：
   “带表格公式”“部分可读 2/19”“已落盘前2页…从第3页继续解析”，按钮“继续读取 / 重新处理 / 清除缓存”。
3. **断点续读**：点“继续读取”。4秒后截图 `build/feature-progressive-resumed-partial.png`：前两页正文可读，底栏
   “已就绪 2 / 19 页 · 后台继续解析”。logcat 中后续OCR首个是 `page 3`，随后 page4…page18（未重做page0/1/2），
   `published 4/19,6/19,...,12/19`；在page12处 `committed 2..12 ... PROCESSING/12`；之后继续到 `published 19/19`，
   `committed12..19 ... COMPLETE/19`，`reader ready pages=19`。续跑总耗时约64s（含每2秒adb轮询开销）。
4. **测试**最终：`:core:test` **45/45**、`:app:testDebugUnitTest` **2/2**；
   `:app:connectedDebugAndroidTest --offline` **9/9**，`tests=9 failures=0 errors=0 skipped=0`，149.654秒。
   `DocumentCacheTest` 2项：真实扫描（裁切3%左/5%上+二值化200）走真实 source位图+增量writer→finish→关闭live session→
   load deserialize并比对items/blocks/layout/pageContents/pageMetas/preprocess/缓存页/裁切/原始页预览→remove清磁盘；
   25页合成writer测试边界/续写/pending reprocess（见下）。

#### 25页 writer 状态转换（无OCR，纯增量）

| 操作 | manifest/可见前缀 |
|---|---|
| beginFresh，append页0、1（生成器内部从0计） | 自动提交 `chunk_000000_000002`，PROCESSING/2 |
| append页2后暂存，再 `flushPartial()` | 提交 `chunk_000002_000003`，PROCESSING/3（隐藏暂存变正式断点） |
| beginFresh 同预处理再次调用 | 返回同 generation/completedPages=3 |
| 新writer append页3..11 | 到页12提交 `chunk_000003_000012`（9页，因为从部分chunk边界续），PROCESSING/12 |
| append至页21、24 | 提交 `chunk_000012_000022`、`chunk_000022_000025`，最后一块后 COMPLETE/25 |
| beginReprocess创建新gen pending/0；append页0 + flushPartial | primary仍旧gen COMPLETE/25，pending 1；旧缓存load仍读旧gen |
| beginReprocess再次，续页1..24并finish | 返回同 pending gen/completedPages=1；primary变新gen COMPLETE/25，pending清空，旧gen目录已删 |

`DocumentCache.load` 在25页全部完成后也能反序列化（空文字页面只验证页数/元数据/chunk），再次证明页面级缓存可独立还原。

第三轮已知边界：未实现GPU、多个OCR实例并行或设备自适应并发（按用户要求只先做分块/渐进与阶段并行）；
发布前缀若未来页改变全局字体/跨页合并，已显示尾部可能被重算；逐字裁切图片异步加载造成短暂占位；
force-stop/断电不会执行finally，未提交的暂存页可能丢失，但此前已提交块/manifest安全；列表在进入时取快照，后台完成不会实时推送刷新。

## 2026-12-23 第二轮结果：预览跳转、旋转校正、本地处理缓存

环境同上：`repdf_api35` 可见窗口模拟器，Android 15/API 35。真机仍未连接，本轮全部结果均来自模拟器。

### 1. 预处理预览号码跳转

- `PreprocessScreen` 顶部预览条由 `上一页 / 第N页 / 下一页` 增加“跳转”；点击弹出与阅读页共用的 `PageJumpDialog`，
  只接受 1..总页数，确认后把 `previewPage` 设为输入值，防抖预览随后加载该页。
- 手工验证：第1页点“跳转”，把默认1改成2后确认，预览头变“第 2 / 2 页”，画面变为新扫描第2页；上一页按钮此时灰掉。
- 截图：`build/feature-preprocess-preview-jump.png`、`build/feature-preprocess-preview-page2.png`。

### 2. 每段范围的旋转校正（关闭 / 自动 / 手动，±45°）

- 模型：`RotationCorrectionMode {OFF,AUTO,MANUAL}` + `RotationCorrection(mode,manualDegrees)`；
  `PageRangeRule.rotation` 在首次匹配的规则随 `PageProcessPlan.rotation` 下传。`isActive` 手动须角度绝对值≥0.05°，
  自动总是启用；仅旋转（0边距、无二值化）也会让 `changesImage=true` 走处理管线。手动夹到 -45..+45°。
- 手动：UI滑块 -45..+45、整数步；正角度=顺时针，负角度=逆时针。实测选“手动”后拖到+9°，摘要
  “命中规则 1 · 手动旋转 +9°”，预览明显顺时针倾斜+白底扩画布；截图 `build/feature-preprocess-manual-angle.png`、
  `build/feature-preprocess-manual-preview.png`。
- 自动：`core/SkewEstimator.kt` 纯 JVM。用 Otsu 阈值选暗墨点，按面积下采样（目标约15万采样点），
  将暗点按候选角做水平投影，以桶计数平方和衡量行对齐；先 -45..+45 每1°粗搜，再在最佳±1.25°内0.25°/0.05°细化；
  返回需顺时针旋转的带符号校正。|angle|<0.12° 或比0°得分改善≤1%则判0。实测预览真实扫描正立第2页日志
  `auto deskew page=1: 0.00 deg`、摘要“命中规则 1 · 自动旋转”；改为手动可绕开估计偏差。
- 位图：`PageImageProcessor.apply` 顺序 **旋转→裁切→二值化**。旋转使用 `Canvas+Matrix` 围绕中心，新白底画布为
  `ceil(|w cos|+|h sin|) × ceil(|w sin|+|h cos|)`，保留四角（外露白角），后续裁切百分比以旋转后的画布宽高计算。
  修正了上一轮“先裁切后二值化、按原页宽高百分比”的说明；无旋转时与原行为相同。UI顶部说明、规则标签已更新。
- 自动化：
  - 核心新增3测试：规则优先携带手动/自动设置与范围归一化；正立合成页估计约0°；合成顺时针+8°/逆时针-6°
    栅格分别估计 -8°/+6°（±1.2°容差）。合计 core **45 通过**。
  - 设备 `manualRotationExpandsCanvasAndAutoEstimatorFindsSignedTilt`：手工30×20图旋转45°得36×36白角；
    用 Android Canvas 将文字块实际倾斜+8°，估计 **-8.10°**（需反向回正），再走 `PageImageProcessor` 自动模式输出扩大；
  - `manualRotationIsAppliedBeforeOcrThroughTheRealReaderSession`：真实新扫描两页规则手动5°无裁切，处理后页尺寸
    等于由原始渲染按公式计算的扩大尺寸，OCR 两页行非空，`renderPage` 同尺寸。全部8项设备测试通过。
- 截图：`build/feature-preprocess-rotation-controls.png`、`build/feature-preprocess-auto-preview.png`。

### 3. 本机处理缓存与缓存列表页

- 持久目录：`filesDir/repdf_cache/<sha256(源PDF)>/`，包含 `source.pdf`（原PDF副本）、`pages/page_NNNN.png`
  （按该页 meta.analysisScale 渲染的生效位图，含预处理的旋转/裁切/二值化）、`analysis.bin`（Java对象序列化：
  ReflowDocument、DocumentLayout、PageContent、PageMeta、实际 PagePreprocessSettings）、`meta.json`
  （格式版本、标题、页数、时间、大小、处理方式摘要）。所有核心模型、RectF、PageMeta、预处理设置实现 Serializable。
- 正常分析成功后 `ReaderViewModel.load` 在标记可读前调用 `DocumentCache.save`（失败只记 `RepdfCache` 警告不影响阅读）。
  先写 `.tmp-UUID` 暂存目录（含源PDF、每页PNG、payload、meta），再在互斥区改名发布；同一 SHA-256 已有目录先改名备份，
  新目录发布成功才删除备份（重新处理失败不破坏旧缓存）。相同源PDF只占一条。
- 列表页：首页原“打开 PDF”下新增 `缓存列表（N）` 按钮，独立 `CacheListScreen` 显示空态或每项：
  标题、页数、处理日期时间、源文件大小、处理方式、缓存大小；每条有“打开缓存 / 重新处理 / 清除缓存”。
  截图 `build/feature-home-cachelist-button.png`、`build/feature-cache-list.png`、`build/feature-cache-reprocessed.png`。
- 打开缓存：`ReaderViewModel.loadFromCache` → `DocumentCache.load` → `CachedPageSource`（PNG + LRU），
  `CropLoader` 改为依赖 `PageBitmapSource` 接口（live MuPDF 与缓存页共用）；预览新参数时 `CachedPageSource.renderPreview`
  才按需打开缓存里的 source.pdf 原始页。手动实测点“打开缓存”后约3.6秒（含 uiautomator 轮询开销）出现阅读页，
  打开后 logcat 没有新的 `RepdfOcr: page`；阅读页正常、调试图层框/裁切块正常（`build/feature-cache-open-reader.png`、
  `build/feature-cache-debug.png`）。重新处理：实测约11秒后重新显示，logcat 有新的两页 OCR，列表时间从11:42更新11:44，
  仍为同一个源目录/一项。清除缓存：实测该目录被删除、列表显示“还没有处理缓存”；其他条目逻辑为仅按id删除。
  自动化 `DocumentCacheTest`：真实新扫描带裁切+二值化分析→保存→关闭live session→加载并逐项 assertEquals
  （document items/blocks、layout、pageContents、pageMetas、preprocess）→缓存页/裁切可用→删除后 list无id/load为null/目录不存在。
  首次处理到可读约9–14秒（包含OCR、模型、渲染、写缓存），远大于缓存打开。

### 4. 最终测试结果

- `:core:test`：**45 / 45** 通过。
- `:app:testDebugUnitTest`：**2 / 2** 通过。
- `:app:connectedDebugAndroidTest --offline`：**8 / 8** 通过（`tests=8 failures=0 errors=0 skipped=0`，121.529秒）：
  `PipelineSmokeTest` 2、`ReflowQualityTest` 1、`PreprocessPipelineTest` 4、`DocumentCacheTest` 1。
- 仍为 API35 模拟器验收；未做本轮真机复测。自动旋转为启发式（纯文字/空白/强表格线的偏差可切手动）；
  缓存不持久化阅读字号/主题，只保存预处理设置；清除只删该缓存目录，应用私有源PDF副本在缓存目录内，所以清除后需重新选原文件。

## 2026-12-23 第一轮结果：页码跳转、样例替换、页面预处理

环境：`repdf_api35` 可见窗口模拟器，Android 15/API 35，WHPX。真机在前一轮已测，最新字形对齐修复尚待真机复跑。

实现与实测：

- **页码跳转**：连续重排阅读页底部常驻“第 N / 总页数 页”与“跳转页码”；调试图层保留上一页/下一页并新增“跳转页码”。
  对话框只接受 1..总页数，非法/空输入给出行内错误；重排视图用 `LazyListState.scrollToItem` 跳到首个覆盖目标页的 item，
  当前页由首个可见 item 的页号实时计算。实测从页2跳到页1，底部变为“第1/2页”；调试图层输入2后标题变为
  “调试图层 · 第2页”。截图：`build/feature-jump-dialog.png`、`build/feature-debug-overlay.png`、
  `build/feature-debug-page2.png`。
- **新低质量样例**：`samples/low_quality_scan.pdf` 与 `低质扫描件2.pdf` SHA-256 相同
  （`728C79072D98FB7163A65CED72E0A0D9C7A05771F4B29A3243581B8C7501CE0A`），2 页、无文本层、595.276×841.89 pt。
  模拟器日志 `pixel-split lines=38/35, fallback=0`；新内容布局结果 `blocks=12 items=12 kinds={FIGURE=9, HEADING=3}`，
  所以旧的 `lowQualityScanPipeline` “至少一个 PARAGRAPH”断言不再适用并已移除；仍检查进度、每页 OCR 行非空、
  SCANNED、crop token 与重排 item。新扫描件 OCR/全页版面本身并非本轮调参重点。截图：`build/new-scan-reader-final.png`。
- **页面预处理模型**（`core/.../PagePreprocess.kt`）：规则包含 id、起止页（1-based、含端点）、scope（ALL/ODD/EVEN）、
  CropMargins（上/下/左/右，整数百分比 0–40）；匹配时按规则添加顺序取第一条，所以重叠页以首次规则为准，后加规则即使
  有不同范围/边距甚至零边距也不会覆盖。二值化独立全局：若没有裁切规则仍可全页二值化。`toPixelCrop` 由原渲染尺寸计算
  round 后的像素边界，并保证至少留下1×1区域。二值化 `luma <= threshold` 为黑；8-连通黑色分量像素数 **严格小于**
  minSpecklePixels 的清除，0/1 不过滤。
- **真实位图处理**（`app/.../PageImageProcessor.kt` + `PdfPageSource`）：按页面解析 plan，第一轮为裁切再二值化
  （第二轮已扩展为先旋转校正→裁切→二值化，见上）；
  处理后页面作为光栅 SCANNED 走 OCR + 版面模型（不再使用原 PDF 文本层）。`PdfPageSource` 的显示缓存按 plan 缓存处理图像，
  `cropPage/renderPreview` 与 OCR/布局使用同一处理结果；预览绕过当前生效配置对原页重新应用草稿。
- **预处理设置界面**（`Aa 设置 → 页面预处理`）：全屏页面显示实时预览（上一页/下一页，当前规则摘要），可添加/删除多条规则，
  ± 调起止页，选择全部/奇数页/偶数页，四条边距滑块；下方二值化开关/阈值滑块(0..255，默认200)/最小污点滑块(0..200，默认4)，
  底部“取消 / 应用并重新解析”。参数变化后140ms防抖刷新预览；预览/最终共用处理器。第一轮只保存在当前
  阅读 ViewModel；第二轮已新增旋转选项、预览页跳转，并把应用后的设置随结果持久化到本地缓存。
- **手工冒烟**：在新扫描件上 `Aa设置→页面预处理→添加页码范围→上边距约4%→启用二值化(默认200)`，预览从彩色/灰度原页变为
  裁去顶部的黑白页面；点“应用并重新解析”后 OCR 日志页0/1为39/34行，阅读页/调试图层均显示处理后的黑白内容（页1状态）。
  截图：`build/feature-preprocess-empty.png`、`build/feature-preprocess-rule.png`、
  `build/feature-preprocess-crop.png`、`build/feature-preprocess-crop-binary.png`、`build/feature-preprocess-applied.png`。
- **自动化结果**：
  - `:core:test`：**42 通过**（原35 + `PagePreprocessTest` 7：重叠先定义、奇偶范围、零边距优先、二值化全局、百分比裁切、阈值/8连通污点、strict面积）。
  - `:app:testDebugUnitTest`：**2 通过**（真实粗体标题 runs 的字形 DP 对齐，含粘连 MV 与拆分 扑；干净1:1文本）。
  - `:app:connectedDebugAndroidTest --offline`：**5/5 通过**（`tests=5 failures=0 errors=0 skipped=0`，107.89秒）：
    原两项 `PipelineSmokeTest`、两项新增 `PreprocessPipelineTest`、原 `ReflowQualityTest`。`PreprocessPipelineTest` 验证：
    20×10合成图裁切后16×8、仅保留9个3×3黑像素、1px污点清除、只输出黑白；真实新扫描件用两条奇偶优先规则
    得到 page1=`476.0×673.4545`、page2=`595.2727×757.8182`（80%宽高 vs 原宽90%高，后加20%全范围规则被忽略），
    二值化200后 OCR 行35/34、文档有重排 item、坐标均在处理页范围内、生效页只含黑白、preview与生效page不同但同源。

限制/后续：预处理对已处理页面全部走光栅 OCR（原生文本页也会转扫描路径）；原 PDF 矢量图/图片的高级对象角色不再使用；
参数未持久化；默认阈值200是对新样例预览观察的起始值，不同扫描件应通过滑块自调；小字号公式/上下标的 OCR 可能受二值化影响。

## 首轮设备端验收（2026-12-22 21:13）

设备：`repdf_api35(AVD) - 15`，Android 15 / API 35，x86_64 AOSP `default` 镜像。

执行（首次在线获取 androidTest 依赖，随后可缓存）：

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest --no-daemon --console=plain
```

结果：**BUILD SUCCESSFUL，tests=2，failures=0，errors=0，skipped=0，总耗时 47.694 秒**。

| 测试 | 耗时 | 设备端日志输出 |
|---|---:|---|
| `lowQualityScanPipeline` | 5.275 s | `SMOKE lowQuality: pages=2 blocks=12 items=12` |
| `tablesFormulasPipeline` | 41.062 s | `SMOKE tables: pages=19 blocks=210 items=125 groups=19` |

- 扫描件测试证明 ML Kit 中文 OCR 在模拟器返回了非空行，页面均为 SCANNED，重排含 crop token 与 PARAGRAPH。
- 表格公式测试证明 19 页全部加载；`layoutHints` 非空断言通过，logcat 显示 APK 加载
  `lib/x86_64/libonnxruntime4j_jni.so`，说明设备端 PP-DocLayout-S 推理真实执行；CAPTION、keep-together、
  第 5 页图/表、第 8 页公式原子块断言全通过。ONNX 的 `CleanUnusedInitializersAndNodeArgs` 仅为警告。
- 测试后 `adb install -r` 实测安装成功，`MainActivity` 冷启动成功并显示首页；点击“低质扫描件”可进入
  阅读页并显示 OCR 重排内容。截图：`build/repdf-home-emulator.png`、`build/repdf-reader-emulator.png`
  （构建产物、被 Git 忽略）。
- **手工视觉检查发现的问题**：阅读页有文字在屏幕右侧截断、OCR 碎片/段落断裂、裁切块大小不一等观感问题；
  无崩溃。冒烟断言全部通过不等于 UI 质量验收通过，需继续调 OcrFlowText/裁切/段落逻辑。
- 测试报告：`app/build/reports/androidTests/connected/debug/index.html`；
  XML：`app/build/outputs/androidTest-results/connected/debug/TEST-repdf_api35(AVD) - 15-_app-.xml`。

## 前一轮结果：`带表格公式.pdf` 逐字重排专项（2026-12-22 晚间）

按用户要求暂不处理低质扫描件，集中修复另一份样例的阅读效果。首轮截图暴露的问题及根因：

1. **整行被裁切**：ML Kit 中文一个 `Text.Element` 往往覆盖整句（中英混排仍是一个框）；
   旧 `PageAnalyzer.splitReflowUnits` 只在纯 CJK 时拆字，中英混合/含标点的整句被当成一个不可拆 token，
   宽度约 1800–2300 px，远超 975 px 阅读列，Canvas 右侧直接截断。
2. **英文单词被拆开**：仅用像素间隙猜词边界会把 `hybrid / distribution / Tongli` 等斜体字母间缝隙误当成空格。
3. **正文行大小不一**：以前用每行各自的 OCR bbox 高度作为字号归一基准；不同上升/下降笔画和噪声导致相邻行
   字号波动。跨页合并的两个块还各自沿用本块基准。
4. **大标题断裂**：同一标题的两个紧邻 OCR 行被识别成两个 HEADING 块，分别换行且中间出现空洞；1.65× 标题
   字号还把末字单独挤到第三行。

修复：

- `OnDeviceOcr` 保留 ML Kit 识别的文字/行框，在 2.75× 分析位图上按列投影（Otsu 阈值）求真实字形 runs。
  汉字按单字形确定性裁切（含左右半字距，字符间由真实字形边界拼接）；英文按 OCR 空格为主要词边界，
  对 `Transformer,PET)` 之类的标点断点再做拆分/空格；不再使用 ML Kit 不准确的 Symbol 框，也不整行缩放。
  识别字符数与投影 runs 数不一致时有确定性合并/补齐策略；投影不可用才回退原 ML Kit 元素几何拆分。
  本次 19 页日志均为 `pixel-split ... fallback=0`。
- `TokenFlowEngine` 改为按合法断点取整行；标点禁止行首时把前一 token 一起推到下一行（push-out），
  非断 Latin 串整行放不下时允许强制换行，换行处丢弃源空格宽度。另对极少数单个超宽 token 由渲染层按列宽缩放兜底。
- `PageAnalyzer.buildTokens` 以每个段落/标题的 OCR 行高中位数作为整个块的统一字号基准；
  `ReflowBuilder` 跨页合并扫描段落时统一采用一个基准。
- 相邻同层级、垂直间隙 ≤ 最小行高 45% 的标题行合并为一个标题块（保留内容，选居中布局），避免标题被拆散。
- `ReaderSettings.headingScale` 新增“标题/正文比例”滑块（1.05×–1.80×，默认 **1.30×**），
  H2/H3 相对 H1 分别按 0.62/0.34 比例派生；正文固定为字号设置的基准大小。运行中实测从 1.30× 调到 1.60×，
  标题重新变为三行而正文大小/行距不变；设置截图 `build/repdf-settings-heading.png`、`build/repdf-tables-heading-160.png`。

最新自动化结果：

- JVM：`:core:test` **35 个测试通过**（+8：混合 OCR 单元、标点 push-out/不可断串/空格丢弃、标题合并、段内字号归一、显式词间距等）。
- 设备：`:app:connectedDebugAndroidTest --offline` 共 **3 个测试全部通过**（`tests=3 failures=0 errors=0 skipped=0`，总耗时 117.68 秒）；
  新增 `ReflowQualityTest.tablesSampleUsesPerGlyphWrappingAndStableTypography` 用真实 ML Kit token/裁剪图验证：
  `QUALITY tables: blocks=179 tokens=9594 overflow=0 titleLines=2`，并断言 Fig. 1 英文还原为
  `Fig. | 1 | AC | and | DC | hybrid | distribution | system | in | Tongli | Suzhou` 等独立单词。
- 手工验证截图：`build/repdf-tables-final-top.png`（默认 1.30×，大标题两行居中、正文行高/字大小一致、无右截断）、
  `build/tables-fixed3-caption.png`（正文与英文图注）、`build/repdf-tables-figure2-final.png`
  （表2/图2仍为完整原子裁切块，周围正文逐字重排）。

仍待继续改善（不影响上述测试通过）：

- OCR 本身会把少量英文词识别成带空格的碎片，例如 Fig. 2 的 `Topo l ogy`；不影响字形完整，但需要词典/上下文合并或换 OCR 结果后处理。
- 个别正文段落仍被拆得偏碎（如摘要后的“拓扑及其端口…”成新块），属于版面段落合并/缩进阈值问题，下一步按目标样例继续调。

## 离线核心验证结果（旧机器）

| 样例 | 页数 | 重排 item | 重排块 | keep-together item | 分组 |
|---|---:|---:|---:|---:|---:|
| `低质扫描件.pdf` | 2 | 8 | 8（1 标题 + 7 段落） | 0 | 0 |
| `带表格公式.pdf` | 19 | 105 | 192 | 12 | 19 |

`带表格公式.pdf` 的块类型分布（含版面模型提示）：
`HEADING=14, PARAGRAPH=82, CAPTION=41, TABLE=2, LIST=27, FORMULA=9, FIGURE=17`。

版面模型检测（21 个渲染页）：共 233 个检测；2 个页面命中 TABLE，6 个页面命中 FORMULA；
低质扫描的第 1 页书名被模型误判成 HEADER（score 0.54），因此融合策略不直接采用 HEADER/FOOTER 提示。

抽查结果：

- 第 1 页：两行大标题识别为 level-1 标题；作者与单位合并为正文块；摘要段落正确合并；`0 引言` 为小节标题。
- 第 2 页：图 1 的中文/英文图注都识别为 CAPTION，并绑定到图片对象；`1 10kV-3MV·A 四端口 PET 电路拓扑设计` 为标题。
- 第 5 页：`表 2 PET 电路参数` 与 `Tab. 2 Parameters of PET` 均识别为图注，与图片块同组，图片块类型被改为 TABLE
  （裁切范围覆盖整张表）。
- 第 7 页：图 5 图片 + 中英文图注 + 正文引用段落进入 keep-together 组。
- 第 8 页：`（2）`、`dca（3）`、`（5）` 等式号与相邻公式图片合并为 FORMULA 原子块；公式图片内部被 OCR 识别出的
  小片段被排除在正文流之外。
- 第 9 页：`（6）`、`（8）`、`（11）` 等公式图片成为 FORMULA；标题识别不再把页首普通正文当成标题。
- 第 12、14 页：图内坐标轴刻度 `30/45/60`、`500/250` 被页脚区域规则排除（它们本来也在图片对象内）。
- 第 16–19 页：`[ 2 ]`、`[ 3 ]` 等参考文献条目（含 OCR 插入的空格）识别为 LIST；部分括号 OCR 错误的条目仍是 PARAGRAPH，
  属于识别质量限制。
- 低质扫描件：OCR 识别出的行框很紧、行间 blank 较大；修正后按行距 pitch 合并段落，第 1 页 1 个标题 + 4 个段落，
  第 2 页 3 个段落（共 8 块）。
- 版面模型提示：第 8 页模型把公式 (2)(3) 合并为一个 cluster、把 (4)(5) 合并为另一个 FORMULA，避免
  式号孤立成 LIST；第 9 页多个公式图片都被标成 FORMULA；第 5 页 TABLE 提示与 PDF 图片合并后，中英文
  表注仍保持 CAPTION 并绑定到 TABLE（使用图片自身 bbox，模型框过大也不会把表注切进裁切区）。

## 验证中发现并已修复的问题

1. 扫描页 OCR 的 line bbox 贴合字形，底部到下一行顶部的间隙天然很大；旧规则把它当段间距，导致“每行一段”。
   改为按 top-to-top 的 baseline pitch（并取段内中位数）判断，配合缩进/短行规则。
2. OCR 行框高度可噪声抖动 20–50%，仅按字号比判定标题会把普通正文标成标题。扫描页改为“字号比 + 结构证据
   （孤立叶子/居中/编号）”，并增加“页面最顶部、孤立且略大”的标题规则；同时排除页面内容上方还有公式/图片的
   情况。
3. OCR 会把一行拆成多条 line（上标引用如 `[12-13]`、被行内公式隔开的左右片段）。新增同一视觉行合并；
   多栏页通过页中线穿越统计避免跨栏合并。
4. 行内公式图片附近被 OCR 识别出的式号 `（2）` 被误当作 LIST 段落。新增式号识别及与图片对象的配对，
   整块并入 FORMULA 裁切。
5. 图注绑定只比较块序号，可能跨页误绑（页坐标不可比）。增加必须同页；`表 N` 图注会把图片块标为 TABLE。
6. 引用链接最初使用传递 union-find，一段正文引用多张图时会把多个图表组串成跨多页巨组。改为每个引用段落
   只挂到最近的一个图表组。
7. OCR 在 CJK 字间、英文逐字母间插入空格，固定 `F i g. 2`、`图 1`/`Tab. 2` 与列表标记的匹配。
   在文本归一化时去掉 CJK 字间空格和逐字母空格。
8. 图注/标题的“居中”判断在单行叶子上恒真或过于宽松，导致正文行被误判为图注/标题。收紧居中宽度与
   页面中心容差，并增加与图片/表格对象的垂直距离窗口。
9. 版面模型提示接入后的误用：低分 `doc_title`（页面 18 的参考文献区）会把引用条目标成标题，改为
   类型相关置信度阈值（doc_title ≥ 0.50、paragraph_title/图注 ≥ 0.45、formula_number ≥ 0.40）；模型把页首
   书名误判成 header，故不使用 header/footer 提示；把行内公式提示误当原子块会把正文行切成碎片，增加
   “小且落在更宽 OCR 行内”的 FORMULA 簇过滤；模型 TABLE 框偏大把表注吞进裁切区，改为与 PDF 图片
   合并时使用图片自身 bbox。

## 仍存在的已知问题（样例中可观察到）

- Windows OCR 对公式识别质量有限；部分公式图片没有可识别的式号，保留为 FIGURE 原子块（仍不会被拆开）。
- 个别参考文献条目的括号被误识别为 `〕`/`」`/`引`，因此没进入 LIST 规则，显示为 PARAGRAPH（仍按正常段落换行）。
- 图注/引用 keep-together 组在少数地方跨度较大（含中间块）；超过 24 块时不合并，避免单 item 过长。
- 公式内部仍可能被 OCR 识别出小碎片，目前靠“在图片对象内”规则剔除；非图片形式的公式仍依赖启发式。
- ML Kit 中文 OCR 已在 Android 15 模拟器通过冒烟，但其输出格式/质量与 Windows OCR 不同；模拟器手工检查已见
  截断/碎片问题，仍需在物理真机复测并据此调参。
- 端上 PP-DocLayout-S 在 480×480 拉伸输入下对低分/重叠类别的区分仍有限：模型给的 FORMULA 簇有时把
  两个公式合并（仍是完整原子块，但粒度偏粗），少数 figure 会被标成 formula（按尺寸降级为 FIGURE）；
  模型不区分图内文字与正文时仍需几何规则兜底。

## 复现

```bash
python tools/validation/render_pages.py
./gradlew :layoutonnx:test
powershell -NoProfile -ExecutionPolicy Bypass -File tools/validation/winocr.ps1
python tools/validation/build_tsv.py
./gradlew :core:validateSamples
```

（Windows OCR 需要系统安装 zh-Hans-CN 识别语言；PyMuPDF 需单独安装。）
