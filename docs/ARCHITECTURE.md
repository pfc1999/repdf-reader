# Repdf 架构说明

## 1. 设计目标与不变量

重排的输入是 PDF 页面，输出是单一阅读流中的“可流动文本 + 原子对象”。必须保住：

1. **阅读顺序**：左栏 → 右栏，双栏改上下堆叠后仍按读序展开；通栏元素（标题、跨栏图）作为分带打断。
2. **图文对应**：图/表与它的图注、正文中引用它的段落是同一个 keep-together 组；
   图注只在同一页内绑定；每个引用段落只挂到最近的一个图/表组，避免传递串联。
3. **对象完整性**：公式、表格、图表是原子块，不在行内被拆开。
4. **段落属性**：标题层级、首行缩进、悬挂缩进、段前距、对齐。
5. **原始视觉位置是最后手段**：只在读序兜底和同页相对次序时使用。

允许变化：原始 x 坐标、行宽与换行点、双栏→上下堆叠、字号、行距。

## 2. 处理流水线

```text
PDF path
  │
  ▼
PdfPageSource.extractPage()          MuPDF StructuredTextWalker
  ├─ 文本行（SourceLine + runs + 字符四边）          原生 PDF
  ├─ 图像块 bbox                                    所有页面
  └─ 矢量路径 bbox                                  原生页有文本层时用于聚类
  │
  ├─ 文本可用? ── 是 ──► PageKind.NATIVE
  │                        + VectorRegionBuilder → SourceObject(VECTOR)
  │
  └────────────── 否 ──► renderPage(analysisScale) → AndroidDrawDevice
                            → OnDeviceOcr (ML Kit 中文, 端上)
                            → 行/词像素框 ÷ scale → 页面 pt 坐标 → PageKind.SCANNED
  │
  ▼
PdfPageSource.renderPage(analysisScale) → OnDeviceLayoutModel（PP-DocLayout-S, ONNX Runtime Android）
  └─ 480×480 拉伸 + ImageNet 归一化 → [M,6] 检测 + num_dets → LayoutHint（页面 pt）
  │
  ▼
List<PageContent>  （统一坐标：页面 pt，左上原点；可选 layoutHints 模型提示）
  │
  ▼
DocumentAnalyzer
  ├─ 去页眉/页脚/页码（跨页重复 + 位置带 + 页码正则）
  ├─ PageAnalyzer（每页，读序 + 语义块）
  │    ├─ 小公式图片贴到所在 OCR 行（inline image token）
  │    ├─ 图像块内 OCR 行剔除（图内标注不进正文）
  │    ├─ OCR 同一视觉行合并（上标/行内公式造成的行片段；多栏页不跨栏）
  │    ├─ 式号行与相邻公式图片配对 → FORMULA（式号并入裁切）
  │    ├─ 版面模型提示融合：标题层级 / 图注 / 表格/公式/图原子区 / 式号并入
  │    ├─ 行内小公式（落在一行正文内且过小的模型 FORMULA）不提升为原子块
  │    ├─ ReadingOrder：递归 XY-Cut（先竖切后横切）
  │    ├─ 表格行检测 → TABLE 原子块
  │    ├─ 块级公式行检测 → FORMULA 原子块
  │    ├─ 标题/图注/列表/段落/缩进/段距/对齐
  │    └─ OCR 段落展开成字符/词级 SourceToken
  ├─ 图注仅在同页绑定最近的图/表/公式对象（距离 + 水平对齐 + 块序邻近）
  ├─ 正文“图N/表N/Fig. N”引用只挂到最近的一个图表组（距离 ≤ 8 块）
  └─ union-find 组件 → KeepGroup（记录是否连续；避免跨页传递串联）
  │
  ▼
DocumentLayout（pages + blocks + groups）
  │
  ▼
ReflowBuilder
  ├─ Native page 文本 → NativeBlockContent(runs)
  ├─ Scanned 文本 → ScannedBlockContent(OcrToken crops)
  ├─ 图/表/公式 → CropBlockContent
  ├─ 跨页段落保守合并
  └─ groupId 成员 + 其间块 → 一个 keep-together ReflowItem（span ≤ 24）
  │
  ▼
ReflowDocument（items）
  │
  ▼
Jetpack Compose 阅读视图
  ├─ 原生文本：AnnotatedString（字号/粗斜体/等宽/相对字号/缩进）
  ├─ OCR 文本：按页渲染缓存裁 token → TokenFlowEngine 重新换行 → Canvas 拼接
  ├─ 图/表/公式：按显示宽度重新渲染原页区域并裁切
  └─ 调试视图：原页 + 所有框/顺序/组连线
```

