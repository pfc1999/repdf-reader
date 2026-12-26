# Repdf — 端上 PDF 重排阅读器（MVP）

GitHub 仓库：<https://github.com/pfc1999/repdf-reader>

把 PDF 重排成电子书式的连续阅读视图。核心是一套 **“原页裁切 + 几何重排”** 的流水线：
OCR 不负责重新打字，只负责给出字符/词的位置和读序；最终显示的文字是原页高分辨率渲染图中切出的
文字片段（token），在新行宽下缩放、切割、拼接。有可用文本层的原生 PDF 则走混合渲染：
文字用 Compose 矢量重排，公式/表格/图片用原页裁切。

## 版本与下载

当前版本 **0.2.2**（`versionCode = 5`），支持 Android 8.0/API 26 及以上。release 按 ABI 分包为
`arm64-v8a`、`armeabi-v7a`、`x86_64`，每个安装包只包含对应架构的 MuPDF、ONNX Runtime 与 ML Kit OCR 运行库。
正式安装包由 `.github/workflows/release.yml` 在推送 `v*` 标签时从对应源码构建，
使用仓库 Secrets 中的生产密钥签名并发布到 GitHub Releases；同时保留 SHA-256 校验文件。发布与签名配置步骤见
[docs/RELEASING.md](docs/RELEASING.md) 和 [tools/sign-release.ps1](tools/sign-release.ps1)。

这是一个可工作的 MVP：复杂扫描件仍可能受 OCR、公式识别和版面模型准确率影响；离线性能与内存占用取决于设备。
所有 PDF 处理均在设备本地完成，应用没有网络权限，不上传文档。

## 技术栈

| 层 | 选型 |
|---|---|
| 语言 | Kotlin 2.0 |
| UI | Jetpack Compose + Material 3 |
| PDF 解析/渲染 | MuPDF 1.26.12（`com.artifex.mupdf:fitz` AAR，JNI 原生库） |
| OCR | ML Kit 中文文字识别（bundled 模型，端上离线） |
| 版面检测 | PP-DocLayout-S ONNX（4.7 MB，Apache-2.0）+ ONNX Runtime Android，端上离线 |
| 版面分析 / 重排 | 自研纯 Kotlin 引擎（`:core`，可在 JVM 上单测） |
| 构建 | AGP 8.7.3，Gradle 8.9，compileSdk 35，minSdk 26 |

## 现在能做什么

- 首页打开系统 PDF（SAF）。**仅 debug 构建**保留两个内置测试样例，release 不打包：
  - `低质扫描件.pdf`（实际资源为 `low_quality_scan.pdf`，已换成根目录 `低质扫描件2.pdf`）：2 页灰度书页扫描
  - `带表格公式.pdf`：19 页论文，文字被转曲（无文本层），含标题、公式、矢量图、表格图片
- **混合渲染**
  - 有可用文本层：MuPDF `StructuredText` 的字符/字体/字号信息 → Compose `AnnotatedString` 重排（任意字号都清晰）
  - 扫描页/转曲页：端上 OCR 取行/文字，渲染位图逐列投影出真实字形边界；正文按单字裁切拼接，英文保持整词并保留词距，按新行宽重排；中文标点遵守行首禁则
  - 图片、表格、块级公式、矢量图：原页裁切，作为不可拆的原子块
- **阅读顺序**：递归 XY-Cut，先竖切后横切；支持双栏、通栏标题、跨栏图/表打断；页眉页脚与页码过滤
- **图文对应**：图注（`图5` / `Fig. 5` / `表1` / `(a)` 等）绑定最近图/表；正文中的“如图5所示”引用段落、
  图注、图片、两者之间的块一起进入 keep-together 组，渲染为同一个 LazyColumn item
- **对象完整**：图、嵌入表格图片、OCR 表格行（≥3 行、≥2 列对齐、列间大间距）、块级公式（数学符号占比 +
  居中/编号）都成为原子块，不会被行内换行拆开
- **段落属性**：标题检测与层级（字号比）、首行缩进、悬挂缩进（参考文献 `[n]`）、段前间距、居中/左对齐；
  原生文本保留粗体/斜体/等宽/局部字号
