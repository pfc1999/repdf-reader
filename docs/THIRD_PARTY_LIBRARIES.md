# Repdf 第三方库与第三方组件核查说明

> 初查对象：Repdf **0.1.1**（`versionCode = 2`）；当前复验：**0.2.0**（`versionCode = 3`），核查日期 **2026-12-24**。
> 0.2.0 只新增阅读/预处理设置，未新增或升级第三方依赖，115个运行时坐标和许可证结论保持；版本号由声明页动态读取，随包清单标题已同步0.2.0。
> 初查代码基线：`e71e40d chore: release version 0.1.1`（已包含对实验性字高/段落改动 `08b17fa` 的 revert `56b2775`）。
>
> 本文是工程侧的依赖与许可证清单，不是法律意见。发布到应用市场、向第三方分发 APK 或改为闭源商业分发前，建议由法务复核重点项和实际分发方式。

## 1. 核查范围与方法

核查了三个来源：

1. **实际打进 APK 的运行时依赖**：以 `:app:dependencies --configuration releaseRuntimeClasspath --offline` 的解析结果为准，
   不使用只在构建脚本里出现但未解析的版本。Gradle 会把部分 Compose KMP 坐标解析成 `*-android` 变体，附录按解析后的真实模块列出。
2. **许可证元数据**：读取本机 Gradle 缓存的各模块 POM；MuPDF 使用仓库内 `offline-maven` 的本地 POM。
   元数据缺失或只有上游声明时单独标注，不把“POM 没写”当成无许可证。
3. **实际 APK 内容**：解包检查 `lib/<abi>/*.so`、`assets/`、`META-INF/`，并检查随 AAR 自带的通知文件。

边界：

- “运行时模块”是解析到的 JAR/AAR/资源模块数量，不等于源码仓库数；例如 Compose 有 `ui`、`ui-graphics`、`ui-text`、多个 `-android` 变体等。
- 许可证列记录的是构件声明的许可，不代替许可证全文、第三方 notices 或对原生二进制内嵌组件的逐文件法律审计。
- MuPDF 的 native `.so`、ML Kit AAR 内的模型/底层库、ONNX Runtime native 库是随主要构件整体分发的内部内容；
  下文列出可观察到的内部模型/通知，但未声称已逐文件审计其所有上游组件。
- 本文不把第一方模块（`:app`、`:core`、`:layoutonnx`）或示例 PDF 当成第三方库；也不包含本机 JDK、Android SDK 工具本身的再分发。

## 2. 结论摘要

### 2.1 随 APK 发布的第三方模块

`releaseRuntimeClasspath` 共解析出 **115 个第三方坐标**：

| 类型 | 数量 | 说明 |
|---|---:|---|
| Apache-2.0 代码/资源模块 | **100** | AndroidX/Compose、Kotlin 标准库、协程、Firebase 基础构件、Guava ListenableFuture 等 |
| MIT | **1** | `com.microsoft.onnxruntime:onnxruntime-android:1.20.0` |
| ML Kit Terms of Service | **7** | `com.google.mlkit:*` / `com.google.android.gms:play-services-mlkit-*` OCR 相关构件 |
| Android Software Development Kit License | **4** | Play Services base/basement/tasks、ODML image |
| GNU AGPL-3.0（另有 Artifex 商业许可） | **1** | `com.artifex.mupdf:fitz:1.26.12` |
| 仅约束版本的 BOM | **2** | Compose BOM、协程 BOM；POM 声明 Apache-2.0，本身不是运行时代码 |

因此，**真正需要重点处理的合规项不是大量 Apache-2.0 的 AndroidX，而是 MuPDF 的 AGPL/商业双许可，以及 Google ML Kit 的服务条款与 bundled notice。**

### 2.2 风险摘要

