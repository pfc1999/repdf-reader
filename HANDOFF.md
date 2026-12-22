# Repdf 交接文档（换设备 / 下一次会话先读）

最后更新：2026-12-22（Asia/Shanghai）
源码目录（当前机器）：`D:\WORKSPACE\repdf`

> 环境更新（2026-12-22）：当前机器已安装 Android Studio Rabbit 2 2026.2.2 Patch 3
> （`D:\APP\Android\Android Studio`）。开发工具已整理到稳定路径：Android SDK
> `C:\Users\YAOLINR\AppData\Local\Android\Sdk`、JDK 17 `D:\APP\Android\jdk-17`；
> `local.properties`、项目 Gradle JDK 和用户环境变量已指向这些路径。已用项目 wrapper
> 离线构建成功并重新执行 `:core:test`（27 个通过）。同日补装 Android Emulator 37.3.10、
> `system-images;android-35;default;x86_64`，创建 AVD `repdf_api35`（Pixel 6，Android 15/API 35）；
> 宿主 **WHPX 可用**，模拟器设备端冒烟测试 **2/2 通过**。真机仍未验收。

## 1. 当前状态（一句话）

已完成 Kotlin + MuPDF + 端上 OCR + 端上版面模型的 PDF 重排阅读器源码、APK、单元测试和离线样例验证；
**Android 15/API 35 模拟器的设备端冒烟测试已通过**（MuPDF JNI、ML Kit OCR、ONNX Runtime 均实际运行）。
尚未在物理真机验收；手工打开样例时仍能看到重排/裁切质量问题，下一步见第 8 节。

## 2. 已实现的功能

- 首页：系统文件选择器打开 PDF；内置两个示例（`低质扫描件.pdf`、`带表格公式.pdf`）。
- MuPDF 1.26.12 JNI：
  - `StructuredTextWalker` 提取原生文本行、字符框、字体/字号、图片/矢量区域；
  - `AndroidDrawDevice.drawPage` 渲染页面到 Bitmap，带 LRU 页面缓存。
- 端上 OCR：ML Kit 中文 bundled 模型（离线），取行/词框坐标。
- 端上版面模型：PP-DocLayout-S ONNX（约 4.7 MB，Apache-2.0，23 类），ONNX Runtime Android 1.20.0；
  模型文件 `app/src/main/assets/models/pp_doclayout_s.onnx`；桌面验证用同一份 Kotlin 推理代码（`:layoutonnx`）。
- 混合渲染：
  - 原生文本 → Compose 矢量文本（保留粗体/斜体/等宽/相对字号）；
  - 扫描页/转曲页文本 → OCR 词/字框在原页渲染图上裁切，按新行宽缩放拼接（`Canvas` 绘制 crop token）；
  - 图、表、块级公式、矢量图 → 原子裁切块；
  - 小行内公式图 → 行内 image token（小模型 FORMULA 提示若落在更宽正文行内会被忽略）。
- 读序：递归 XY-Cut（先竖切后横切），支持双栏、通栏标题、跨栏图表打断；页眉/页脚/页码过滤。
- 段落/标题：字号比 + 结构证据（孤立/居中/编号）、首行缩进、悬挂缩进、段前距、对齐、跨页段落保守合并。
- OCR 噪声处理：合并同一视觉行片段（上标引用/被行内公式隔断）、多栏页防跨栏合并、中文/英文逐字母空格归一化、
  按 baseline pitch 判断段落（适配 OCR 紧贴字形的 line box）。
- 图文对应：图注（中英文、`(a)`）同页绑定；表格/图注入 TABLE；引用段落只挂到最近一个图表组；
  keep-together 组作为同一 LazyColumn item（跨度 ≤ 24 块；超限仅保留 groupId 不合并）。