- **段落接续与列表纠错**：上一行到达当前分栏右边缘（几何容差约2个字宽）且没有结束标点时，优先判为续段，
  不再因下一行的弱首行缩进误切；明显段距、字号变化、结束标点和真正短行仍可另起段。若只有一条“列表”夹在
  前后普通文字之间，且上一行确实满行未结束、下一文本行不是列表标记，则把这条误认的列表标记作为上一段续行，
  不生成 `LIST`。连续列表项、冒号引出的真实单条列表及列表后段距不被吞并；原生/扫描布局、调试图层与重排共用同一判断。
- **OCR 噪声处理**（用真实样例页验证后补强）：合并被 OCR 拆成多条的同一视觉行（含上标引用 `[12-13]`）、
  合并 `F i g. 2` 这类被逐字母加空格的英文、按行距 pitch 而非字间隙判断段落、相邻公式图片与式号
  `（2）` 绑定为一个 FORMULA 裁切块、图注只在同页绑定、引用段落只挂到最近的一个图表组
- **扫描字母的上标/下标/下划线**：逐字切图不再假设字形都落在 OCR 行框内。对每个 token 在本列向上/向下
  延伸有界像素范围，保留上浮字母、下沉字母以及行框外的下划线；长横向下划线仅从水平分字投影中剔除（仍保留在切图里），
  不会把相邻字母粘成一列。`TokenFlowEngine` 为每行计算额外顶部/底部占用，上标不会被首行裁剪、下标/下划线不会压到下一行或被末行裁掉。
- **阅读体验**：正文字号（段内统一基准）、行距、**标题/正文比例滑块（1.00–2.00×）**、左右边距、纸白/护眼绿/羊皮纸/夜间黑、
  扫描件去纸底与透印（alpha matte，夜间自动反色）。Aa 设置新增“OCR 切字显示：原始图像 / 二值化”：
  仅改变扫描页切割字符的显示像素来源，不重跑 OCR、不改变解析缓存；二值化显示沿用预处理阈值与最小污点面积，
  保留旋转/裁切几何但不保留灰底；原生矢量文字不受影响。
- **页码跳转**：重排阅读页底部常驻总页数/当前页 + “跳转页码”；调试图层和页面预处理预览也可输入页码直接跳到目标页
- **页面预处理**（首次打开自动进入，或 `Aa 设置 → 页面预处理`）：多条页码范围（起止页、全部/奇数页/偶数页），
  起止页码是可直接键入的数字框（仍保留 +/-，键入合法页码即时生效；起始大于结束或结束小于起始时自动调整另一端）。
  每段独立设置上/下/左/右边距（旋转后页面宽高百分比，**0%–100%**，可拖滑块或直接键入数字，越界不生效/失焦恢复）；
  重叠页以先添加规则为准。每条规则可选 **裁切/校正后保留** 或 **移除页面**：移除规则在解析前排除命中页，
  不渲染、不 OCR、不写缓存、不展示；移除后保留页按顺序重编号，规则页码始终对应原 PDF 页号。
  保留规则可设 **旋转校正：关闭 / 自动 / 手动**，范围为±45°
  （手动正角度顺时针；自动用暗墨行水平投影估计倾斜）。执行顺序为旋转→裁切→二值化；可全局启用二值化并调阈值
  （默认200）与最小污点面积（默认4像素）；设置时实时预览，并可在预览顶部直接跳转指定页。
  “应用并重新解析”后用处理图重新 OCR、版面分析和渲染。**标准 PDF（有文本层）处理来源**可选“从源文件处理”
  （默认，直接读取原生文字并保留字体/粗斜/位置）或“从字体渲染图像处理”（即使无像素规则也渲染整页再 OCR/切字）；
  若源文件模式命中裁切/旋转/二值化处理规则，为正确应用像素处理仍自动转为图像；移除规则始终优先。
- **首次打开先设置预处理**：从首页选择 PDF/示例（以及缓存列表的“重新处理”）后先进入全屏页面预处理页面，
  用原 PDF 预览并设置旋转/裁切/二值化；此时不 OCR、不做版面分析、不写结果缓存。点“应用并开始解析”才处理第一页；
  点取消/返回直接回首页。已缓存文档的“打开缓存”和未完成缓存的“继续读取”保持直接打开，不重复要求设置。
- **渐进解析**：确认预处理后先解析最前面的页并立即进入阅读页，之后后台继续处理并逐步追加可读页。底部显示
  “已就绪 N / 总页数 · 后台继续解析”；未就绪页暂不能跳转，处理中暂不能再次进入预处理，完成后可从 Aa 设置调整并重解析。
  渲染预取（MuPDF，下一页面）→ OCR/版面分析（当前页）→ 缓存写入（已分析页）为有界三阶段流水线：
  预取缓冲1页、写入队列2页；分析每前进约2页发布一次可读前缀。