| 等级 | 项目 | 事实 | 行动建议 |
|---|---|---|---|
| **高** | MuPDF `fitz:1.26.12` | 本地 POM 声明 GNU Affero General Public License；APK 实际打包 `libmupdf_java.so`（4 个 ABI）。项目文档长期记录为 AGPL-3.0 或 Artifex 商业许可双轨 | 闭源/商业分发前购买适用商业许可，或按 AGPL-3.0 履行完整义务（提供对应源码、许可证、安装/修改信息等）；不能只放一个“AGPL”标签。最终由法务确认。 |
| **高** | Google ML Kit OCR | POM 声明 **ML Kit Terms of Service**，不是 Apache/MIT；APK 打包 MLKit OCR pipeline `.so` 和 `assets/mlkit-google-ocr-models/**`。AAR 内还带 `third_party_licenses.json`（核查到 198 个名称） | 遵守 ML Kit Terms/Google APIs Terms，保留 Google 及内嵌第三方 notices；不要将 ML Kit 模型当普通 Apache-2.0 资产单独再分发。 |
| **中** | Google Play Services / ODML | 4 个传递构件 POM 声明 Android Software Development Kit License | 按 Android SDK 条款使用；关注其是否限制独立再分发 SDK 组件。 |
| **已缓解（需保持）** | APK 通知交付 | 初查时 `packaging.resources.excludes` 排除 `/META-INF/{AL2.0,LGPL2.1}`，且 `META-INF` 只有 `*.version`/元数据。后续已新增应用内“开源与第三方声明”页面，并把许可证/清单放入 `assets/licenses/`（debug/release APK 均实际包含；见第8节） | 保留此页面和随包声明资产，升级依赖时同步更新；`META-INF` excludes 仍存在，不要删除应用内声明而只依赖被排除的文件。 |
| **低** | Apache/MIT/EPL 测试库 | 均为宽松或测试期许可；JUnit 5 为 EPL-2.0，JUnit 4/Hamcrest 仅测试 | 保留版权/许可证文本，测试依赖不随 APK 分发。 |

### 2.3 APK 内实际观察到的 native 库

debug APK（0.1.1初查及0.2.0复验）的 `lib/` 下每个 ABI 有 5 个 `.so`：

| native 文件 | 所属 | 许可证/条款 |
|---|---|---|
| `libmupdf_java.so` | MuPDF `fitz:1.26.12` | AGPL-3.0 / Artifex 商业许可 |
| `libonnxruntime.so`、`libonnxruntime4j_jni.so` | ONNX Runtime Android `1.20.0` | MIT |
| `libmlkit_google_ocr_pipeline.so` | ML Kit Chinese OCR 16.0.1/相关传递组件 | ML Kit Terms of Service 等 |
| `libandroidx.graphics.path.so` | `androidx.graphics:graphics-path:1.0.1` | Apache-2.0 |

APK 内含 `arm64-v8a`、`armeabi-v7a`、`x86`、`x86_64` 四套。`assets/mlkit-google-ocr-models/**` 是 ML Kit 构件自带模型；
第一方另放置 `assets/models/pp_doclayout_s.onnx`（见第 4 节）。没有发现其他独立 native `.so`、第三方字体或图标资产。

## 3. 运行时直接依赖逐项说明

`app/build.gradle.kts` 的直接声明及最终解析如下。`project(":core")`、`project(":layoutonnx")` 是第一方模块，不列作第三方。

