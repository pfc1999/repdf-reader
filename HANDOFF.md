# Repdf 交接文档（换设备 / 下一次会话先读）

最后更新：2026-12-24（Asia/Shanghai）
源码目录：克隆得到的仓库根目录（以下用 `<repo>` 表示）
当前版本：`0.2.2`（`versionCode = 5`）

> **2026-12-26 最新本地状态（尚未推送/发布；当前 main 基于 v0.2.1 标签，版本已升到 0.2.2 / code 5）**
> - 首页底部新增动态版本显示 `版本 <versionName>`；随后 `app/build.gradle.kts` 升至 `0.2.2 / versionCode 5`，
>   为后续首次包含墨水屏与ABI分包的正式版本准备。未创建/推送`v0.2.2`标签，也未运行发布签名。
> - 已按用户要求放弃行级分页实验并重置到 `634bd12`（v0.2.1）；实验历史只保留在本地分支
>   `backup/eink-experimental-20261226`，不在当前 main。当前 main 只含下面两个新提交，较 origin/main 为
>   ahead 2 / behind 1（origin 多发布后的文档提交），推送前需整理到最新远端之上，不能移动已发布标签。
> - `e668fc2 feat: add e-ink monochrome appearance without reader paging changes`：复用最初墨水屏纯UI部分，
>   首页持久化开关，Home/Cache/Notices/Preprocess白底黑字去卡片底色/阴影，Material主题中性色；Reader只改
>   背景前景为白/黑、加载转圈改静态文字，未改LazyColumn滚动、翻页、页码跳转/重新排版。未引入音量翻页。
>   模拟器API35实测首页/缓存空态/预处理/阅读页白底黑字，开关重启持久化，无FATAL；JVM回归通过。
> - `c7a79ca build: split APKs by ABI`：`app/build.gradle.kts`开启ABI splits，仅
>   `arm64-v8a`/`armeabi-v7a`/`x86_64`，无universal、无32位x86。实测Debug包61.8/49.7/65.2MB，
>   未签名Release包51.8/39.7/55.2MB（旧universal Debug168.3MB）；逐包确认只有一个ABI目录，x86_64 debug可安装启动。
>   CI上传glob；release.yml改为构建/分别签名/合并SHA256SUMS/上传3 APK；sign-release.ps1默认arm64输出且
>   增加ExpectedVersion检查，其它ABI显式InputApk/OutputApk。`-CheckOnly -ExpectedVersion 0.2.1`通过。
>   未实际生产签名/推送/触发Actions；下个发布需升版本并使用新标签。runbook已同步ABI分包。

> 环境记录（2026-12-22，以下为原开发机配置；公开环境请用环境变量或本机 SDK/JDK 路径）：
> Android Studio Rabbit 2 2026.2.2 Patch 3；开发工具已整理到稳定路径：Android SDK
> `%LOCALAPPDATA%\Android\Sdk`、JDK 17（示例路径 `D:\APP\Android\jdk-17`）；
> `local.properties`、项目 Gradle JDK 和用户环境变量已指向这些路径。已用项目 wrapper
> 离线构建成功并重新执行 `:core:test`（27 个通过）。同日补装 Android Emulator 37.3.10、
> `system-images;android-35;default;x86_64`，创建 AVD `repdf_api35`（Pixel 6，Android 15/API 35）；
> 宿主 **WHPX 可用**，模拟器以**可见窗口**运行并完成冒烟。随后完成 `带表格公式.pdf` 的逐字裁切
> 重排专项：`:core:test` 35 个通过，设备端 3/3 通过（含新的排版质量回归），真机仍未验收。

> **2026-12-23 第一轮新增并验证（模拟器 API 35）**
> - 重排阅读页底部新增页码栏/跳转对话框；调试图层新增“跳转页码”，两者都验证了直接输入页码跳转。
> - 内置 `samples/low_quality_scan.pdf` 已替换为根目录 `低质扫描件2.pdf` 的逐字节副本（2 页、907900 字节、
>   SHA-256 `728C7907...01CE0A`）；新样例目前版面结果 `{FIGURE=9, HEADING=3}`，旧的“必须有 PARAGRAPH”断言已移除，
>   仍验证两页 OCR 非空、crop token、重排 items。
> - `Aa 设置 → 页面预处理`：可添加多条页码范围规则（起止页、全部/奇数页/偶数页、上/下/左/右边距 0–40%，
>   按页面宽高百分比处理）；重叠页取规则列表中先添加者。可启用全局二值化（默认阈值200、
>   最小污点像素4，可调）；预览实时调用与真实分析相同的 `PageImageProcessor`；点“应用并重新解析”按选定方案
>   重新 OCR/版面分析/渲染。应用后的方案随结果写入本地缓存（见第二轮说明）。
> - 已通过：`:core:test` 42、`:app:testDebugUnitTest` 2、`:app:connectedDebugAndroidTest --offline` **5/5**
>   （API35 模拟器，107.89 秒）。截图/说明见 `docs/VALIDATION.md`。
> - 真机 realme API31 上一版本已完成两项冒烟及单独重测的第三项；`06b4067` 的触摸/拆分字形 DP 对齐修复只完成了
>   单测、真机定向诊断和模拟器全套回归，**尚未在真机完成修复后的最终复测**。