- **分块本地缓存与断点续读**：v2 缓存在 `filesDir/repdf_cache/<源PDF SHA-256>/`：
  `source.pdf` + `manifest.bin` + `generations/<gen>/chunks/<chunk>/payload.bin + page_NNNN.png`。
  每块提交后再原子更新清单，首块2页、之后每10页（最后余数），分析与写入并行，不再等整本缓存。
  缓存列表会显示“部分可读 N/M”，打开中断文档先还原已落盘页并从下一页继续；优雅取消会提交已写满的当前暂存页。
  完整缓存直接打开只做还原与轻量重排，不重新 OCR/版面推理；“重新处理”保留旧完整版直到新 generation 完成，
  新进度也可断点继续；“清除缓存”只删除该条目。旧 v1 格式目录不列出（可重新处理生成 v2）。
- **调试图层**：处理后的原页 + OCR 行框 + 语义块框 + 块顺序号 + 同组连线 + 被过滤的页眉页脚
- **端上版面模型**：内置 PP-DocLayout-S（480×480 输入、23 类），由 ONNX Runtime Android 在本机推理。
  模型结果作为 `PageAnalyzer` 的提示：table/formula/image/chart 区域变成原子裁切块，`doc_title` /
  `paragraph_title` 提升为标题层级，图注/表注直接标为 CAPTION，`formula_number` 并入相邻公式；
  几何/OCR 规则始终是兜底。模型不可用或推理失败时自动退回纯几何分析。

## 明确未完成 / 已知限制

- **版面模型已接入，但仍是轻量模型 + 规则兜底的组合。** 端上运行 PP-DocLayout-S（4.7 MB）并融入
  语义提示；它比几何规则更能识别表格/公式/图注，但对复杂图表的类别、公式拆分边界和跨页版面仍可能出错，
  且尚未做端上微调。模型提示的置信度阈值、重叠簇合并策略仍有调参空间。
- **物理真机尚未验收。** Android 15/API 35 模拟器（WHPX）已跑通真实 APK：MuPDF JNI、ML Kit OCR、
  ONNX Runtime Android 推理均可用；`:core` 35 个 JVM 测试与设备端 3 个测试通过（两个离线/端上冒烟 +
  `带表格公式.pdf` 逐字重排质量回归）。真机性能、手势、内存和系统返回键仍需实测。
- `带表格公式.pdf` 的模拟器实测已消除右侧截断，正文大小一致，英文单词/词距正常，标题合并并可调比例；
  仍有 OCR 把个别英文词识别成带空格的碎片（如 `Topo l ogy`）与个别段落拆得偏碎的问题，见 `docs/VALIDATION.md`。
- 表格检测依赖 OCR 词框（同一行里多个大间距词块 + 多行列对齐）。如果 OCR 把整页表格识别成每列各自
  独立成行，可能检测不到；嵌入为图片的表格不受影响。
- 数学公式依赖 OCR 至少识别出部分公式行或式号；式号未被识别、或整条公式被 OCR 完全漏掉的仍可能漏检。
  图片形式的公式若没有可识别的式号，会以 FIGURE 原子块保留（不会被拆开），只是未标成 FORMULA。
- 跨页段落合并只做了保守情况（同渲染族、上一页末行接近满行、无终止标点、下一页首行无缩进）。
- 巨型 keep-together 组超过 24 个块时会退化为不合并（仍在 debug 中保留 groupId）。
- 旋转页面、竖排文字、多栏页内的页边注只有基础处理。
- 原生文本中的行内公式图片尚未替换到文字流里（行内图片只对 OCR 行生效）。
- 阅读器功能（目录、搜索、书签、标注导出、进度恢复）尚未实现。

## 构建

需要：JDK 17、Android SDK Platform 35、Build-Tools 35.0.0；Gradle 8.9（仓库带 wrapper）。

换设备、打包清单、真机验收步骤和已知问题见 **[HANDOFF.md](HANDOFF.md)**。

旧机器上使用的是另一套 Android Studio 工具链（`workspace\apk\tools\android_build`：JDK 17 + SDK 35 +
Gradle 8.9，已实测可打开本工程并构建成功）；那套路径是机器相关的，**新设备不要照搬**。新设备只需：