- 版面模型提示融合：
  - `table/image/chart/formula` → 原子块（重叠簇合并；按类型优先级 TABLE > FORMULA > FIGURE；
    与 PDF 图片合并时优先使用图片自身 bbox，避免切掉图注；大尺寸 FORMULA 簇降级为 FIGURE）；
  - `doc_title`/`paragraph_title`（带置信度门槛）→ 标题层级；
  - `figure_title`/`table_title`/`chart_title` → CAPTION；
  - `formula_number` → 并入最近 FORMULA 裁切；
  - `header/footer/number` 提示不直接采用（模型会把页首书名误判为 header）。
- 阅读设置：字号、行距、左右边距、纸白/护眼绿/羊皮纸/夜间黑、扫描件去纸底/透印、夜间自动反色。
- 调试图层：原页 + OCR 行框 + 语义块 + 顺序号 + 同组虚线 + 被过滤页眉页脚。
- 设备端冒烟测试：`app/src/androidTest/java/com/repdf/app/PipelineSmokeTest.kt`。

## 3. 源码目录

```text
repdf/
├─ app/                          Android 应用（Compose UI、MuPDF 封装、ML Kit、ONNX Runtime）
│  ├─ src/main/assets/samples/   两个内置示例 PDF
│  ├─ src/main/assets/models/    pp_doclayout_s.onnx（4.7MB）
│  ├─ src/main/java/com/repdf/app/
│  │  ├─ pdf/PdfPageSource.kt        MuPDF 文本提取/渲染/缓存
│  │  ├─ ocr/OnDeviceOcr.kt          ML Kit 中文 OCR
│  │  ├─ layout/OnDeviceLayoutModel.kt  ONNX Runtime Android 会话
│  │  ├─ analysis/ReaderSession.kt   逐页解析+OCR+版面模型 → 文档分析
│  │  ├─ render/CropLoader.kt        裁切 token/图片块
│  │  ├─ render/InkMatte.kt          去纸底/透印
│  │  └─ ui/                         Home/Reader/Debug/ViewModel
│  └─ src/androidTest/.../PipelineSmokeTest.kt
├─ core/                         纯 Kotlin JVM 分析/重排内核（无 Android 依赖）
│  ├─ src/main/kotlin/com/repdf/core/
│  │  ├─ Model.kt                    数据模型（PageContent/LayoutHint/LayoutBlock/Reflow*）
│  │  ├─ ReadingOrder.kt             递归 XY-Cut
│  │  ├─ TextUtil.kt                 文本归一化、图注/列表/公式/页码判定
│  │  ├─ PageAnalyzer.kt             单页语义块、OCR token、模型提示融合
│  │  ├─ DocumentAnalyzer.kt         页眉页脚、图注绑定、引用组、同页约束
│  │  ├─ ReflowBuilder.kt            混合渲染模型、跨页合并、keep-together item
│  │  ├─ TokenFlowEngine.kt          行内 token 换行/缩进/对齐
│  │  ├─ VectorRegionBuilder.kt      原生页矢量图聚类
│  │  └─ validation/ValidationCli.kt 离线验证 CLI
│  └─ src/test/kotlin/com/repdf/core/*.kt  27 个单测
├─ layoutonnx/                   共享 ONNX 版面推理（Android/桌面同一份代码）
│  ├─ src/main/kotlin/com/repdf/layout/LayoutDetector.kt
│  └─ src/test/kotlin/.../LayoutModelValidationTest.kt
├─ offline-maven/                便携 MuPDF AAR/POM 本地 Maven 仓库（约 18MB，请随工程一起打包）
├─ tools/validation/             离线验证脚本（PyMuPDF 渲染 + Windows OCR + TSV）
├─ docs/
│  ├─ ARCHITECTURE.md            架构/流水线/设计取舍
│  └─ VALIDATION.md              样例验证记录与残留问题
├─ README.md                     功能、构建、镜像、验证说明
├─ HANDOFF.md                    本文件
├─ settings.gradle.kts / build.gradle.kts / gradle.properties
├─ gradlew / gradlew.bat / gradle/wrapper/（腾讯云镜像 Gradle 8.9）
└─ 低质扫描件.pdf / 带表格公式.pdf （原始样例，非运行必需）
```