> **2026-12-23 第二轮追加（同一模拟器）**
> - 预处理预览顶部新增“跳转”：复用页码输入对话框校验 1..总页数，跳到指定预览页（实测第1页输入2→第2/2页）。
> - 每条范围规则新增旋转校正：关闭/自动/手动。自动为暗墨行水平投影粗搜±45°（1°步进）再±0.25°/0.05°细化，
>   用 Otsu 阈值选墨点；0.12°以下或相对0°得分提升不足1%视为0。手动滑块 -45°..+45°、整数度，正=顺时针。
>   执行顺序为 **旋转（白底、扩画布保留四角）→ 对旋转后的页面按百分比裁切 → 二值化**。新扫描第2页自动测得0.00°
>   （本就正立）；合成顺时针倾斜8°栅格实测估计-8.10°，模拟器 Canvas倾斜8°实测-8.10°、真实扫描手动5°走完OCR管线。
>   核心测试合成倾斜+8°/-6°分别估计-8°/+6°。自动是启发式，空白页/无文字图/强表格线可能估计不准，可改手动。
> - **本地处理缓存**：`DocumentCache` 在 `filesDir/repdf_cache/<源PDF SHA-256>/` 原子写入 `source.pdf`、处理后的
>   每页 `pages/0000.png...`、Java 序列化的 `analysis.bin`（完整 ReflowDocument、DocumentLayout、PageContent、PageMeta、
>   实际预处理设置）与 `meta.json`。正常分析完成后自动缓存；首页新增“缓存列表（N）”按钮进入独立列表页，
>   每条显示标题、页数、处理时间、源大小、处理方式/缓存大小，并有“打开缓存 / 重新处理 / 清除缓存”。
>   - 打开缓存：`ReaderViewModel.loadFromCache` → `CachedPageSource` 只读元数据/反序列化/PNG，**不调用 ReaderSession、
>     OCR 或版面 ONNX**；重排、调试图层、裁切 token 全部由缓存图还原。退出/杀进程后仍有效（filesDir 持久）。
>   - 重新处理：仅该条目，读取其保存的预处理设置，以原 PDF 重新走完整分析并原子覆盖同一 SHA-256 条目（成功前保留旧缓存）。
>   - 清除缓存：只删除该条目目录并从列表移除，其他条目不受影响。
>   - 同一源 PDF 重复处理按内容哈希去重（更新同一项）；列表更新发生在返回首页/列表时。缓存写入失败只记日志，不影响阅读。
> - 最终通过：`:core:test` **45**（+3：旋转设置优先、正立估计0、±倾斜带符号修正；原42）；`:app:testDebugUnitTest` **2**；
>   `:app:connectedDebugAndroidTest --offline` **8/8**（121.529秒），新增 `DocumentCacheTest`（保存→关闭live session→
>   加载反序列化各结果全等→缓存页/裁切→删除后列表与磁盘消失）及 `PreprocessPipelineTest` 的旋转测试。
> - 模拟器手工实测：新扫描首页处理约9–14秒（含写缓存）→返回首页显示“缓存列表（1）”→打开缓存约3.6秒且 logcat 无
>   RepdfOcr（仅有旧日志之前的记录）→调试图层正常→重新处理约11秒且列表时间更新仍仅1条→清除缓存后列表空、目录无条目。
>   预览跳转、手动+9°实时预览、自动预览/日志、缓存列表布局均已截图，见 `docs/VALIDATION.md`。
> - 提交历史：第一轮 `2b841d3`；本轮提交见 `git log` 最新。真机仍未连接，本轮新功能及全部8项自动设备测试仅模拟器 API35。