- 用 Android Studio 打开 `repdf`，把 Gradle JDK 设为 **JDK 17**，Android SDK 设为本机 SDK
  （Platform 35 + Build-Tools 35.0.0）；
- 或在命令行设置 `JAVA_HOME`（JDK 17）、`ANDROID_HOME`（本机 Android SDK）后运行 `./gradlew`。

工程没有硬编码 JDK/SDK 路径：`gradle.properties` 不再写 `org.gradle.java.home`；`local.properties` 是
机器相关文件（已 gitignore），换设备后应删除或改成新机器的 SDK 路径。JDK 25/内置 JBR 25 不能直接用于
Gradle 8.9，请在 Android Studio 的 Gradle JDK 设置里选择 JDK 17。

仓库的 Maven/Gradle 依赖已全部改为国内镜像（阿里云 Google/Public/Gradle-Plugin、华为云、腾讯云；
`gradle-wrapper.properties` 使用腾讯云 Gradle 8.9 分发地址），不再默认访问 Google Maven / Maven Central /
Gradle Plugin Portal。MuPDF AAR 优先从随工程的便携本地仓库 `offline-maven/` 解析。

```bash
# 1) 指向 Android SDK（也可以在环境里设置 ANDROID_HOME）
#    local.properties: sdk.dir=/path/to/android-sdk

# 2) 核心单测（纯 JVM，不需要设备）
./gradlew :core:test

# 3) 构建 Debug APK
./gradlew :app:assembleDebug
# 产物按 ABI 分包：app/build/outputs/apk/debug/app-{arm64-v8a,armeabi-v7a,x86_64}-debug.apk

# 4) 设备端冒烟测试（需连接真机或可启动的模拟器）
./gradlew :app:connectedDebugAndroidTest
```

### 发布 APK 自动签名

签名脚本为 `tools/sign-release.ps1`，默认读取本机
`D:\keys\repdf\repdf-release.p12`、alias `repdf-release` 和当前 release 的 arm64 未签名 APK，输出到
`dist/repdf-<versionName>-arm64-v8a.apk`（`dist/` 已 gitignore）。其他 ABI 用 `-InputApk` / `-OutputApk`
明确指定；Release 工作流会依次签名 arm64-v8a、armeabi-v7a、x86_64 三个分包并合并生成
`dist/SHA256SUMS.txt`。脚本先 `zipalign -p 4`，再调用
`apksigner` 签名并验证 v2/v3 证书；会拒绝 debug 证书。密码默认不回显提示输入：

```powershell
# 只检查密钥文件、SDK 工具、输入输出路径，不修改文件、不询问密码
.\tools\sign-release.ps1 -CheckOnly

# 自动对齐、签名、验证当前 release 产物
.\tools\sign-release.ps1

# 先从源码离线重建 release（:app:assembleRelease），再签名
.\tools\sign-release.ps1 -Build
```

如果生成密钥时使用了其他 alias，传 `-KeyAlias 名称`。也可把密码放进
`REPDF_KEYSTORE_PASSWORD` 与可选的 `REPDF_KEY_PASSWORD` 环境变量供 CI 使用；PKCS12 的 key 密码通常
与 keystore 密码相同，未设置 `REPDF_KEY_PASSWORD` 时脚本沿用前者。脚本通过子进程环境传密码，不出现在
命令行参数中。脚本成功后会打印签名证书 SHA-256 和 APK SHA-256；发布包仍须由你保管好密钥并用生产证书
签名，之后每次升级都必须继续使用同一把密钥。

MuPDF 的 `com.artifex.mupdf:fitz:1.26.12` AAR/POM 已放在 `offline-maven/`（约 18 MB），请随工程一起
打包；`settings.gradle.kts` 会自动识别它。若该目录缺失，才会回退到 `https://maven.ghostscript.com`。
`.toolchain/` 是本机开发缓存（JDK/SDK/Gradle/模型验证文件，已被 gitignore），**不是运行或构建必需**，
换设备时不要打包它。

## 代码结构