依赖版本：AGP 8.7.3、Kotlin 2.0.21、Gradle 8.9、compileSdk 35、minSdk 26、targetSdk 35；
MuPDF `com.artifex.mupdf:fitz:1.26.12`；ML Kit `text-recognition-chinese:16.0.1`；
ONNX Runtime Android `1.20.0`。

## 4. 换设备后的打包与构建

### 4.1 建议打包内容（不要带机器相关的大目录）

**必须带：** `app/`、`core/`、`layoutonnx/`、`offline-maven/`、`docs/`、`README.md`、`HANDOFF.md`、
`settings.gradle.kts`、`build.gradle.kts`、`gradle.properties`、`gradle/`、`gradlew`、`gradlew.bat`、
`.gitignore`、`tools/validation/`（可选，仅重新做离线验证时需要）。

**建议不要带（新设备会重新生成/会冲突）：**
`.toolchain/`（旧机器 JDK/SDK/Gradle 缓存，1GB+，`org.gradle.java.home` 旧配置已从工程移除）、
`.gradle/`、`.kotlin/`、`build/`、`**/build/`、`.idea/`、`local.properties`、`*.iml`、`samples_preview/`。

若想直接安装现成 APK，可单独带上 `app/build/outputs/apk/debug/app-debug.apk`（约 175 MB，四 ABI 调试包；
旧机器最后构建于 2026-12-21 22:46）；其余 `build/` 内容不必打包。
若想保留离线验证证据，可单独带 `build/validation/core_report.txt`。

> `local.properties` 里是旧机器 Android SDK 绝对路径，换设备后**必须删除或改成本机 SDK 路径**。
> Android Studio 打开工程后会自动生成/提示设置 SDK；命令行则可用 `ANDROID_HOME`。
>
> `offline-maven/` 已包含 `com/artifex/mupdf/fitz/1.26.12/fitz-1.26.12.aar` 和 POM，构建时优先从本地解析，
> 不需要访问海外 Artifex Maven；如果缺失会回退到 `https://maven.ghostscript.com`（会较慢）。

### 4.2 新设备环境要求

- Android Studio（本机验证版本：Rabbit 3 2026.2.3.6，Windows；较新的稳定版 Studio 也可）；
- JDK 17（Android Studio 内置 JBR 25 不能直接跑 Gradle 8.9/AGP 8.7.3 时，在
  `Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK` 选 JDK 17）；
- Android SDK：Platform 35、Build-Tools 35.0.0、platform-tools（可让 Studio SDK Manager 安装并接受 license）；
- Android 真机（Android 8.0/API 26 及以上，开启 USB 调试）。模拟器需宿主开启虚拟化（WHPX 等）并安装
  Emulator + System Image；旧机器上这两项不可用。

### 4.3 Android Studio 步骤

1. 删除旧 `local.properties`（如有），用 Android Studio 打开 `repdf` 目录；
2. 确认 Gradle JDK = JDK 17；Android SDK 指向本机 SDK；
3. 等待 Gradle Sync（依赖全部走国内镜像：阿里云 Google/Public/Gradle-Plugin + 华为云 + 腾讯云；
   wrapper 为腾讯云 Gradle 8.9）；
4. 连接真机，选设备，Run `app`；或在终端执行设备端冒烟测试。

### 4.4 命令行步骤（PowerShell / bash 均可）