> **2026-12-23 第三轮（当前最终实现）：分块缓存 + 渐进发布 + 断点续读 + 三阶段流水线**
> - `DocumentCache` 缓存格式升级 v2，旧 v1 目录列表忽略。目录为 `filesDir/repdf_cache/<源SHA256>/source.pdf`、
>   `manifest.bin`（Java序列化、临时文件 fsync 后原子替换）、`generations/<gen>/chunks/chunk_ssssss_eeeeee/`
>   （`payload.bin`=每页 `PageContent`+`PageMeta`，以及该页生效位图 `page_NNNN.png`）。最终 `ReflowDocument`/`DocumentLayout`
>   在打开/发布时由已提交页面轻量重算；生成缓存不再等整本 `SessionResult`，也不保存整本最终模型为唯一数据源。
> - `DocumentCache.CacheChunkWriter`：分析到一页立即收进 writer，PNG 马上编码写入隐藏暂存 chunk；首块 **2页**，之后
>   第2页起每 **10页**一块（最后余数也算一块）。每块 payload/PNG写完才 rename 成正式 chunk，再原子更新 manifest；
>   manifest 记录 generation 状态 PROCESSING/COMPLETE、completedPages、chunk范围/字节、预处理设置、处理标签。
>   优雅取消的 writer finally 会把已收到但尚未满块的暂存页 flush 成 PROCESSING 的部分块；进程被杀最多丢未落盘的当前暂存页。
> - Generation/断点：primary PROCESSING 可打开/恢复；`DocumentCache.load` 只读清单 chunk、反序列化页面、重算重排，不跑 OCR/模型。
>   重新处理时旧 primary COMPLETE 保留，新 generation 放 pending；pending 完成才提升为 primary 并删除旧 gen。
>   pending 也可中断续读；`beginFresh` 相同预处理/页数且已 PROCESSING 时返回原 generation+completedPages；`beginReprocess`
>   优先恢复 pending。缓存列表显示“部分可读 N/M”“重新处理待续 N/M”，文案/按钮改成继续读取/继续处理。清缓存仍只删当前id。
> - `ReaderSession` 拆成 `initialize` / `preparePage`（只碰 MuPDF：extract+scale+render/预处理） /
>   `analyzePrepared`（只用准备好的 bitmap+extracted：OCR/版面）；旧 `analyze` 用同一路径顺序兼容测试。
> - `ReaderViewModel.runPipeline`：`coroutineScope` 内 renderer 预取协程 →`Channel<PreparedPage>(1)`→ 串行 analyzer →
>   发布 →`Channel<CacheWritePage>(2)`→ IO writer 协程。渲染下一页与当前页 OCR/版面同时进行，PNG/序列化/落盘又与下一页分析
>   重叠；写入队列满则回压分析，预取最多多持1张位图，避免无界内存。MLKit/ONNX 仍单页串行，不做多OCR实例并发。
> - 渐进：每页分析后更新 done；第一次即发布，此后新增≥2页或到末尾发布前缀 `DocumentAnalyzer+ReflowBuilder`（在 Default）。
>   首块2页、之后10页同时是缓存粒度；发布粒度约2页以便更早看到新页。阅读页 loading只到第一页可读；底栏显示
>   “已就绪 N / M 页 · 后台继续解析”，页脚未完成显示“已显示前N/M页，后续继续解析中”，完成后才“全文完”。
>   `CropLoader.updateMetas` 支持同一 token LRU 上追加页元数据；前缀文档替换时 LazyColumn listState保留。
>   PageJumpDialog 新增 readyPages：处理中仅允许跳到已就绪页，输入后续页给“仍在解析”提示；`Aa设置→页面预处理`在
>   processing 时按钮禁用并注明等待完成，避免未就绪页元数据无法预览。缓存恢复的 partial 先显示已有页，再初始化引擎继续。
> - 模拟器手工验证（API35，可见）：
>   - 新扫描2页：OCR页0在约8秒完成并立刻进入阅读页（底栏“已就绪1/2·后台继续解析”），约2秒后逐字裁切图已实显；
>     页1随后完成，底栏一度显示正在写缓存，最终全文完。日志：`published1/2`→约5.7秒后`published2/2`→约1.55秒后
>     `committed 0..2 ... COMPLETE/2`→`reader ready`。截图 `build/feature-progressive-partial-content.png`。
>   - 带表格公式19页：等 `committed 0..2 ... PROCESSING/2` 后立刻 `am force-stop`，重启首页显示缓存1项；列表
>     “部分可读2/19”“已落盘前2页…从第3页继续”，磁盘只有正式 chunk0..2，无临时目录。点“继续读取”4秒后已有前2页正文可读，
>     日志首个后续 OCR 是 `page 3`（没有重跑0/1/2），prefix发布4/19,6/19…，之后 `committed 2..12`，继续到
>     `published19/19`→`committed12..19 COMPLETE/19`→ready；总续跑约64秒（含命令轮询开销）。截图
>     `build/feature-cache-partial-resumable.png`、`build/feature-progressive-resumed-partial.png`。
> - 最终自动测试：`:core:test` **45**、`:app:testDebugUnitTest` **2**；`:app:connectedDebugAndroidTest --offline`
>   **9/9**通过（149.654秒），新增/重写 `DocumentCacheTest` 2项：①真实扫描带裁切+二值化走增量writer、关闭live session后
>   从v2反序列化全等、缓存页/裁切/原始页预览、清除；②25页合成页不跑OCR，验证首块2、后续10、flush部分块、断点续写、
>   精确chunk names/ranges、pending reprocess期间旧完整缓存可读、恢复pending、完成后旧gen删除。原7项全部回归通过。
> - 已知边界：GPU/多OCR实例并行尚未做（用户要求先做前两条）；重复页跨页合并/provisional前缀仍可能在发布边界微调；
>   逐字裁切图片在发布后异步加载，短时灰色占位；force-stop无法执行finally，暂存未满块会丢（已提交块安全）；
>   缓存列表是进入屏幕时快照，后台完成时不在列表页不会自动刷新推送（重新进入列表/返回首页会刷新）。

> **2026-12-23 第四轮（当前最终交互）：首次处理第一页前先进入预处理设置**
> - `ReaderRoute` 对 `cachedEntryId == null`（首页新打开 PDF/示例、缓存列表“重新处理”）传 `startInPreprocess=true`；
>   直接打开完整/部分缓存仍 false，不改变“下一次直接打开/自动续读”。
> - `ReaderViewModel.preparePreprocessSetup` 仅打开 `PdfPageSource(path)` 作为预览源，读取总页数并置
>   `ReaderUiState.awaitingPreprocess=true, loading=false, processing=false`；不创建 ReaderSession/Ocr/Layout，不分析第0页，
>   不 beginFresh、不建缓存目录。`applyPreprocess` 在 awaiting 状态才真正 `load()`（fresh）或 `loadForReprocess(...新设置)` 开始。
>   “重新处理”进入设置时用 `DocumentCache.suggestedReprocessPreprocess` 预填 pending/primary 最近保存的预处理。
> - `ReaderScreen` 在 `awaitingPreprocess` 时只显示全屏 PreprocessScreen，底部按钮文案“应用并开始解析”；点取消或系统返回调用
>   `cancelPreprocessSetup()` 关闭预览源回首页，不产生 OCR/缓存。预览复用同一 `PageImageProcessor`：预览页 scale 首次从
>   `PdfPageSource.extractPage` 的尺寸按 analysisScale 算出并缓存，`renderPreview` 只处理原页用于显示。确认后 load 会关闭
>   预览源并由正式 ReaderSession 重新打开，所选 settings 通过 beginFresh/beginReprocess 生效。处理中在阅读页内仍禁止改预处理。
> - 手工（API35）：清数据打开低质扫描，立即出现设置页原页预览、“未应用任何处理”、按钮“应用并开始解析”；等待约4秒期间
>   logcat 无 RepdfOcr/RepdfCache/RepdfProgress，`files/` 只有profileInstalled，无repdf_cache。点取消回首页，缓存列表（0），
>   仍无任何OCR/缓存文件。再次打开设置并点“应用并开始解析”后日志才出现 `RepdfOcr: page0`→`published1/2`→最终ready，缓存生成。
>   - 已缓存“低质扫描件”从列表打开直接进入第1/2页，3秒内无 preprocessing 界面、无 RepdfOcr。
>   - 列表点“重新处理”进入带保存设置的预处理页且无OCR；取消后回首页，旧缓存列表仍1项，manifest/source完好，无pending新生成。
> - 截图：`build/feature-preprocess-before-first-page.png`；文字/无日志证据见 `docs/VALIDATION.md`。最终测试结果见该文档第四轮。