## 3. 关键设计

### 3.1 为什么 XY-Cut 先竖切后横切

双栏页面即使两栏的段间距在同一高度“对齐”，全页水平投影会出现一条横向空白；如果先横切，就会把页面
切成“上半页（左右两栏交错）→ 下半页”，读序变乱。先找贯穿全页的竖直空白（栏间沟），就能保证
左栏整列读完再读右栏。通栏标题/跨栏图会覆盖栏沟，竖直切分失败，自然先横切成带，再在带内竖向切分。

阈值：

- 竖切最小栏沟 = `max(0.8 × 中位行高, 1.2% × 页宽)`
- 横切最小带距 = `max(1.0 × 中位行高, 0.6% × 页高)`
- 防噪声：页眉页脚先过滤；极小的块靠段落/标题规则而非 XY-Cut 处理

### 3.2 OCR 只做位置标定，不做文字重排

对扫描/转曲页：

- ML Kit 给出 `Text.Line.boundingBox` 与 `Text.Element`（词级）框；坐标除以分析渲染比例换成页面 pt。
- 分析比例：`min(3.2, 2400 / max(页宽pt, 页高pt))`，量化到 0.25，保证 OCR 输入与后续裁切使用同一比例。
- `PageAnalyzer.buildTokens()` 把词框变成 crop token：
  - 纯 CJK 多字词按等宽字格切分（每个汉字一个 token）；
  - 含空格的词按字符宽度权重近似拆开；
  - 相邻元素间隙 > 0.2 行高时插入合成空格 token；
  - 行内图片（小公式图）作为 `isImage` token 插入；
  - 每个 token 记录所在行 `lineTop/lineHeight/lineBottom`，用于基线对齐与缩放。
- `TokenFlowEngine` 只接收每个 token 的目标像素宽高（由原裁切宽高 × 目标字号/源行高得到），做贪心换行：
  - 支持首行缩进、悬挂缩进、居中/右对齐；
  - 禁则：闭标点不落行首、开标点不落行尾；`canBreakBefore=false` 的 token 不拆。

### 3.3 混合渲染边界

| 内容 | 渲染方式 | 理由 |
|---|---|---|
| 原生页正文/标题 | Compose 文本（矢量） | 清晰、可选字、搜索基础 |
| 扫描页文字 | 原页裁切 token | 不依赖 OCR 文本正确性，保留原字形与公式符号 |
| 公式（块级） | 原页裁切 | 避免字体/编码/上下标丢失 |
| 表格图片/大图 | 原页裁切 | 结构不拆 |
| 小行内公式图片 | 贴到 OCR 行成为 image token | 跟随文字换行 |

判断“原生页文本可用”：字符数 ≥ 20，或行数 ≥ 2 且字符数 ≥ 8。否则整页走 OCR。带隐藏 OCR 层的扫描
PDF 会被当作原生页处理（文字重排），这是有意行为；如果更希望保留扫描像素，可在 `ReaderSession` 中把
该类页面强制降级为 `SCANNED`。

### 3.4 图注/引用与 keep-together

- 图注正则见 `TextUtil.CAPTION`：`图5`、`图 5-1`、`Fig. 5`、`Figure 5`、`表1`、`Table 1` 等；数字后必须
  接空白/标点/括号或行尾，避免把“图1所示”误判为图注。