```powershell
# 以 Android Studio 自带 JBR 以外的 JDK 17 为准：
$env:JAVA_HOME = "C:\path\to\jdk17"
$env:ANDROID_HOME = "C:\path\to\android-sdk"

.\gradlew.bat :core:test
.\gradlew.bat :app:assembleDebug
# APK: app\build\outputs\apk\debug\app-debug.apk

# 真机（先用 `adb devices` 确认已授权）：
.\gradlew.bat :app:installDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

说明：`gradle.properties` 不再硬编码 JDK/SDK 路径；本机之前用 `JAVA_HOME` 指向
`workspace\apk\tools\android_build\jdk` 并成功构建。Windows 上若运行 `:layoutonnx:test`
（桌面 ONNX Runtime 验证，可选）报 `onnxruntime.dll` 找不到依赖，请安装
Microsoft Visual C++ 2015–2022 Redistributable (x64)，或确保 `MSVCP140_1.dll`/`MSVCP140.dll`/
`VCRUNTIME140*.dll` 在 PATH 中；Android 构建不依赖这个桌面测试。

### 4.5 国内镜像现状

- `settings.gradle.kts` 的 pluginManagement / dependencyResolutionManagement 只保留
  阿里云 `google` / `public` / `gradle-plugin`、华为云 Maven、腾讯云 Maven 公共仓库；
  不再保留 Google Maven / Maven Central / Gradle Plugin Portal 海外源。
- `gradle/wrapper/gradle-wrapper.properties` 使用 `https://mirrors.cloud.tencent.com/gradle/gradle-8.9-bin.zip`。
- MuPDF AAR 通过 `offline-maven/` 本地解析（`settings.gradle.kts` 自动识别）；
  只有该目录缺失时才会访问 `maven.ghostscript.com`。
- 国内镜像需要网络；纯离线构建则依赖本机已缓存的 Gradle 依赖（`GRADLE_USER_HOME`）。

## 5. 设备端验收

### 5.1 当前机器已完成模拟器冒烟（2026-12-22）

- 宿主：ThinkPad 20MU0007CD，Windows 10 19045，WHPX 已安装且 `emulator-check accel` 报告可用。
- SDK：Android Emulator 37.3.10.0（build 16970787）、`system-images;android-35;default;x86_64` rev 2。
- AVD：`repdf_api35`（Pixel 6 硬件配置，Android 15 / API 35，x86_64，RAM 3 GB，data 6 GB）。
- 执行 `.\gradlew.bat :app:connectedDebugAndroidTest --no-daemon --console=plain`（首次联网取 androidTest 依赖）：
  **BUILD SUCCESSFUL，2/2 通过，0 failed / 0 skipped**，测试耗时 47.694 秒。
  - `lowQualityScanPipeline`：5.275 秒；日志 `SMOKE lowQuality: pages=2 blocks=12 items=12`。
  - `tablesFormulasPipeline`：41.062 秒；日志 `SMOKE tables: pages=19 blocks=210 items=125 groups=19`。
  - logcat 显示从 APK 加载 x86_64 `libonnxruntime4j_jni.so`；ONNX 的 unused-initializer 警告不影响通过。
- 随后 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 并启动 `com.repdf.app/.MainActivity` 成功；
  首页正常显示，点击“低质扫描件”可进入阅读页并显示 OCR 重排内容。截图位于被忽略的
  `build/repdf-home-emulator.png`、`build/repdf-reader-emulator.png`。
- 手工检查发现阅读页存在文本右侧截断、碎片/段落断裂等视觉质量问题（不是崩溃）；需要继续调
  OcrFlowText/版面阈值或 UI 渲染，详见第 8 节。冒烟测试断言通过不等于 UI 验收完成。

### 5.2 旧开发机的阻塞与复现方法

旧开发机的阻塞：没有真机；Android 模拟器缺少可用硬件虚拟化，强制 TCG 时 API 33 x86_64 长时间不 boot，
API 26 x86 qemu 以 `1073741845` 退出；旧 SDK 中也没有 emulator/system image。因此旧机器只完成了编译、
单测和离线验证，**没有验证 MuPDF JNI 渲染、ML Kit OCR、ONNX Runtime Android 在真机上的行为**。

新设备上请执行：

```bash
adb devices                      # 确认设备已授权
./gradlew :app:connectedDebugAndroidTest
```