> **2026-12-23 第五轮（当前最终实现）：页码范围直接输入；扫描字母上下标/下划线不截断**
> - `PreprocessScreen.PageStepper` 原中间静态 Text 改为 `PageNumberField`：BasicTextField，数字键盘，最多5位，
>   宽52dp、描边浅底；非法/超总页数时红边且不提交，失焦恢复当前有效值。合法值即时 onValueChange：改起始若大于结束
>   则把结束提高到起始，改结束若小于起始则把起始降到结束；总页数1..N约束不变，原 +/- 保留。
>   实测设置页新增规则，EditText初值起始1/结束2；把起始清空键入2后两字段为2/2，再把结束键入1后两字段自动1/1，
>   期间无OCR/缓存（仍在首次打开预处理阶段）。截图 `build/feature-page-range-input.png`、`build/feature-page-range-typed.png`。
> - **OCR扫描字形（主要缺陷来源）**：原 `OnDeviceOcr.refineLine` 只按水平列分字，却给每个 token bbox 都用 OCR 行框的
>   top/bottom；下划线长横线还会把相邻字母的列投影连在一起。新增纯JVM `core/InkGeometry.kt`：
>   - `columnInkCounts` 保留原有列投影分字，但对行高64%以下的底部区域，某一行连续暗像素≥max(8,0.85×行高) 判为横向
>     装饰线，仅从`columnInk`分字计数中排除该行；字形列本身仍计数，因此下划线文字能正确切成多个字母但下划线不会丢。
>   - `extendVerticalBounds` 以每个 OCR unit/glyph 的 x列为准，从原始 OCR box top/bottom 向外逐像素查找暗墨，允许≤
>     max(2,0.16×行高)空白间隙（让与字形略有分离的装饰下划线/上下标也能连到本token），上下各最多延伸
>     max(3,0.38×行高)，遇到较长空白立即停，避免把相邻正文行拉进crop。仅扩展、不收紧正常行框，正常token尺寸行为保持。
>   - `refineLine`在生成每个`SourceElement`时用扩展后的top/bottom换算pt坐标；源`SourceLine.bbox/baseline`仍是原OCR行，
>     因此`crop.top < lineTop`或`crop.bottom > lineBottom`会自然传到`OcrToken`与`CropLoader`（按新bbox重新裁切和做InkMatte）。
>   - 上标/下标可能仍与所属拉丁词合为一个token，但cut图包含其真实上浮/下沉位置与完整高度；若OCR单独成token也可通过偏移定位。
> - **Flow布局**：`TokenFlowEngine.layout` 原按固定`lineIndex*lineHeightPx+topOffset`，负topOffset会在首行出Canvas、
>   token高于行槽会在末行被裁或压下一行。现每行先计算`extraTop=max(0,-topOffsetPx)`和
>   `extraBottom=max(0,topOffsetPx+heightPx-lineHeightPx)`；行origin累加上一行extraBottom和本行extraTop，
>   每个placed y=origin+token.topOffsetPx，`FlowLine.heightPx`含额外占用，`FlowLayoutResult.heightPx`为最后一行实际底；
>   Canvas高度随layout.heightPx增长。无偏移普通token的额外量0，既有换行/对齐/缩进结果与高度保持。
> - 纯JVM新增/扩展5项测试（core45→50）：InkGeometry ①合成下划线贯穿两字，未过滤gap有墨，过滤后gap计数0且两字列仍>0；
>   ②合成上标在线框上方、下标/下划线在线框下方，扩展边界分别保留top=5、bottom=36、bottom=34。TokenFlow新增
>   ③首行负偏移上标高度6px不被裁剪，首行origin/normal token下移6；④下标底部超出6px将下一行推到36，总高66；
>   ⑤末行下划线crop高35>行槽30时整体height35不裁。原TokenFlow8项全部通过。
> - 模拟器真实OCR兼容：新扫描+预处理管线5项定向快速回归通过（`pixel-split lines`/fallback计数保持）。完整回归结果见
>   `docs/VALIDATION.md` 第五轮；最终提交见`git log`最新。仍未做GPU、多OCR并发、原生矢量文字垂直基线/真实下划线专项。