```text
core/                                 纯 Kotlin JVM，可单测的重排内核
  Model.kt                            数据模型（源页 / 版面块 / 重排文档）
  ReadingOrder.kt                     递归 XY-Cut 读序
  TextUtil.kt                         文本归一化、图注/列表/公式/页码判定
  PageAnalyzer.kt                     单页：对象、表格、公式、段落、标题、缩进、OCR token
  DocumentAnalyzer.kt                 跨页：页眉页脚、图注绑定、引用链接、keep-together 组
  ReflowBuilder.kt                    版面模型 → 重排文档（混合渲染、跨页合并、组 itemization）
  TokenFlowEngine.kt                  行内图片 token 的贪心换行/对齐/缩进
  VectorRegionBuilder.kt              原生页的矢量图聚类
  validation/ValidationCli.kt         离线样例验证 CLI（读 TSV，输出 core_report.txt）
layoutonnx/                           共享 ONNX 版面推理（Android/桌面同一份 Kotlin）
  LayoutDetector.kt                   PP-DocLayout-S 预处理、推理、输出解析 → LayoutHint
app/                                  Android 应用
  pdf/PdfPageSource.kt                MuPDF：StructuredText 文本层 + 页面渲染 + 缓存
  ocr/OnDeviceOcr.kt                  ML Kit 中文 OCR → 行/词框
  analysis/ReaderSession.kt           逐页解析/OCR → DocumentAnalyzer → ReflowBuilder
  render/CropLoader.kt                token 裁切、图片块高分辨率裁切、页面缓存
  render/InkMatte.kt                  扫描件去纸底/透印
  ui/ReaderViewModel.kt               StateFlow 状态与设置
  ui/ReaderScreen.kt                  重排阅读视图 + 混合渲染 + 设置
  ui/DebugView.kt                     调试图层
  layout/OnDeviceLayoutModel.kt       ONNX Runtime Android 会话 + 模型资产加载
tools/validation/                     页面渲染 + Windows OCR + TSV 生成脚本
```

更详细的流水线与设计权衡见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)；
交接/换设备/打包与验收清单见 [HANDOFF.md](HANDOFF.md)；
离线验证记录见 [docs/VALIDATION.md](docs/VALIDATION.md)。

## 许可证与合规

- **Repdf 自有源码采用 GNU AGPL-3.0 发布**，全文见 [LICENSE](LICENSE)，第三方归属说明见 [NOTICE](NOTICE)。
- **MuPDF 采用 AGPL-3.0 或 Artifex 商业许可**（本仓库使用 `com.artifex.mupdf:fitz`）。
  若分发闭源应用，需要向 Artifex 购买商业许可，或履行 AGPL 的开源义务。
- ML Kit 受 Google 的 ML Kit 条款约束（模型随 APK 打包，离线运行）。
- PP-DocLayout-S 为 Apache-2.0；ONNX Runtime 为 MIT。模型文件随 APK 打包。
- 运行时 115 个解析坐标、逐项许可证、native/模型检查、构建测试依赖和合规风险见
  [docs/THIRD_PARTY_LIBRARIES.md](docs/THIRD_PARTY_LIBRARIES.md)。
- APK 首页提供“开源与第三方声明”：可离线查看 MuPDF AGPL-3.0、ONNX Runtime MIT、Apache-2.0 全文，
  ML Kit AAR 自带的 198 项第三方声明，以及 115 个运行时依赖坐标清单；声明资产位于 `app/src/main/assets/licenses/`。
- 所有 PDF 处理都在设备本地完成；原始文件先复制到应用私有 `cacheDir`，处理结果缓存到应用私有 `filesDir`，不上传。

## 示例与测试

- 核心单元测试位于 `core/src/test/kotlin/com/repdf/core/`（58 个），覆盖：
  双栏读序、通栏标题、跨栏图打断；标题/段落/缩进/悬挂缩进；图注绑定与引用组；页眉页脚过滤；
  OCR 表格检测；块级公式检测；CJK/中英混排元素切分 token；跨页合并；token 换行/标点禁则/避头尾 push-out/居中；
  版面模型提示（标题/图注/表格/公式/式号/行内公式忽略/低置信度忽略）；预处理规则优先级/奇偶范围/百分比裁切/
  二值化阈值与8连通污点过滤；旋转配置优先级/±45°限制、水平投影倾斜估计（正立、顺时针/逆时针带符号修正）。
  另有 app JVM 单测 4 个：`GlyphAlignmentTest.kt` 2 个字形对齐测试，以及 `ReaderSettingsTest.kt`
  2 个标题/标准PDF/切字显示默认值测试。API35 模拟器另有 12 个设备端测试，覆盖真实 OCR/缓存/标准PDF来源/
  移除页码范围等完整流水线。