只跑某一个冒烟测试（更快）：

```bash
./gradlew :app:connectedDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.class=com.repdf.app.PipelineSmokeTest#lowQualityScanPipeline
```

`PipelineSmokeTest` 断言：

1. `lowQualityScanPipeline`：`低质扫描件.pdf` 2 页全部得到 OCR 行、页面是 SCANNED、文档有重排 item、
   正文内容类型是 `ScannedBlockContent`（crop token）、至少一个 PARAGRAPH、进度有回调；
2. `tablesFormulasPipeline`：`带表格公式.pdf` 共 19 页；第 5 页图/表原子裁切存在；第 8 页图/公式原子块存在；
   至少一个 CAPTION；至少一个 keep-together group 作为单个 item；至少一页有非空 `layoutHints`
   （证明端上 PP-DocLayout-S 在真机上真的跑起来了）。

如果测试失败，优先看：

- `androidTest` 报告（`app/build/reports/androidTests/connected/`）与 `adb logcat`；
- 若 `layoutHints` 为空：ONNX Runtime Android 加载/模型资产问题，检查 `assets/models/pp_doclayout_s.onnx` 与
  `libonnxruntime.so` 是否在 APK 中；`ReaderSession` 会吞掉模型异常并回退几何分析，所以日志/断言是判断依据；
- 若 OCR 行数为空：ML Kit 中文模型依赖/运行环境问题；
- 若 MuPDF 加载失败：ABI（APK 包含 arm64-v8a、armeabi-v7a、x86、x86_64）或 `Document.openDocument` 路径；
- 如果要在 Android Studio 里看效果：Run `app`，首页点“低质扫描件”或“带表格公式”，右上角“调试图层”
  查看 OCR 行框、语义块、顺序号和同组连线。

## 6. 已完成验证的证据

### 6.1 当前机器（2026-12-22）

- 重新执行 `:core:test --rerun-tasks --offline`：27 个测试通过。
- `:app:assembleDebug --offline` 成功，APK 约 175 MB。
- `:app:connectedDebugAndroidTest` 在 `repdf_api35` 上 2/2 通过（详见 5.1）。
- Android Studio GUI 内的同步/运行尚未由代理验证；以上为命令行 wrapper 与 ADB 实测。

### 6.2 旧机器：离线验证与核心单测

- `:core:test`：**27 个单测全部通过**（`ReadingOrderTest` 3、`TokenFlowEngineTest` 5、
  `DocumentAnalyzerTest` 9、`OcrRefinementTest` 5、`LayoutHintTest` 5）。
- `:layoutonnx:test`（桌面 ONNX Runtime，需 `.toolchain/layout_model/pp_doclayout_s.onnx` 与
  `build/validation/pages/`；缺失时会 skip）：1 个测试通过；21 个渲染样例页上检测 233 个框，
  命中 2 个表格页、6 个公式页。
- 离线核心样例验证（PyMuPDF 渲染 + Windows 中文 OCR + 桌面 PP-DocLayout-S 提示 → `:core:validateSamples`）：
  - `低质扫描件.pdf`：2 页 → 8 个块（1 标题 + 7 段落）；
  - `带表格公式.pdf`：19 页 → 105 个 item / 192 个块 / 12 个 keep-together item / 19 个 group；
    类型分布 `HEADING=14, PARAGRAPH=82, CAPTION=41, TABLE=2, LIST=27, FORMULA=9, FIGURE=17`。
  详见 `docs/VALIDATION.md` 与 `build/validation/core_report.txt`。