> **2026-12-24 第十轮（当前最终实现，0.2.1 / versionCode 4）：应用内仓库入口与发布流程归档**
> - 首页底部新增可点击的“项目源代码 · GitHub · pfc1999/repdf-reader”，通过`LocalUriHandler`打开
>   `https://github.com/pfc1999/repdf-reader`；应用本身仍无INTERNET权限。模拟器实测可见、点击后
>   `org.chromium.webview_shell/.WebViewBrowserActivity`收到该URL并打开，返回应用后首页保持正常。
> - README顶部与发布手册加仓库链接。`docs/RELEASING.md`重写归档：普通main提交只跑CI，只有`v*`标签触发
>   Release；记录版本/标签一致要求、Secrets、Actions最小权限、SHA固定、Linux runner、签名验签、故障处理、
>   0.2.0成功发布记录。手册只本地提交，不上传、不触发发布。
> - 远端修复：setup-android v3因`sdkmanager tools`已废弃而失败，升级固定v4；Windows runner的Bash
>   `sdkmanager`不可用且Gradle解析AGP插件失败，Release改与CI一致的ubuntu-latest；sign-release.ps1跨平台
>   （Windows用gradlew.bat/apksigner.bat/zipalign.exe/aapt2.exe；Linux用无扩展名命令），本地Windows抛错
>   测试密钥复测签名通过。首次0.2.0 GitHub Release最终成功（tag v0.2.0=>920aaa5，CI#4、Release#4）。
> - 版本升**0.2.1 / versionCode 4**：app/build.gradle、README当前版本、HANDOFF、第三方清单当前版本、
>   runtime-components清单标题同步；新增`docs/release-notes/v0.2.1.md`。0.2.1功能变更仅首页GitHub链接与文档，
>   核心算法/依赖/许可未变。
> - 全量回归：core **58/58**、app JVM **4/4**、API35设备 **12/12**，设备报告时间**122.44秒**，0失败。
>   首次connected任务因模拟器进程已退出报No connected devices，重新启动repdf_api35后全量通过（非测试失败）。
> - 发布按`docs/RELEASING.md`：提交并推main→等CI成功（预热Gradle cache）→push annotated tag v0.2.1→
>   Release工作流签名/验证/发布。**已成功发布**：CI #5成功，Release #5用时2分22秒；v0.2.1 Release含
>   `repdf-0.2.1-release.apk`（约158MB）和`SHA256SUMS.txt`，APK SHA256
>   `c78b06f7e2fd5a9befdff9218d78c6a2d31fce9ee1f60f547175b8b343b6728b`与校验文件一致。v0.2.1指向634bd12。
>   不要移动已发布v0.2.0/v0.2.1。期间GitHub直连网络短暂不稳定，单次通过用户提供的本机代理`127.0.0.1:7890`
>   完成标签推送；不要把代理配置写入仓库或Secrets。

> **2026-12-24 第九轮（历史，0.2.0 / versionCode 3）：段落接续与孤立列表纠错**
> - `LayoutBlock/ReflowBlock` 增 `lastLineNearlyFull`（默认false）。`PageAnalyzer.isNearlyFullLine` 用几何而非字符数：
>   `tolerance = max(1,line.fontSize)*2.25`（约2字宽），要求行右边界距当前regionRight≤容差且行宽≥regionWidth−容差；
>   独立列宽/左右边界均参与判断，标记保留到跨页merge。PageAnalyzer段落末行记录此值，ReflowBuilder透传并在merge取current值。
> - 同叶段落续行：若上一行`lastLineNearlyFull && !TextUtil.endsWithTerminal`，允许跳过“下一行currentIndent>0.65em且
>   prevIndent≤0.45em即新段”的弱缩进切分，避免满行未结束后下一行OCR假缩进切段；字号差、明显段距/pitch、真正短行
>   （<74%宽且无满行证据）、终止标点（含现有冒号/分号等）仍按原优先级分段。不是无条件把下一行并入。
> - 孤立列表误判：`PageAnalyzer.processLeaf`遍历带下标，前瞻同一leaf后续非空文本；若无更多文本则看后续reading-order leaf
>   首个非空文本（`firstNonEmptyText`）。`nextNonEmptyText`遇`FlowItem.Obj`返回内部barrier，禁止跨图表/公式吞并。
>   仅当当前段落非列表、本行`isListParagraph`、`nextText != null && !isListParagraph(nextText)`、上一行近乎满行且未终止，
>   才作为`isolatedWrappedContinuation`进入普通段落续行检查，不再在此行强制开LIST；通过后续字号/间距/缩进检查后直接进入
>   原paragraph builder，因此`LayoutBlock.type=PARAGRAPH`（debug/布局/重排一致），无需Reflow事后改kind或拼接tokens。
>   连续两项列表（下一行仍是marker）不吸收；冒号/句末引出的真实单条列表因上一行terminal不吸收；明显视觉间距仍会先
>   判为边界；下一普通段不会因这一修正被自动吞并；未满足正向证据的孤立项仍保留LIST，避免把所有一项目列表降级。
> - 新增5个core JVM用例覆盖：满行未终止+假缩进续段；终止标点/真短行仍分段；约2字宽几何容差；P–孤立LIST–P误判吸收
>   （布局块与Reflow块均无LIST，文本并入上段且不含后段）；冒号后的真实单项及连续两项LIST保留。旧参考条目/跨页等测试不改。
>   全量：core **58/58**、app JVM **4/4**、API35设备 **12/12**（123.321秒）通过。
> - 版本明确保持 **0.2.0 / versionCode 3**。重新离线构建release仍为`app-release-unsigned.apk`，165757472字节，新SHA256
>   `8C00FD0C31EDA17F83C32CE9866915BEE0DA61752FFC464DA5A57F0011ABF8B4`；aapt2确认0.2.0/code3，samples条目0、licenses6项。
>   仍是unsigned，正式发布需生产签名（沿用上一轮说明，不重新用debug key签名演示）。