- 运行示例：仅 debug 构建首页点击“低质扫描件”或“带表格公式”即可（测试文件位于 `app/src/debug/assets/samples/`，复制到缓存）；
  release 不包含 `assets/samples/**` 且首页用 `show_builtin_samples=false` 隐藏示例区，只保留用户选择文件入口。
  `带表格公式.pdf` 没有文本层但内容清晰的页面会全部走 OCR + 裁切 token 路径，适合观察混合渲染与
  公式/图表原子块；新扫描件用于观察去纸底/透印、低频 OCR 与裁切/二值化预处理。
- 设备端测试 `PipelineSmokeTest` 会：
  - 走完整分析流水线，断言两页扫描件全部得到 OCR 行，且正文确实变成 crop token；
  - 断言 `带表格公式.pdf` 共 19 页、第 5 页表格图片是原子裁切块、第 8 页保留图/公式原子块，
    并存在图注与 keep-together 组；
  - 在 logcat/Instrumentation 输出 `SMOKE ...` 统计行，便于收集实际块数/组数。
- `ReflowQualityTest` 针对 `带表格公式.pdf` 回归：标题紧邻行合并并居中、每个块单一字号基准、
  真实 OCR 裁切 token 排出的每行不超出阅读列、Fig. 1 英文词边界与词距正确。
- `PreprocessPipelineTest` 验证位图裁切/阈值/去污点、手动旋转扩画布/自动估计符号，真实新扫描件应用奇偶优先规则、
  二值化后的 OCR/重排与预览一致性，以及手动旋转后实际走完 OCR 管线。
- `DocumentCacheTest`：真实分析结果走增量 writer → 关闭 live session → 从磁盘反序列化并比对完整模型、缓存页、裁切与原始页预览 → 删除；
  另用25页合成页验证首块2页/后续10页边界、暂存页 flush、相同设置从断点恢复、pending reprocess 期间旧完整缓存仍可读、
  新 generation 完成后原子替换并清理旧目录。

## 离线核心验证（无需 Android 设备）

旧开发机没有可用虚拟化；除端上验证外，另有一套“用真实样例页面 + 外部 OCR 喂给 `:core`”：

```bash
# 1) 用 PyMuPDF 渲染两个样例的全部页面，并导出图片对象 bbox
python tools/validation/render_pages.py

# 1b) 用桌面 ONNX Runtime 跑同一份 PP-DocLayout-S 推理代码，写出每页版面提示
./gradlew :layoutonnx:test

# 2) Windows 自带 OCR (zh-Hans-CN) 识别每页，输出词级 bbox
powershell -NoProfile -ExecutionPolicy Bypass -File tools/validation/winocr.ps1

# 3) 生成 TSV（页面点坐标），运行真正的 DocumentAnalyzer / ReflowBuilder
python tools/validation/build_tsv.py
./gradlew :core:validateSamples
```

报告写入 `build/validation/core_report.txt`。以下为旧样例离线结果（低质扫描件结果是替换前文件，仅供参考）：

- `低质扫描件.pdf`（2 页）：**8 个重排块**（1 个标题 + 7 个段落），页内段落按真实行距正确合并；
- `带表格公式.pdf`（19 页）：**105 个重排 item / 192 个块**，其中 12 个 keep-together item；
  **41 个 CAPTION、2 个 TABLE、9 个 FORMULA（含式号）、17 个 FIGURE、27 个 LIST、14 个 HEADING、82 个 PARAGRAPH**；
  版面模型在 21 页上共给出 233 个检测，命中 2 个表格页、6 个公式页；
  第 5 页表格图片 + 中英文图注成为同组；第 8/9 页公式图片与式号合并为 FORMULA 原子块；
  正文“如图 N 所示/式（N）”所在段落与对应图表组绑定，且不会因一张图被多次引用而传递串联多个图表组。

说明：这里的 OCR 是 Windows OCR、版面模型是桌面 ONNX Runtime 跑同一份 Kotlin 推理代码；它们只用于
在没有设备时验证 `:core` 的读序/段落/表格/公式/图注/分组与模型提示融合逻辑。MuPDF JNI、ML Kit 与
ONNX Runtime Android 的真机行为仍由 `PipelineSmokeTest` 在设备上验收。
更完整的验证记录、发现并修复的问题与残留局限见 [docs/VALIDATION.md](docs/VALIDATION.md)。