- 构建：`:app:assembleDebug` 成功；最终调试 APK 约 175 MB（四 ABI + ML Kit + ONNX Runtime + MuPDF）。
  旧机器上用 Android Studio 工具链 + 国内镜像构建已验证成功；`repdf-build3.log` 等日志在
  `workspace\apk\tools\android_build\`（不随工程打包）。
- 旧机器安装了 Android Studio Rabbit 3，`workspace\apk\tools\android_build\start_android_studio.cmd` 能打开
  `repdf` 工程；相关路径/启动脚本不属于本项目，换设备后不需要。

**重要限制**：6.2 的样例验证用的是 Windows OCR（非 ML Kit），版面模型是桌面 ONNX Runtime 跑同一份
`LayoutDetector` 代码，不是 Android 上的实际执行结果；不过 5.1/6.1 已另行完成模拟器设备端冒烟，
物理真机与手工 UI 验收仍不能由它替代。

## 7. 已知问题 / 陷阱

- Android Gradle Plugin 会打印：
  `Unable to initialize metrics, ensure C:\Users\...\ .android is writable ... analytics.settings`。
  这是 AGP 匿名使用统计初始化失败，**非致命**（被当成 opt-out），与镜像、SDK、构建结果无关；可忽略。
  想消除可让该进程的 user home 可写，或修复/清理 `.android/analytics.settings`（若它是目录或只读文件）。
- 旧机器 `android_build/env.ps1` 直接 dot-source 可能被 PowerShell 执行策略拦截；用 `-ExecutionPolicy Bypass`
  或手动设置 `JAVA_HOME`/`ANDROID_HOME`。`build_module.cmd` 是给另一个 BiliDecrypt 项目用的，不是本工程。
- 模型小、480×480 输入会带来类别/合并误差：两个公式可能被合为一个 FORMULA 块（仍原子完整但粒度偏粗），
  小/大图有时被标为 FORMULA（大尺寸会按启发式降级为 FIGURE），文档测试都覆盖了这些兜底。
- 表格启发式依赖 OCR 词框对齐；嵌入图片表格直接按图片原子块处理，不受影响。
- `Model`、`PageAnalyzer` 等保留了大量可调阈值（conf score 阈值、XY-Cut 间距、聚簇重叠比、去纸底
  smoothstep 区间等）；真机实测后应按样例调参。
- 阅读器功能尚未做：目录、搜索、书签、标注导出、进度恢复。
- 已知局限：跨页段落合并保守；巨型 keep-together 组 >24 块不合并；旋转页/竖排/页边注仅基础处理；
  原生文本中的行内图片尚未替换为内联裁切。

## 8. 下一步建议（按优先级）

1. 优先修复模拟器手工检查发现的问题：阅读页文本在屏幕右侧截断、OCR 片段/段落断裂；检查
   OcrFlowText 的宽度计算、裁切 token 缩放以及扫描件段落合并，并用两个示例逐页回归。
2. 继续手工验收：首页 → 两个示例的阅读视图 → 设置（字号/行距/背景/去纸底）→ 调试图层；
   必要时调 InkMatte 阈值。
3. 在物理真机上复跑 `:app:connectedDebugAndroidTest`；真机的性能、ABI、手势/返回键与渲染仍需实测。
4. 用更多真实样例页回归后调版面模型提示阈值、表格/公式聚簇策略；可再加目录、搜索、书签、进度恢复。

## 9. 许可

- MuPDF：AGPL-3.0 或 Artifex 商业许可（分发闭源需商业授权或遵守 AGPL）。
- ML Kit：Google ML Kit 条款（中文模型随 APK 打包、离线）。
- PP-DocLayout-S：Apache-2.0；ONNX Runtime：MIT。
- 所有 PDF 处理均在设备本地；文件只复制到应用私有 `cacheDir`，不上传。

## 10. 给下一个代理的最短开场

“先读 `HANDOFF.md` 和 `docs/VALIDATION.md`。源码在 `D:\WORKSPACE\repdf`；用 JDK 17 + Android SDK 35 构建，
AVD 为 `repdf_api35`（API 35 x86_64，WHPX 可用）。模拟器冒烟测试已 2/2 通过；下一步优先修复阅读页
文本右侧截断/段落断裂，再做真机和手工 UI 验收。”