- 图注与图/表的绑定：**必须同页**（页坐标不能跨页比较），块序距离 ≤ 4，水平重叠或中心对齐，
  垂直距离 ≤ `max(6×正文字号, 100pt)`。
- 引用链接：在正文/列表块中搜索同类型同编号的 `图N/表N/Fig. N/Table N`（含 `-`、`.`、`–` 变体），
  只链接距图/表 ≤ 8 个块的引用；每个引用段落只并入距离最近的一个图表组。
- union-find 组件 → `KeepGroup`；`ReflowBuilder` 取组件最小..最大块号，跨度 ≤ 24 时把整个区间
  （包括中间块）合成一个 `ReflowItem`，保证图、图注、引用段不跨 item；跨度超过 24 时保留 groupId
  但不合并，避免整页被一个组拖住。
- 已知取舍：非常远的引用不会强行拉到图旁边，否则会破坏读序；它们仍保留 groupId 供后续实现
  “跳转/双链”式对应。

### 3.5 表格与公式（当前启发式）

- **表格（OCR）**：同一行有 ≥2 个非图片词块，且最大间隙 ≥ `max(2×字号, 10pt)`；连续 ≥3 行、行间紧密、
  字号一致；把所有词块左边界聚成列中心，要求 ≥2 列且至少 3 行跨 ≥2 列。命中后整组行 → 一个 TABLE
  裁切块。嵌入图像块（如样例第 5 页）不需要 OCR 表格检测。
- **块级公式**：文本较短、含强数学符号（`= ∑ ∫ √ ≤ ≥ α β …`），且（居中/短行 或 行尾带 `(2)` 编号）
  或数学符号占比足够高；连续公式行合并为一个 FORMULA 裁切块。孤立单行叶子用整页宽而非叶子宽做
  宽度比与居中判断。
- **公式图片 + 式号**：`（2）`、`(3)`、`00）`（OCR 误识）以及 `dca（3）` 这类与公式片段粘连的式号行，
  若与相邻图片对象同行且距离在 `max(4×行高, 24pt)` 内，就并入该图片并标为 FORMULA，整块裁切。
- **OCR 噪声**：同一视觉行的行片段（上标引用、被公式隔开的文字）先合并；单栏页允许更大的行内间隙，
  多栏页用页中线穿越统计避免跨栏误合并；CJK 字间空格与“F i g”式逐字母空格在归一化时去掉。
  扫描页标题检测不单靠行框高度（OCR 误差可达几十 %），而要求孤立/居中/编号等结构证据。
- 这两个检测器是纯函数、可单测，也是未来替换为端上神经网络版面模型的直接接口点。

### 3.5b 端上版面模型（PP-DocLayout-S）

- 模型：PP-DocLayout-S（PicoDet/GFL，23 类，ONNX 约 4.7 MB，Apache-2.0），随 APK 打进
  `assets/models/pp_doclayout_s.onnx`，由 ONNX Runtime Android 在本机推理。
- 输入：页面分析渲染图（与 OCR 使用同一个 analysisScale）按 480×480 拉伸、ImageNet 归一化；
  `scale_factor=[480/H,480/W]`。输出 `[M,6]` 为 class/score/x1/y1/x2/y2，坐标换算成页面 pt。
- 模型提示是**建议性**的（默认 score ≥ 0.30），几何规则仍然兜底；模型加载或推理异常时自动退化为纯几何分析。
- 融合规则（`PageAnalyzer`）：
  - `table/image/formula/chart`：先去掉与正文行内交叠的小 FORMULA（行内公式），再把重叠的原子区域聚成
    簇，簇类型优先级 `TABLE > FORMULA > FIGURE`；与已有 PDF 图片对象合并时**优先使用 PDF 图片自己的
    bbox**，避免模型框略大而把上方图注切进表格/图片；大尺寸的“公式”区域降级为 FIGURE。
  - `doc_title` (score ≥ 0.50) / `paragraph_title` (≥ 0.45)：直接指定标题及层级。
  - `figure_title/table_title/chart_title` (≥ 0.45)：直接标记为 CAPTION；这些行即使被子图框部分覆盖也
    不并入图块。
  - `formula_number` (≥ 0.40)：与最近的 FORMULA 对象合并，并把这些行从正文流中移除。
  - `header/footer/number`：不直接作为剔除依据（实测模型会把低质扫描的页首书名误判成 header），
    仍由 `DocumentAnalyzer` 的跨页重复/页码正则决定。