> **2026-12-24 第八轮（历史，0.2.0）：五项阅读/预处理设置**
> - ① `ReaderSettings.headingScale` 滑块改为 **1.00–2.00×**（`valueRange=1f..2f, steps=19`，0.05步进），
>   `ReaderScreen.styled` 同步 `coerceIn(1f,2f)`；副标题比例公式在1.0时收敛为1.0，L4基底不再保留1.04。
> - ② `PageRangeRule.action: PageRangeAction=PROCESS/REMOVE`（默认PROCESS）；首条命中规则仍优先。REMOVE plan
>   `removePage=true`、`changesImage=false`，忽略该规则自身边距/旋转和全局二值化，不参与像素处理。
>   `ReaderSession.initialize` 按原PDF页号筛选保留物理页并用新 `PageIndexMapSource` 映射逻辑页→物理页；返回保留页数，
>   `preparePage(logical)`映射到物理页提取/渲染/plan，但 `PageMeta/PageContent.pageIndex` 输出逻辑连续0..N-1；
>   被移除页从不进入render/OCR/layout/cache。`CachedPageSource` 按缓存preprocess重建相同映射用于原图预览/字形变体。
>   缓存按保留页存储；重新编号后底部总页数/跳转与重排一致。`ReaderUiState.sourcePageCount` 保存原PDF页数供规则编辑，
>   `CachedDocument.sourcePageCount` 在load时由原始PDF取得。全移除允许：ticket total0完成，ViewModel不卡loading，
>   `EmptyDocumentView`显示“所有页面已被移除/调整移除规则”，可重新进入预处理且仍显示原PDF页数并可恢复保留页。
>   规则预览命中REMOVE显示“此页命中移除规则…”占位，不发preview；UI动作瓦片“裁切/校正后保留 / 移除页面”。
> - ③ 边距四向滑块 `valueRange=0f..100f`，`coerceIn(0,100)`；新增 `PercentField` 可手输0–100（最多3位数字，
>   合法值即时生效，空/越界红框不提交、失焦恢复）。`CropMargins.toPixelCrop` 从旧0..95改为0..100；极端/冲突边距
>   仍保证至少1×1且不越界（新增JVM边界测试）。预览摘要及规则说明已写入规则，页码说明强调始终原PDF页号。
> - ④ `PagePreprocessSettings.standardPdfMode: StandardPdfMode.SOURCE_TEXT(默认)/RENDERED_IMAGE`，预处理页新增
>   “标准 PDF（带文本层）处理来源”卡与双FilterChip。SOURCE_TEXT保留MuPDF原生文字（字体/粗斜/位置）；
>   RENDERED_IMAGE即使无规则也forceRaster→端上OCR/切字（`PageKind.SCANNED`）。SOURCE_TEXT若命中裁切/旋转/二值化
>   像素规则仍自动raster以保证规则生效；REMOVE始终优先。cache processingLabel加入“标准PDF按图像”。
>   预览始终走原始PDF原页号：ViewModel优先`session.originalPageSource`/`cachedSource.originalPageSource()`/`previewSource`，
>   不再拿逻辑kept页号当预览索引。
> - ⑤ `ReaderSettings.glyphDisplay: GlyphDisplayMode.ORIGINAL_IMAGE(默认)/BINARY`；Aa设置“OCR 切字显示”双Chip。
>   `PageBitmapSource.renderGlyphVariant(pageIndex,scale,binarize,threshold,minSpeckle)`：与活动页相同的旋转/裁切几何，
>   但不含二值化（ORIGINAL_IMAGE）或强制阈值二值化（BINARY；沿用preprocess阈值/污点，即使全局二值化关闭也能预览显示）；
>   PdfPageSource用隔离cache key，CachedPageSource从原始PDF重新渲染同几何变体；CropLoader只改OCR切字crop来源，不改
>   解析/OCR输入，不写缓存/不重解析；figure/table等裁切块与原生矢量文字不受影响。切换即时重绘，CropLoader缓存key
>   包含displayMode及阈值/污点；ReaderScreen produceState keys包含glyphDisplay和阈值参数。
> - 测试：新增core3项（100%边距、REMOVE优先/不处理像素、默认模式）→core **53/53**；新增 `ReaderSettingsTest` 2项→
>   app JVM **4/4**；新增 `AnalysisSettingsTest` 3项（标准PDF源文本/渲染OCR、移除首映射第二页、移除全部得0页）+
>   原9项→设备 **12/12**，总计147.858秒。真实2页native fixture `app/src/androidTest/assets/standard_two_pages.pdf`
>   （pypdf生成，含Helvetica文本层）不随APK。`gradlew :core:test :app:testDebugUnitTest :app:connectedDebugAndroidTest
>   --offline`全绿。手工debug验证：标准模式说明切换；手输上边距100→摘要“裁切”；移除规则预览占位；全移除后空状态；
>   “调整移除规则”恢复原2页预览并改为仅移除第1页，重解析底部“第1/1页”；Aa标题比例1.30与OCR切字两Chip可操作；
>   原始切字为灰底扫描字形，切换二值化为纯黑粗字且未重解析。截图 `build/feature-remove-rule.png`、
>   `build/feature-all-pages-removed.png`、`build/feature-glyph-original.png`、`build/feature-glyph-binary.png`。
> - 版本 **0.2.0 / versionCode 3**；声明资产清单标题同步0.2.0，第三方依赖集合未变。release离线构建成功：
>   `app/build/outputs/apk/release/app-release-unsigned.apk`，165757472字节，SHA256
>   `B98C7B2D74E01F489A9F4A33A51AB07A57E4AF5BCD67E1E2BA0F2E908FB1E89F`；aapt2确认versionName0.2.0/code3、
>   release bool/show_builtin_samples=false，assets/licenses/**齐全且assets/samples/**数量0。用debug key仅在build/临时签名的
>   release副本安装验证Home无示例、声明页显示Repdf0.2.0；正式发布仍需生产签名。

> **2026-12-24 第七轮（历史，0.1.1）：APK内第三方声明页；release移除两个内置测试PDF**
> - 新增 `app/src/main/java/com/repdf/app/ui/LegalNoticesScreen.kt`，Home新增入口“开源与第三方声明”，
>   `AppScreen.Notices`挂载。主页面本地显示实际安装versionName、MuPDF/MLKit/ONNX/PP-DocLayout-S/AndroidX/Kotlin/Google运行库
>   的版本、用途、许可；可打开本地许可证全文、外部许可/模型链接、完整运行时组件清单。
> - `app/src/main/assets/licenses/`（debug/release均打包）：`apache-2.0.txt`（官方11358字节）、`agpl-3.0.txt`（GNU官方34523字节）、
>   `onnxruntime-MIT.txt`（ORT v1.20.0上游MIT原文）、`runtime-components.txt`（由THIRD_PARTY_LIBRARIES附录A生成115坐标清单）、
>   `mlkit-third-party.txt`（2382265字节）+`mlkit-third-party-index.json`（从text-recognition-chinese:16.0.1 AAR原样提取）；
>   UI用JSON的198项name/start/length对txt UTF-8字节切片，在ML Kit子页逐项离线查看原文。主页面不要求联网，外部链接可失败静默。
> - 手工debug APK验证：主页→声明页见Repdf0.1.1与各卡片；ML Kit索引显示198项，点击Abseil显示Apache原文；返回后打开AGPL全文；
>   滚到底点击完整清单显示115项。无FATAL。截图 `build/feature-third-party-notices-main.png`、
>   `build/feature-third-party-mlkit-index.png`、`build/feature-third-party-mlkit-notice.png`、`build/feature-third-party-agpl.png`、
>   `build/feature-third-party-components.png`。
> - **Release排除测试样例**：`git mv`两个PDF从 `app/src/main/assets/samples/` → `app/src/debug/assets/samples/`，debug仍两份齐全；
>   `app/src/main/res/values/bools.xml`默认true，`app/src/release/res/values/bools.xml`false；HomeScreen按
>   `R.bool.show_builtin_samples`隐藏整个“示例文档”区与两张卡。debug仍显示。`app/build.gradle.kts`新增
>   `lint { checkReleaseBuilds=false }`（离线缺lint-gradle31.7.3；正式发布CI应联网补lint）。
> - 实际`:app:assembleRelease --offline`成功：`app/build/outputs/apk/release/app-release-unsigned.apk`，165741084字节，
>   SHA256 `1B8888396916BD76A5A9DAD2F521740FE29D0C2936BE0434DBC55A68DE1D91CE`；aapt2确认versionName0.1.1/versionCode2，
>   resource `bool/show_builtin_samples=()false`。tar检查release `assets/licenses/**`齐全且无`assets/samples/**`；
>   debug APK176413131字节仍含samples与licenses，资源bool true。为UI验证把release副本用Android debug keystore仅在build/下
>   临时签名安装，Home只见打开/缓存列表/声明入口，无示例文档/测试PDF（`build/feature-release-home-no-samples.png`）；
>   该debug签名副本不是生产签名交付物，正式发布必须用生产密钥签名。release目前未配置生产签名。
> - 自动回归（debug资源含测试PDF）：`:core:test`50/50、`:app:testDebugUnitTest`2/2、`:app:connectedDebugAndroidTest --offline`
>   9/9通过，119.764秒；所有旧真实OCR/缓存/排版测试继续读取debug samples通过。文档：`docs/THIRD_PARTY_LIBRARIES.md`新增第8节，
>   README说明debug样例/release隐藏及声明页。

## 1. 当前状态（一句话）

已完成 Kotlin + MuPDF + 端上 OCR + 端上版面模型的 PDF 重排阅读器源码、APK、单元测试、离线样例验证
和 Android 15/API 35 模拟器设备端冒烟（MuPDF JNI、ML Kit OCR、ONNX Runtime 均实际运行）。
`带表格公式.pdf` 已从整句裁切改为**像素投影逐字裁切**：正文不再右侧截断、字号一致、英文词间距修正，
标题不再被拆成多块，并可调“标题/正文比例”。2026-12-23 又加入了页码跳转、新扫描样例与页面预处理流程。
真机已完成首轮冒烟，最新边界修复的真机回归待补；其余残留见第 8 节。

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
│  ├─ src/debug/assets/samples/   仅 debug 的两个测试样例 PDF（release 不含）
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
  首轮 **2/2 通过**（47.694 秒）；加入专项回归后最终 **3/3 通过，0 failed / 0 skipped**（117.68 秒）。
  - `lowQualityScanPipeline`：通过（最终 5.659 秒；专项修复未改低质扫描件算法）。
  - `tablesFormulasPipeline`：通过（最终 48.009 秒）。
  - `ReflowQualityTest.tablesSampleUsesPerGlyphWrappingAndStableTypography`：通过（62.774 秒）；
    最终 `QUALITY tables: blocks=179 tokens=9594 overflow=0 titleLines=2`。
  - logcat 显示从 APK 加载 x86_64 `libonnxruntime4j_jni.so`；ONNX 的 unused-initializer 警告不影响通过。
- 随后 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 并启动 `com.repdf.app/.MainActivity` 成功；
  首页正常显示，点击“低质扫描件”可进入阅读页并显示 OCR 重排内容。截图位于被忽略的
  `build/repdf-home-emulator.png`、`build/repdf-reader-emulator.png`。
- 首轮手工检查发现右侧截断、碎片/段落断裂；针对 `带表格公式.pdf` 的修复与最终效果见 5.2。
- 模拟器必须带窗口运行才能直接观察：`emulator.exe -avd repdf_api35 -no-audio -no-boot-anim -no-snapshot-load
  -gpu swiftshader_indirect -memory 3072 -cores 4`（不要加 `-no-window`）。窗口标题
  `Android Emulator - repdf_api35:5554`，可同时用 `adb shell screencap` 留截图。

### 5.2 `带表格公式.pdf` 逐字裁切重排专项（2026-12-22 晚间）

用户要求先聚焦这份样例，暂不调低质扫描件。修复内容：

- **整行 token 导致右截断**：`OnDeviceOcr` 现在保留 ML Kit 文字/行框，在分析位图上用 Otsu 阈值逐列投影，
  取真实字形边界；CJK 每字一个 crop token（含左右半字距），英文按词保持整词（词内子片段 no-break，
  合成空格清除碎片间隙）。投影不可用/对齐异常才回退旧 ML Kit 元素几何拆分。目标样例 19 页日志均
  `pixel-split ... fallback=0`。
- **英文词间距**：优先尊重 ML Kit 行文字的 OCR 空格；标点（如 `Transformer,PET)`）根据字形/标点边界
  拆出单词并插入显式空格；以行盒高度判断大间隙，避免把斜体单词内部字距误断词。
- **行尾截断/溢出**：`TokenFlowEngine` 按合法断点贪心取行；标点不能行首时把前一个 token 一起 push 到
  下一行；不可断的 Latin 串实在放不下才强制换行；换行点丢弃空格宽度；单个仍超宽 token 在渲染层等比缩到列宽。
- **字号一致**：`PageAnalyzer.buildTokens` 对一个块用 OCR 行高中位数作统一参考（不再每行各自为政）；
  `ReflowBuilder` 跨页合并扫描段时也统一参考高度。标题/正文比例设置见 `ReaderSettings.headingScale`
  （Aa 设置新增滑块，1.05×–1.80×，默认1.30×；H2/H3系数0.62/0.34）。正文始终是设置的字号基准。
- **标题断块**：相邻同层级且间隙≤较小行高45%的 HEADING 块合并，并把紧邻标题行连成一个居中大标题，
  默认1.30×下完整标题两行居中，不再把末字单独挤出。段落/列表/图注的原始排版属性不变。
- **新增回归测试**：`ReflowQualityTest` 用真实设备 OCR token/裁剪图检查无边列溢出、块内单一字号基准、
  Fig.1 英文还原为独立单词、标题合并为两行居中。JVM 测试由27增至 **35 个通过**；设备端最终 **3/3 通过**。
- **实测截图（被 Git 忽略）**：`build/repdf-tables-final-top.png`（默认1.30×最终首页正文）、
  `build/repdf-settings-heading.png`（设置滑块）、`build/repdf-tables-heading-160.png`（调到1.60×；
  标题变三行而正文不变）、`build/tables-fixed3-caption.png`（英文图注）、
  `build/repdf-tables-figure2-final.png`（表2/图2原子块与周围正文）。
- **尚未完美**：OCR 会把少量英文单词识别成带空格的碎片（如 Fig.2 的 `Topo l ogy`）；个别段落仍被拆得偏碎；
  这些是后续 OCR 后处理/段落合并阈值工作，不属于右截断回归。详见 `docs/VALIDATION.md`。

### 5.3 旧开发机的阻塞与复现方法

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

- `:core:test --rerun-tasks --offline`：最终 **35 个测试通过**（专项修复后）。
- `:app:assembleDebug --offline` 成功，APK 约 175 MB。
- `:app:connectedDebugAndroidTest --offline` 在可见窗口的 `repdf_api35` 上最终 **3/3 通过**（详见 5.1/5.2）。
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

1. 继续处理 `带表格公式.pdf` 的残留：OCR 后处理合并被识别成碎片的英文词（如 `Topo l ogy`），以及
   大段正文被拆碎的版面阈值；随后翻查第 5–19 页的表/公式/图注/实验波形图与跨页段落。
2. 低质扫描件暂缓：其算法未针对专项改动，之后单独手工验收去纸底、字号一致性与段落合并。
3. 在物理真机上复跑 `:app:connectedDebugAndroidTest`；真机的性能、ABI、手势/返回键与渲染仍需实测。
4. 用更多真实样例页回归后调版面模型提示阈值、表格/公式聚簇策略；可再加目录、搜索、书签、进度恢复。

## 9. 许可

- MuPDF：AGPL-3.0 或 Artifex 商业许可（分发闭源需商业授权或遵守 AGPL）。
- ML Kit：Google ML Kit 条款（中文模型随 APK 打包、离线）。
- PP-DocLayout-S：Apache-2.0；ONNX Runtime：MIT。
- 所有 PDF 处理均在设备本地；文件只复制到应用私有 `cacheDir`，不上传。

## 10. 给下一个代理的最短开场

“先读 `README.md`、`HANDOFF.md` 和 `docs/VALIDATION.md`。源码在仓库根目录 `<repo>`；用 JDK 17 + Android SDK 35 构建，
AVD 为 `repdf_api35`（API 35 x86_64）。当前版本 0.2.1；JVM 回归 core 58/58、app 4/4，设备端 12/12。
README、VALIDATION 与最近几轮 HANDOFF 覆盖了段落接续/列表、页面移除、标准PDF来源、切字显示、第三方声明和
release 自动签名/发布流程；下一步是配置 GitHub 远端与发布 Secrets，再推分支/标签并验收签名产物。”