| 直接声明 / 实际解析 | 解析版本 | 用途（代码中的实际角色） | 声明许可证 | 备注 |
|---|---:|---|---|---|
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.0.21 | Kotlin 标准库；应用/核心/布局模块都依赖 | Apache-2.0 | Kotlin Gradle 插件自动加为运行时根，非显式手写 implementation |
| `com.artifex.mupdf:fitz` | 1.26.12 | MuPDF JNI：打开 PDF、StructuredText 提取、页面渲染、native `.so` | **AGPL-3.0 / Artifex 商业** | 本地 `offline-maven` POM；APK 四 ABI；最高合规优先级 |
| `com.google.mlkit:text-recognition-chinese` | 16.0.1 | 端上 bundled 中文 OCR（离线，识别文字/行框） | **ML Kit Terms of Service** | 传递引入 7 个 MLKit/GMS OCR 构件；不是 OSS 许可证 |
| `com.microsoft.onnxruntime:onnxruntime-android` | 1.20.0 | Android 端 ONNX Runtime，执行 PP-DocLayout-S 版面检测 | MIT | 仅 android artifact 打进 APK；桌面 `onnxruntime` 不随 APK |
| `androidx.compose:compose-bom` | 2024.09.03 | BOM/版本约束，不产生运行时代码 | Apache-2.0 | 约束 Compose 为 1.7.3（Material3 1.3.0 由声明/解析确定） |
| `androidx.compose.ui:ui` → 实际 `ui-android` | 1.7.3 | Compose UI 基础（布局、Modifier、绘图等） | Apache-2.0 | KMP 请求解析为 Android 变体 |
| `androidx.compose.ui:ui-graphics` / `ui-graphics-android` | 1.7.3 | ImageBitmap、Canvas、Color、图形绘制 | Apache-2.0 | 同一 Compose 图形栈的元数据/Android 变体 |
| `androidx.compose.foundation:foundation` → `foundation-android` | 1.7.3 | LazyColumn、基础布局、BasicTextField、Canvas、滚动等 | Apache-2.0 | 传递带来 foundation-layout/material-ripple 等 |
| `androidx.compose.material3:material3` → `material3-android` | 1.3.0 | Material3 控件：Scaffold/Card/Button/AlertDialog/Slider 等 | Apache-2.0 | 传递带来 material-icons-core/material-ripple 等 |
| `androidx.activity:activity-compose` | 1.9.3 | ComponentActivity setContent、BackHandler、rememberLauncherForActivityResult | Apache-2.0 | 同时引入 activity/activity-ktx/lifecycle 等 |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | 2.8.6 | `viewModel()` 工厂与 Compose 集成；ReaderViewModel 生命周期 | Apache-2.0 | Android 变体及 lifecycle 多个传递模块 |
| `androidx.lifecycle:lifecycle-runtime-compose` | 2.8.6 | `collectAsStateWithLifecycle` | Apache-2.0 | Android 变体由 Gradle 解析 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.9.0 | Android 主线程调度、viewModelScope、StateFlow 等 | Apache-2.0 | 根 BOM/核心/coroutines-core-jvm 由传递解析 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-play-services` | 1.9.0 | ML Kit/Task `.await()` 的协程桥接 | Apache-2.0 | 不做 Firebase 云服务调用 |

**不属于第三方运行库但容易混淆的声明**：

- `layoutonnx` 的 `compileOnly("com.microsoft.onnxruntime:onnxruntime:1.20.0")` 和其 testImplementation 是桌面/测试用的同版本 ONNX Runtime；APK 里是 Android artifact，不应把桌面 JAR 重复算入。
- `implementation(project(":core"))`、`implementation(project(":layoutonnx"))` 为第一方模块。
- `testImplementation`/`androidTestImplementation` 见第 5 节，不随 APK 发出。

### 3.1 运行时非 Apache 许可证模块逐项清单

| 坐标 | 版本 | POM 声明 | 说明 |
|---|---:|---|---|
| `com.artifex.mupdf:fitz` | 1.26.12 | GNU Affero General Public License（本地 POM；上游另有商业许可） | AGPL 内核/JNI，四 ABI native 均随 APK |
| `com.microsoft.onnxruntime:onnxruntime-android` | 1.20.0 | MIT License | 含 ONNX Runtime Java/JNI；MIT 宽松，保留版权许可 |
| `com.google.mlkit:text-recognition-chinese` | 16.0.1 | ML Kit Terms of Service | 应用直接使用的 bundled 中文 OCR 构件 |
| `com.google.mlkit:text-recognition-bundled-common` | 17.0.0 | ML Kit Terms of Service | OCR bundled 公共实现传递依赖 |
| `com.google.mlkit:common` | 18.11.0 | ML Kit Terms of Service | MLKit 公共运行时 |
| `com.google.mlkit:vision-common` | 17.3.0 | ML Kit Terms of Service | Vision 公共组件 |
| `com.google.mlkit:vision-interfaces` | 16.3.0 | ML Kit Terms of Service | Vision 接口 |
| `com.google.android.gms:play-services-mlkit-text-recognition-chinese` | 16.0.1 | ML Kit Terms of Service | GMS 包装层，非 Google Play 动态下载模型；本轮是 bundled AAR |
| `com.google.android.gms:play-services-mlkit-text-recognition-common` | 19.1.0 | ML Kit Terms of Service | GMS OCR 公共层 |
| `com.google.android.gms:play-services-base` | 18.5.0 | Android Software Development Kit License | Play Services 基础 |
| `com.google.android.gms:play-services-basement` | 18.4.0 | Android Software Development Kit License | Play Services 基础 |
| `com.google.android.gms:play-services-tasks` | 18.2.0 | Android Software Development Kit License | Task API（ML Kit异步结果） |
| `com.google.android.odml:image` | 1.0.0-beta1 | Android Software Development Kit License | MLKit/ODML 图像类型传递依赖 |
| `com.google.guava:listenablefuture` | 1.0 | POM 无 license 字段；上游 Guava 项目为 Apache-2.0 | 仅接口类；用上游 LICENSE 核对，不应因 POM 缺字段当无主代码 |

ML Kit 7 个 POM 声明项与 Android SDK 4 项之外，其余 100 个代码/资源模块在 POM 为 Apache-2.0（其中 ListenableFuture 是上述上游核对项）。
独立检查 ML Kit OCR AAR 时还发现它自带 `third_party_licenses.json`，包含 Abseil、AndroidX、TensorFlow/TFLite 等 198 个名称；
这是 AAR 内部通知集合，不应误当作本应用另外解析了 198 个 Gradle 依赖，也不能因当前 APK 看不到 notices 就忽略。

## 4. 随包模型与其他第三方内容

| 内容 | 位置/大小 | 来源/用途 | 许可/条款 | 核查意见 |
|---|---|---|---|---|
| PP-DocLayout-S ONNX 模型 | `app/src/main/assets/models/pp_doclayout_s.onnx`，4,917,852 bytes | PaddlePaddle/PaddleOCR 的 PP-DocLayout-S，端上版面/公式/表格等提示 | 上游模型卡标注 Apache-2.0 | 属随包分发的第三方模型资产，虽 Apache-2.0 仍建议保留模型来源、版权与许可证；见 [模型卡](https://huggingface.co/PaddlePaddle/PP-DocLayout-S) |
| ML Kit bundled OCR 模型 | APK `assets/mlkit-google-ocr-models/**`；来自 `text-recognition-chinese`/bundled-common AAR | TFLite/OCR 识别、文本检测、脚本识别等内部模型 | ML Kit Terms of Service 与 AAR 内 notices | 不把模型文件提取后单独商用/再分发；随合法引入的 MLKit 构件使用 |
| MuPDF JNI native | APK `lib/*/libmupdf_java.so` | AAR `offline-maven/.../fitz-1.26.12.aar` | AGPL-3.0 / 商业 | 原生二进制不能因源码是 Kotlin 就规避 AGPL；闭源分发先处理商业授权 |

未发现应用自己打包的第三方字体、图片图标包或额外词典；UI 图标主要是 Material/Compose 自带矢量/字体/核心图标构件。

## 5. 构建、测试与可选脚本依赖（不随 APK 发布）

### 5.1 构建工具链

| 工具 | 版本 | 配置位置 | 许可 | 说明 |
|---|---:|---|---|---|
| Gradle Wrapper / Gradle | 8.9 | `gradle/wrapper/gradle-wrapper.properties`，腾讯镜像下载 | Apache-2.0（Gradle 项目） | 构建工具，不打进 APK |
| Android Gradle Plugin | 8.7.3 | 根 `build.gradle.kts` | Apache-2.0（POM 核对） | Android 构建；SDK 工具链另受 Android SDK 条款 |
| Kotlin Gradle Plugin（Android/JVM） | 2.0.21 | 根 build.gradle.kts | Apache-2.0 | 编译工具 |
| Kotlin Compose Compiler Gradle Plugin | 2.0.21 | 根 build.gradle.kts，`kotlin.plugin.compose` | Apache-2.0（POM 核对） | Compose 编译器插件，不随 APK |
| Android SDK Platform / Build-Tools / Platform-Tools | compileSdk/targetSdk 35；Build-Tools 35.0.0；minSdk 26 | `app/build.gradle.kts` | Android SDK Terms / Google 相关条款 | 属外部 SDK 工具，不是本仓库再分发库；aapt2、adb 等不打包进 APK |
| JDK 工具链 | 17（本机 `D:\APP\Android\jdk-17`） | app/core/layoutonnx | 以所用 JDK 发行版为准 | 仅构建；本审计未把 JDK 算成应用运行库 |

### 5.2 测试依赖（JVM/Android，不随正式 APK）

`:app`/`:core`/`:layoutonnx` 的 `testRuntimeClasspath` 与 `:app` 的 `debugAndroidTestRuntimeClasspath` 相对运行时多出的模块如下。
它们只在测试 APK/测试 JVM 中使用；其中运行时已出现的模块不在本表重复。

| 坐标 | 解析版本 | 使用范围 | 许可证（POM） |
|---|---:|---|---|
| `org.jetbrains.kotlin:kotlin-test-junit5` | 2.0.21 | app/core/layout JVM 测试直接声明 | Apache-2.0 |
| `org.jetbrains.kotlin:kotlin-test` | 2.0.21 | Kotlin 测试断言支持 | Apache-2.0 |
| `org.junit.jupiter:junit-jupiter` | 5.10.2 | JVM 测试聚合 | EPL-2.0 |
| `org.junit.jupiter:junit-jupiter-api` | 5.10.2 | JUnit5 API | EPL-2.0 |
| `org.junit.jupiter:junit-jupiter-engine` | 5.10.2 | JUnit5 引擎 | EPL-2.0 |
| `org.junit.jupiter:junit-jupiter-params` | 5.10.2 | JUnit5 参数化测试 | EPL-2.0 |
| `org.junit.platform:junit-platform-commons` | 1.10.2 | JUnit Platform 公共 | EPL-2.0 |
| `org.junit.platform:junit-platform-engine` | 1.10.2 | JUnit Platform 引擎 | EPL-2.0 |
| `org.junit.platform:junit-platform-launcher` | 1.10.2 | JUnit Platform 启动器 | EPL-2.0 |
| `org.junit:junit-bom` | 5.10.2 | JUnit 版本 BOM | EPL-2.0 |
| `org.opentest4j:opentest4j` | 1.3.0 | JUnit 断言异常 API | Apache-2.0 |
| `androidx.test.ext:junit` | 1.2.1 | Android instrumentation JUnit 扩展 | Apache-2.0 |
| `androidx.test:runner` | 1.6.2 | AndroidJUnitRunner | Apache-2.0 |
| `androidx.test:core` | 1.6.1 | Android 测试核心 | Apache-2.0 |
| `androidx.test:core-ktx` | 1.6.1 | Android 测试核心 Kotlin 扩展 | Apache-2.0 |
| `androidx.test:monitor` | 1.7.2 | 测试监视/进程支持 | Apache-2.0 |
| `androidx.test.services:storage` | 1.5.0 | Android 测试服务存储 | Apache-2.0 |
| `androidx.concurrent:concurrent-futures-ktx` | 1.1.0 | Android 测试的协程 Future 桥接 | Apache-2.0 |
| `junit:junit` | 4.13.2 | Android instrumentation 传递使用 | EPL-1.0 |
| `org.hamcrest:hamcrest-core` | 1.3 | JUnit4 传递匹配器 | BSD-3-Clause（上游；缓存 POM 无 license 字段） |
| `com.microsoft.onnxruntime:onnxruntime` | 1.20.0 | `layoutonnx` compileOnly/test 的桌面 JVM 推理；不打包 Android APK | MIT |

另外，`:app` 的 `debugAndroidTestRuntimeClasspath` 重用了运行时已有的 `kotlin-stdlib`、Compose/AndroidX、coroutines、ONNX Android 等模块，
因此没有在表内重复。`:app:testDebugUnitTest` 通过的 2 个测试位于 app JVM；设备测试用 AndroidX Test/JUnit4；
core/layout 的测试使用 JUnit Jupiter 5（EPL-2.0）。EPL 对测试库不要求把应用本体改为 EPL，但分发测试工具本身时应保留其许可/源码获取说明。

### 5.3 可选验证脚本

- `tools/validation/render_pages.py` 内 `import fitz as pymupdf`，仅是离线验证用的 **PyMuPDF**，没有 `requirements.txt` 锁定版本；
  不在 Gradle 依赖、不在 APK 内。PyMuPDF 上游通常为 AGPL/商业双轨，若单独分发该脚本或其二进制也需复核许可；
  不运行该脚本的用户不受影响。
- `tools/validation/winocr.ps1` 调用 Windows 自带 OCR，不引入第三方 NuGet/npm 库；其余脚本只用到 Python 标准库。
- `build/`、`.toolchain/` 下工具与缓存产物被 `.gitignore` 忽略；不是本应用 APK 的运行时依赖清单。

## 6. 许可证文本/来源链接

| 简称 | 官方链接 | 备注 |
|---|---|---|
| Apache-2.0 | https://www.apache.org/licenses/LICENSE-2.0 | AndroidX/Compose、Kotlin、协程、Firebase 基础等；保留版权与 NOTICE |
| MIT | https://opensource.org/license/mit | ONNX Runtime；保留 copyright/permission |
| EPL-2.0 | https://www.eclipse.org/legal/epl-v20.html | JUnit Jupiter/Platform 5.10.2 测试期 |
| EPL-1.0 | https://www.eclipse.org/legal/epl-v10.html | JUnit4.13.2 测试期 |
| AGPL-3.0 | https://www.gnu.org/licenses/agpl-3.0.html | MuPDF；另可向 Artifex 获取商业许可 https://mupdf.com/license |
| ML Kit Terms | https://developers.google.com/ml-kit/terms | ML Kit OCR 构件及模型使用；并参阅 Google APIs Terms |
| Android SDK Terms | https://developer.android.com/studio/terms | Play Services/ODML SDK 构件与工具链 |
| PP-DocLayout-S | https://huggingface.co/PaddlePaddle/PP-DocLayout-S | 模型卡 license: apache-2.0 |
| Guava ListenableFuture | https://github.com/google/guava | 缓存 POM 没写 license；上游为 Apache-2.0；版本1.0且 jar 只含接口类 |
| Hamcrest Core | https://github.com/hamcrest/hamcrest-core | 上游 BSD-3-Clause；缓存 POM 没写 license，且只测试期 |

## 7. 后续合规操作建议

1. **首先确定 MuPDF 商业/AGPL 路线**：若应用闭源分发，采用 Artifex 商业许可并保存许可凭证；若走 AGPL，则准备完整对应源码、许可证文本、构建说明及 AGPL 要求的安装/修改信息。
2. 保留 Google ML Kit Terms 与 AAR 自带第三方通知。现已将官方 `third_party_licenses.txt/json` 随 APK 放入 `assets/licenses/`，并在应用内“开源与第三方声明 → ML Kit 第三方声明（198项）”可离线逐项查看；升级 ML Kit 时需重新从新 AAR 提取并更新。
3. 发布版本保留 AndroidX/Kotlin/ONNX Runtime 等 Apache/MIT 的 copyright、LICENSE、NOTICE（如上游提供）；不要仅依赖本清单链接代替许可证全文。
4. 每次升级依赖重新运行 Gradle 解析、比较 POM/license 与 APK native/assets；不要只凭 artifact 名字判断许可证，例如 ML Kit 的 POM 不是 Apache。
5. 不建议为了“清许可证”随意剔除 AndroidX 传递模块；若改依赖或启用 minify，重新跑完整测试、APK 资产清单和许可证核查。

## 附录 A：APK `releaseRuntimeClasspath` 解析结果逐项清单（115 项）

以下为 Gradle 解析后的坐标/版本（包含2个版本约束 BOM；关系列“直接/直接变体”对应第3节声明，其余是传递依赖）。
许可证来自 POM；“AGPL-3.0/商业”按 MuPDF 本地 POM/项目历史；“Apache-2.0（上游）”为 POM 缺 license 的 ListenableFuture 经上游核对。

| 坐标（group:artifact） | 版本 | 关系 | 许可证 |
|---|---:|---|---|
| `androidx.activity:activity` | 1.9.3 | 传递 | Apache-2.0 |
| `androidx.activity:activity-compose` | 1.9.3 | 直接 | Apache-2.0 |
| `androidx.activity:activity-ktx` | 1.9.3 | 传递 | Apache-2.0 |
| `androidx.annotation:annotation` | 1.8.1 | 传递 | Apache-2.0 |
| `androidx.annotation:annotation-experimental` | 1.4.1 | 传递 | Apache-2.0 |
| `androidx.annotation:annotation-jvm` | 1.8.1 | 传递 | Apache-2.0 |
| `androidx.appcompat:appcompat` | 1.6.1 | 传递 | Apache-2.0 |
| `androidx.appcompat:appcompat-resources` | 1.6.1 | 传递 | Apache-2.0 |
| `androidx.arch.core:core-common` | 2.2.0 | 传递 | Apache-2.0 |
| `androidx.arch.core:core-runtime` | 2.2.0 | 传递 | Apache-2.0 |
| `androidx.autofill:autofill` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.collection:collection` | 1.4.4 | 传递 | Apache-2.0 |
| `androidx.collection:collection-jvm` | 1.4.4 | 传递 | Apache-2.0 |
| `androidx.collection:collection-ktx` | 1.4.4 | 传递 | Apache-2.0 |
| `androidx.compose.animation:animation` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.animation:animation-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.animation:animation-core` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.animation:animation-core-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.foundation:foundation-android` | 1.7.3 | 直接 | Apache-2.0 |
| `androidx.compose.foundation:foundation-layout` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.foundation:foundation-layout-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.material:material-icons-core` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.material:material-icons-core-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.material:material-ripple` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.material:material-ripple-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.material3:material3-android` | 1.3.0 | 直接 | Apache-2.0 |
| `androidx.compose.runtime:runtime` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.runtime:runtime-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.runtime:runtime-saveable` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.runtime:runtime-saveable-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-android` | 1.7.3 | 直接 | Apache-2.0 |
| `androidx.compose.ui:ui-geometry` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-geometry-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-graphics` | 1.7.3 | 直接 | Apache-2.0 |
| `androidx.compose.ui:ui-graphics-android` | 1.7.3 | 直接 | Apache-2.0 |
| `androidx.compose.ui:ui-text` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-text-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-unit` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-unit-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-util` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose.ui:ui-util-android` | 1.7.3 | 传递 | Apache-2.0 |
| `androidx.compose:compose-bom` | 2024.09.03 | 直接（BOM 约束） | Apache-2.0 |
| `androidx.concurrent:concurrent-futures` | 1.1.0 | 传递 | Apache-2.0 |
| `androidx.core:core` | 1.13.1 | 传递 | Apache-2.0 |
| `androidx.core:core-ktx` | 1.13.1 | 传递 | Apache-2.0 |
| `androidx.cursoradapter:cursoradapter` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.customview:customview` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.customview:customview-poolingcontainer` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.drawerlayout:drawerlayout` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.emoji2:emoji2` | 1.3.0 | 传递 | Apache-2.0 |
| `androidx.emoji2:emoji2-views-helper` | 1.3.0 | 传递 | Apache-2.0 |
| `androidx.exifinterface:exifinterface` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.fragment:fragment` | 1.3.6 | 传递 | Apache-2.0 |
| `androidx.graphics:graphics-path` | 1.0.1 | 传递 | Apache-2.0 |
| `androidx.interpolator:interpolator` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-common` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-common-java8` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-common-jvm` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-livedata` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-livedata-core` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-livedata-core-ktx` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-process` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-android` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-compose` | 2.8.6 | 直接 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-compose-android` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-ktx` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-runtime-ktx-android` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-android` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-compose` | 2.8.6 | 直接 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-compose-android` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-ktx` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.lifecycle:lifecycle-viewmodel-savedstate` | 2.8.6 | 传递 | Apache-2.0 |
| `androidx.loader:loader` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.profileinstaller:profileinstaller` | 1.3.1 | 传递 | Apache-2.0 |
| `androidx.resourceinspection:resourceinspection-annotation` | 1.0.1 | 传递 | Apache-2.0 |
| `androidx.savedstate:savedstate` | 1.2.1 | 传递 | Apache-2.0 |
| `androidx.savedstate:savedstate-ktx` | 1.2.1 | 传递 | Apache-2.0 |
| `androidx.startup:startup-runtime` | 1.1.1 | 传递 | Apache-2.0 |
| `androidx.tracing:tracing` | 1.0.0 | 传递 | Apache-2.0 |
| `androidx.vectordrawable:vectordrawable` | 1.1.0 | 传递 | Apache-2.0 |
| `androidx.vectordrawable:vectordrawable-animated` | 1.1.0 | 传递 | Apache-2.0 |
| `androidx.versionedparcelable:versionedparcelable` | 1.1.1 | 传递 | Apache-2.0 |
| `androidx.viewpager:viewpager` | 1.0.0 | 传递 | Apache-2.0 |
| `com.artifex.mupdf:fitz` | 1.26.12 | 直接 | AGPL-3.0 / Artifex 商业许可 |
| `com.google.android.datatransport:transport-api` | 2.2.1 | 传递 | Apache-2.0 |
| `com.google.android.datatransport:transport-backend-cct` | 2.3.3 | 传递 | Apache-2.0 |
| `com.google.android.datatransport:transport-runtime` | 2.2.6 | 传递 | Apache-2.0 |
| `com.google.android.gms:play-services-base` | 18.5.0 | 传递 | Android SDK License |
| `com.google.android.gms:play-services-basement` | 18.4.0 | 传递 | Android SDK License |
| `com.google.android.gms:play-services-mlkit-text-recognition-chinese` | 16.0.1 | 传递 | ML Kit Terms of Service |
| `com.google.android.gms:play-services-mlkit-text-recognition-common` | 19.1.0 | 传递 | ML Kit Terms of Service |
| `com.google.android.gms:play-services-tasks` | 18.2.0 | 传递 | Android SDK License |
| `com.google.android.odml:image` | 1.0.0-beta1 | 传递 | Android SDK License |
| `com.google.firebase:firebase-annotations` | 16.0.0 | 传递 | Apache-2.0 |
| `com.google.firebase:firebase-components` | 16.1.0 | 传递 | Apache-2.0 |
| `com.google.firebase:firebase-encoders` | 16.1.0 | 传递 | Apache-2.0 |
| `com.google.firebase:firebase-encoders-json` | 17.1.0 | 传递 | Apache-2.0 |
| `com.google.guava:listenablefuture` | 1.0 | 传递 | Apache-2.0（上游核对） |
| `com.google.mlkit:common` | 18.11.0 | 传递 | ML Kit Terms of Service |
| `com.google.mlkit:text-recognition-bundled-common` | 17.0.0 | 传递 | ML Kit Terms of Service |
| `com.google.mlkit:text-recognition-chinese` | 16.0.1 | 直接 | ML Kit Terms of Service |
| `com.google.mlkit:vision-common` | 17.3.0 | 传递 | ML Kit Terms of Service |
| `com.google.mlkit:vision-interfaces` | 16.3.0 | 传递 | ML Kit Terms of Service |
| `com.microsoft.onnxruntime:onnxruntime-android` | 1.20.0 | 直接 | MIT |
| `javax.inject:javax.inject` | 1 | 传递 | Apache-2.0 |
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.0.21 | 直接 | Apache-2.0 |
| `org.jetbrains.kotlin:kotlin-stdlib-common` | 2.0.21 | 传递 | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.9.0 | 直接 | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-bom` | 1.9.0 | 传递（BOM 约束） | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | 1.9.0 | 传递 | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm` | 1.9.0 | 传递 | Apache-2.0 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-play-services` | 1.9.0 | 直接 | Apache-2.0 |
| `org.jetbrains:annotations` | 23.0.0 | 传递 | Apache-2.0 |

### A.1 解读

- 表中 `androidx.compose.*`、`lifecycle-*`、`activity*` 等很多条目是构建工具解析出的 AAR 及其 metadata/variant 依赖，不是项目主动逐个引入；
  它们共同构成 Jetpack Compose/Material3/Activity/Lifecycle 栈，POM 均声明 Apache-2.0。
- `com.google.android.datatransport:*`、`com.google.firebase:firebase-components/encoders/annotations` 是 ML Kit 传递带进来的 Firebase 基础库，
  并不是本项目初始化了 Firebase 云服务；POM 声明 Apache-2.0。Google 的 Play Services/MLKit 运行时则按上表条款处理。
- `org.jetbrains.kotlin:kotlin-stdlib-common` 与平台 BOM 可能不是独立的 APK dex 文件，但属于实际解析图，列在表中以保持可复现；
  真正验证 APK 内哪些 native `.so`、模型存在，以第2.3、4节为准。
- 同一库的 `.module` metadata 可能只声明版本约束而非其本身再分发；解析坐标计数按 Gradle 唯一模块数统计。

## 附录 B：复现核查命令

```powershell
$env:JAVA_HOME='D:\APP\Android\jdk-17'
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat :app:dependencies --configuration releaseRuntimeClasspath --offline --no-daemon --console=plain
.\gradlew.bat :app:dependencies --configuration debugUnitTestRuntimeClasspath --offline --no-daemon --console=plain
.\gradlew.bat :app:dependencies --configuration debugAndroidTestRuntimeClasspath --offline --no-daemon --console=plain
.\gradlew.bat :core:dependencies --configuration testRuntimeClasspath --offline --no-daemon --console=plain
.\gradlew.bat :layoutonnx:dependencies --configuration testRuntimeClasspath --offline --no-daemon --console=plain
```

APK 检查可读取 `app/build/outputs/apk/debug/app-debug.apk` 的 zip 目录，查看 `lib/`、`assets/mlkit-google-ocr-models/`、
`assets/models/pp_doclayout_s.onnx`、`META-INF/`；许可证来源优先查 `%USERPROFILE%\.gradle\caches\modules-2\files-2.1` 对应坐标的 POM
以及 `offline-maven/com/artifex/mupdf/fitz/1.26.12/fitz-1.26.12.pom`。

## 8. 2026-12-24 应用内声明交付状态

- 首页新增“开源与第三方声明”入口；页面源码 `app/src/main/java/com/repdf/app/ui/LegalNoticesScreen.kt`。
  页面显示实际安装包的版本号，列出 MuPDF、Google ML Kit、ONNX Runtime、PP-DocLayout-S、AndroidX/Compose/Kotlin/协程、
  Google Play Services/ODML 的许可与用途，并可查看许可证全文、ML Kit 服务条款链接、上游链接与完整115项坐标清单。
- 随 APK 的声明资产（`app/src/main/assets/licenses/`，debug/release 均包含）：
  - `apache-2.0.txt`：Apache Software Foundation 官方 Apache-2.0 全文；
  - `agpl-3.0.txt`：GNU 官方 AGPL-3.0 全文；
  - `onnxruntime-MIT.txt`：Microsoft ONNX Runtime v1.20.0 的 MIT 文本；
  - `runtime-components.txt`：由本说明附录A生成的115个运行坐标/版本/直接或传递/声明许可证清单（页面内可查）；
  - `mlkit-third-party.txt`（2,382,265 bytes）与 `mlkit-third-party-index.json`：从随包 `text-recognition-chinese:16.0.1` AAR
    原样提取的官方 `third_party_licenses.txt/json`，索引198项；应用内可离线查看名称列表及每项原文。
    读取时按 UTF-8 字节偏移切片并解码，不依赖网络。
- 实测 debug APK 含 `assets/licenses/**` 与测试样例，release APK 只含 `assets/licenses/**`、不含 `assets/samples/**`。
  首页 release 资源 `show_builtin_samples=false` 隐藏“示例文档”两个卡片；debug 资源为 true 保留测试样例。
  release APK 为离线构建产物 `app/build/outputs/apk/release/app-release-unsigned.apk`（未配置生产签名；发布前需正式签名）。
  为打包该离线 release，`lint.checkReleaseBuilds=false`（lint-gradle 未缓存），正式发布流水线仍应联网单独跑 lint。
- 声明页面是工程披露，不代替法务审查；尤其 MuPDF 若走商业发布路线仍须取得 Artifex 许可或完整履行 AGPL。