- 验证：桌面 JUnit（`layoutonnx/src/test/.../LayoutModelValidationTest.kt`）用桌面 ONNX Runtime 跑同一份
  `LayoutDetector` 代码，在 21 个渲染样例页上共得到 233 个检测，命中 2 个表格页、6 个公式页；无设备时
  用它生成 `build/validation/layout/*.tsv`，再喂给 `:core:validateSamples` 验证融合逻辑。

### 3.6 扫描件去纸底/透印（InkMatte）

- 只作用于 OCR token 裁切，不作用于整图/表格/公式块。
- 取裁切内亮度 ≥90 的像素直方图峰值为纸张底色 `bg`；若底色 <110（暗图）则不处理。
- 以最暗通道计算墨迹深度 `raw=(bg-min(r,g,b))/(bg-30)`，再用 smoothstep(0.28..0.83) 做 alpha：
  纸底/透印（浅灰）→ 0 alpha，抗锯齿边缘渐变，深色/彩色墨迹 → 1。
- 夜间模式：强制去底 + RGB 反色，让原扫描黑字在黑底上显示为浅色。图/表/公式保持原样（可接受的白底图）。
- 这是一个带主观调参的色彩模型；样例在真机上的效果需要用 debug 视图验收（阈值集中在 `InkMatte`）。

### 3.7 缓存与性能

- MuPDF 调用串行化在一个 `Mutex` 中；页面渲染结果按 `(pageIndex, scale/4)` 存入 64MB LRU。
- OCR token 裁切按 `(page, bbox, 去底/反色)` 存入 24MB LRU；段落级 `produceState` 加载一次，滚动时复用。
- 图片/表格裁切按显示宽度重新渲染（1.0–4.0 px/pt），上限约 2800px 长边，避免整页超高分辨率渲染。
- 分析逐页串行（保证顺序与进度可显示）；OCR 是主要耗时项。后续可把 OCR 改成 2–4 路并发，或对
  “无明显图形”的页面降低渲染分辨率。

## 4. 数据模型速查

- `PageContent`：页宽高（pt）、`PageKind`、`SourceLine` 列表、`SourceObject` 列表。
- `SourceLine`：文本、bbox、字号、`runs`（原生文本样式）、`elements`（OCR 词框/行内图片）。
- `LayoutBlock`：`BlockType`（HEADING/PARAGRAPH/CAPTION/LIST/FIGURE/TABLE/FORMULA/FOOTNOTE）、bbox、
  `tokens`（OCR）、`lines`、`text`、标题级别、缩进/悬挂（em）、段前距（em）、对齐、`groupId`、
  `lastLineFillRatio`（跨页合并用）。
- `ReflowBlock`：`NativeBlockContent` | `ScannedBlockContent` | `CropBlockContent`。
- `ReflowItem`：单个或 keep-together 的一组块。

## 5. 测试与验收建议

- 纯 JVM 单测覆盖算法层（`./gradlew :core:test`）。
- 在设备上优先验收：
  1. `带表格公式.pdf` 第 1 页标题/摘要/双栏、第 5 页表格图片、第 8 页公式 (2)-(5) 与图 6 的图注/引用组；
  2. `低质扫描件.pdf` 第 1–2 页去纸底效果、OCR 文本行与切图 token 的基线是否对齐；
  3. 调试图层里块的顺序号、颜色、虚线组是否与预期一致；
  4. 夜间模式下的 token 反色、图/表白底在深色背景下的观感。
- 下一阶段可补：设备端 golden 截图测试、`androidTest` 打开两个样例并导出 `PageLayout` JSON 做回归。
