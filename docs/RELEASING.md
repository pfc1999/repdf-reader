# Repdf GitHub 发布手册（归档版）

> 归档日期：**2026-12-24**
> 当前正式版本：**0.2.1**（`versionName = 0.2.1`，`versionCode = 4`）
> 发布标签：**`v0.2.1`**（annotated tag）
> 当前发布页面：<https://github.com/pfc1999/repdf-reader/releases/tag/v0.2.1>
> 上一次发布：`v0.2.0`（提交 `920aaa5`）<https://github.com/pfc1999/repdf-reader/releases/tag/v0.2.0>
>
> 本手册记录已经跑通的发布流程、仓库设置和首次发布的故障处理。更新手册只是普通文档提交，
> **不会触发 Release**；不要为文档修改创建或移动版本标签。手册中的命令是以后发布时的操作步骤，
> 不代表执行本手册更新时已经执行。

## 1. 发布模型

仓库使用两条独立工作流：

| 触发 | 工作流 | 结果 |
|---|---|---|
| 推送到 `main`、创建 PR、手动运行 CI | `.github/workflows/ci.yml` | JVM 测试、debug 构建、临时 Actions artifact |
| 推送 `v*` 标签 | `.github/workflows/release.yml` | 构建 release、正式签名、验证、创建 GitHub Release |

关键规则：

- **普通提交或 `git push origin main` 不会发布 Release**，只会触发 CI。
- **只有推送 `v*` 标签才会触发正式发布**。例如 `v0.2.1` 触发 `0.2.1` 的 Release。
- 标签必须与每个分包 APK 的 `versionName` 一致：工作流要求标签 `v<versionName>` 对应
  `dist/repdf-<versionName>-arm64-v8a.apk`、`repdf-<versionName>-armeabi-v7a.apk` 和
  `repdf-<versionName>-x86_64.apk`。不一致会在构建/签名后的校验中失败。
- 已经公开发布的标签不要删除、移动或强制重推；升级问题用新版本号发布。
- 不要执行无边界的 `git push --tags`，它可能发布所有本地旧标签。
- 发布产物不提交进 Git。`dist/`、`build/`、`*.apk`、`*.aab`、`*.p12`、`*.jks` 等已在 `.gitignore`。

## 2. 角色与敏感信息

| 对象 | 位置 | 要求 |
|---|---|---|
| release keystore | 本机 `D:\keys\repdf\repdf-release.p12` + 离线备份 | 私钥，不入库、不发到聊天或 Release 附件 |
| keystore / key 密码 | 密码管理器 | 不入库、不写进脚本/命令历史 |
| GitHub Secrets | 仓库或 `release` Environment | 仅 Actions 运行时解密使用 |
| `GITHUB_TOKEN` | GitHub 自动生成 | Release 工作流需要 `contents: write` 创建 Release |
| 维护者 | GitHub 仓库管理员 | 管理 Secrets、Environment 审批与已发布标签 |

正式签名身份必须永久保留：后续 APK 更新要使用同一把密钥。丢失私钥会导致已安装用户无法直接升级；
不要用 `~/.android/debug.keystore` 替代生产密钥。

## 3. 首次已经完成的仓库配置

仓库：`pfc1999/repdf-reader`，本地 remote 名为 `origin`。以下是已经用于成功发布的配置，不需要每次重做。

### 3.1 GitHub Actions Secrets

位置：**Settings → Secrets and variables → Actions**（仓库级或名为 `release` 的 Environment）。

| Secret | 必需 | 含义 |
|---|---|---|
| `RELEASE_KEYSTORE_BASE64` | 是 | 正式 PKCS12 文件的单行 Base64 |
| `RELEASE_STORE_PASSWORD` | 是 | keystore 密码 |
| `RELEASE_KEY_PASSWORD` | 否 | key 密码；未设置时沿用 store 密码 |
| `RELEASE_KEY_ALIAS` | 否 | 默认 `repdf-release` |

仅在本机生成需要粘贴到 GitHub Secrets 的值，不要把输出写入仓库或聊天：

```powershell
[Convert]::ToBase64String(
  [IO.File]::ReadAllBytes('D:\keys\repdf\repdf-release.p12')
)
```

`release.yml` 在 `ubuntu-latest` 的临时目录解码，`finally` 中删除，并把密码只通过子进程环境变量传给
`apksigner`。如果 Secrets 缺失，工作流会在签名前明确失败，不会发布 unsigned/debug APK。

### 3.2 Actions 最小权限

位置：**Settings → Actions → General**。

- **Actions permissions**：`Allow pfc1999, and select non-pfc1999, actions...`，不要 Allow all。
  允许列表覆盖：`actions/checkout@*`、`actions/setup-java@*`、`actions/upload-artifact@*`、
  `android-actions/setup-android@*`。
- **Require actions pinned to full commit SHA**：开启。工作流已经用完整 SHA 固定：
  - `actions/checkout@11d5960a326750d5838078e36cf38b85af677262`（v4）
  - `actions/setup-java@cf277c60eb25467037889841efdb72551f06f6c3`（v4）
  - `actions/upload-artifact@ea165f8d65b6e75b540449e92b4886f43607fa02`（v4）
  - `android-actions/setup-android@be39fa834029ff78f1a44aa3bb0819b8fc2bd8fd`（v4）
  升级 Action 时必须换成经过核对的新完整 SHA，不能只写可移动的 tag。
- **Retention**：90 天（默认）或 30 天均可；只影响日志和临时 debug artifact，不影响 Release 附件。
- **Fork pull request workflows**：非必要不自动运行外部 fork；接受外部 PR 时要求批准，不向 fork 暴露 Secrets。
- **Workflow permissions 默认值**：`Read repository contents and packages permissions`。
  `release.yml` 自己声明 `contents: write` 创建 Release，`ci.yml` 只需读权限；不要全局默认读写。
- **Allow GitHub Actions to create and approve pull requests**：关闭，当前工作流不创建/审批 PR。
- **Access**：`Not accessible`，项目不提供需要被其他仓库复用的自定义 Action。
- `release` Environment 可加 Required reviewers；若启用审批，推标签后会等待批准再继续，属于正常状态。

> 维护提醒：`actions/setup-java` v4 和 Node 20 在 2026-12-24 的运行日志中已出现弃用警告，但当前仍可成功运行。
> 升级这些 Action 需要按新 SHA 做一次完整发布演练，不能只根据警告直接修改。

## 4. 每次发布前：版本与内容

以 `0.2.0 → 0.2.1` 为例。

1. **递增 `versionCode`**：`app/build.gradle.kts` 从 `3` 改为 `4`；已发布的数字不复用。
2. **更新 `versionName`**：改为 `0.2.1`，后续标签必须是 `v0.2.1`。
3. **同步版本文本**（如涉及）：README、声明页相关清单标题、第三方清单/验证记录等。
4. **写发布说明**：新增 `docs/release-notes/v0.2.1.md`。标签用 `v` 前缀，文件名必须与标签一致；
   内容说明功能、安装、已知限制和许可。不存在对应说明时工作流会用 `--generate-notes` 自动生成。
5. **检查合规**：新增依赖/模型/二进制时先更新 `docs/THIRD_PARTY_LIBRARIES.md`、应用内声明和
   `app/src/main/assets/licenses/`。自有源码沿用顶层 AGPL-3.0；第三方组件不因项目许可而改变其许可证。
6. **确认不提交**：`.p12/.jks/.keystore`、`keystore.properties`、`.env`、token、`local.properties`、
   APK/AAB、日志、`build/`、`dist/`、`.toolchain/`。提交前检查 `git status` 和暂存差异。

## 5. 每次发布前：本地验证

在仓库根目录、同一个 PowerShell 会话中设置工具链（本机示例）：

```powershell
$env:JAVA_HOME = 'D:\APP\Android\jdk-17'
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$env:ANDROID_SDK_ROOT = $env:ANDROID_HOME

# 核心 + app JVM 回归
.\gradlew.bat :core:test :app:testDebugUnitTest --offline --no-daemon --console=plain

# 有模拟器/真机时跑完整 instrumentation（当前 12 项）
.\gradlew.bat :app:connectedDebugAndroidTest --offline --no-daemon --console=plain

# 只检查签名脚本路径和工具，不询问密码、不写 APK
.\tools\sign-release.ps1 -CheckOnly

# 本地按 ABI 构建后，默认签名 arm64 分包
.\gradlew.bat :app:assembleRelease --offline --no-daemon --console=plain
.\tools\sign-release.ps1
# 输出 dist\repdf-<version>-arm64-v8a.apk

# 其它 ABI 显式指定输入、输出；三个分包必须使用同一把生产密钥
.\tools\sign-release.ps1 -InputApk app\build\outputs\apk\release\app-armeabi-v7a-release-unsigned.apk -OutputApk dist\repdf-<version>-armeabi-v7a.apk -ExpectedVersion <version>
.\tools\sign-release.ps1 -InputApk app\build\outputs\apk\release\app-x86_64-release-unsigned.apk -OutputApk dist\repdf-<version>-x86_64.apk -ExpectedVersion <version>
```

发布 release 前至少保证 CI/JVM 回归通过；当前 0.2.0 基线结果为 core **58/58**、app JVM **4/4**、
API35 设备 **12/12**。签名脚本本地默认读取 `D:\keys\repdf\repdf-release.p12`，alias `repdf-release`；
如果 alias 不同用 `-KeyAlias`。本地签名脚本的 `-Build` 使用 `--offline`，需要本机缓存完整。

可选：不经过 GitHub 的本地签名（正式发布通常交给 Actions）。`-Build` 会先执行
`:app:assembleRelease`，默认仍只签名 arm64 分包；其余分包用上面的显式命令：

```powershell
.\tools\sign-release.ps1 -Build -ExpectedVersion <version>
# 输出 dist\repdf-<version>-arm64-v8a.apk
```

## 6. 提交、CI 与打标签

```powershell
# 1) 检查差异并提交；此时只是普通 main 提交，不会触发 Release
git diff --check
git add -A
git commit -m "chore: release version 0.2.1"

# 2) 先推 main，观察 CI
git push origin main
```

在 GitHub **Actions → CI** 等 `jvm-tests-and-debug-apk` 成功。CI 在 `ubuntu-latest` 运行，并会构建 debug APK。
**先让一次 CI 成功很重要**：Release 使用 `actions/setup-java` 的 Gradle cache，且 `sign-release.ps1 -Build`
以 `--offline` 构建。第一次成功 CI 会填充 Ubuntu 的依赖缓存；如果缓存过期/清空，先手动运行一次 CI（workflow_dispatch）
使缓存重建，再重跑 Release，不要直接改发布签名产物。

```powershell
# 3) 在已确认的提交创建 annotated tag（不是 lightweight tag）
git tag -a v0.2.1 -m "Repdf 0.2.1"

# 4) 推送标签才触发 Release；不要动已发布旧标签
git push origin v0.2.1
```

如果已有同名本地标签但尚未发布，先核对它指向的 commit；不要用覆盖已发布标签来“重试”。
尚未发布的失败标签在确认没有 Release 资产时可修正，但必须由维护者明确决定并通知协作者。

## 7. Release 工作流实际做什么

`.github/workflows/release.yml` 在 `push` 的 `v*` 标签、`ubuntu-latest`、`release` Environment 上运行：

1. Checkout 标签源码；JDK 17 Temurin；安装 Android Platform 35/Build-Tools 35.0.0。
2. 校验 Secrets 存在；把 `RELEASE_KEYSTORE_BASE64` 解码到 runner 临时目录。
3. 先执行 `./gradlew :app:assembleRelease --offline --no-daemon --console=plain`，然后对三个
   `app-<abi>-release-unsigned.apk` 分包循环调用
   `pwsh ./tools/sign-release.ps1 -InputApk ... -OutputApk ... -ExpectedVersion ... -KeystorePath ... -KeyAlias ...`。
4. `sign-release.ps1` 在 Linux 使用 `gradlew`、`zipalign`、`apksigner`、`aapt2`（Windows 上对应 `.bat/.exe`）：
   - `:app:assembleRelease --offline`；
   - `zipalign -f -p 4`；
   - 密码通过 apksigner 的 `env:` 参数传入，不在命令行出现；
   - `apksigner verify --verbose --print-certs`，拒绝 `CN=Android Debug`。
5. 验证三个 `dist/repdf-<versionName>-<abi>.apk` 分包各自的 `versionName` 与 `v<versionName>` 标签一致。
6. 生成包含三个分包 SHA-256 的 `dist/SHA256SUMS.txt`。
7. 用 `GITHUB_TOKEN` 执行 `gh release create/upload`：附件为三个 ABI 分包 APK、校验文件，GitHub 自动附加源码 zip/tar.gz；
   标签对应的 `docs/release-notes/v<versionName>.md` 作为 Release 正文。

只有全部检查和签名步骤成功，才会出现 Release；失败不会发布半成品。

## 8. 发布后验收

在 GitHub **Releases** 打开对应标签，确认有 6 项资产：三个 ABI 分包签名 APK、`SHA256SUMS.txt`、Source code (zip)、Source code (tar.gz)。
下载 APK 与校验文件后（示例文件名）：

```powershell
$apk = '.\repdf-0.2.1-arm64-v8a.apk'
$sums = '.\SHA256SUMS.txt'

# 核对 SHA-256；SHA256SUMS.txt 的格式是 "<64位小写hash>  <文件名>"
(Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
Get-Content -LiteralPath $sums

# 验证签名证书（本机 Build-Tools 35.0.0）
$tools = "$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0"
& "$tools\apksigner.bat" verify --verbose --print-certs $apk
& "$tools\aapt2.exe" dump badging $apk | Select-String '^package:'
```

确认 `Verifies`、v2/v3 为 true、signer 不是 `CN=Android Debug`、`versionName/versionCode` 与标签一致，并记录签名证书
SHA-256 供下一次升级核对。签名后不要再运行 zipalign 或修改 APK。

归档时 0.2.0 的发布记录：

- Release：<https://github.com/pfc1999/repdf-reader/releases/tag/v0.2.0>，附件 `repdf-0.2.0-release.apk`（约 158 MB）与 `SHA256SUMS.txt`。
- GitHub 显示的 APK asset SHA-256：`887b766c6018e550d357252c5827bdb399de5350a8d2121fb0daabf1b91731fd`。
- 发布提交/tag：`920aaa59d54040323987dc8aee5b9870b4d4f0db`，标签 `v0.2.0`。
- 成功工作流：CI #4、Release #4；Release 用时约 4 分 16 秒。

归档时 0.2.1 的发布记录：

- Release：<https://github.com/pfc1999/repdf-reader/releases/tag/v0.2.1>，附件 `repdf-0.2.1-release.apk`（约 158 MB）与 `SHA256SUMS.txt`。
- GitHub 显示的 APK asset SHA-256：`c78b06f7e2fd5a9befdff9218d78c6a2d31fce9ee1f60f547175b8b343b6728b`；
  已下载 `SHA256SUMS.txt` 并确认同一行哈希与 APK 文件名一致。
- 发布提交/tag：`634bd12f711cb6f2a2a804b5b2057011944efbe8`，annotated tag `v0.2.1`（tag object `357f6e5`）。
- 成功工作流：CI #5（run 51614224044）、Release #5（run 51616316183）；Release 用时 **2 分 22 秒**。

## 9. 故障处理与本次首次发布教训

| 现象 | 根因 | 处理 |
|---|---|---|
| Actions 红叉，CI/Release 在 `Set up Android SDK` 失败 | `android-actions/setup-android` v3 内部执行 `sdkmanager tools`，新版 Command-line Tools 16 已无该包 | 升级并固定 v4（`be39fa...`）；不要继续用 v3 |
| Windows runner 中 `sdkmanager: command not found` 退出 127 | Bash 不解析 `.bat` 命令/工具不在 Bash PATH | 改到已验证的 `ubuntu-latest`，Bash 安装 Android 包；签名脚本跨平台 |
| Windows runner Gradle 无法解析 `com.android.application:8.7.3` plugin | Windows runner 对镜像/官方仓库依赖解析失败（Linux CI 同时可解析） | Release 与 CI 统一 Linux runner；保留镜像+官方回退 |
| Release 无产物/日志提示缺 Secret | GitHub Environment 未配置相关 Secret | 在仓库/`release` Environment 配置第 3 节 Secrets；重跑 Release job |
| `Tag vX does not match signed artifact ...` | `versionName` 与标签不一致，或构建了旧缓存 APK | 修正 `app/build.gradle.kts` 版本并重新提交，使用正确的新标签 |
| `Gradle assembleRelease failed (exit 1)` 且 offline 找不到依赖 | Gradle 缓存为空/过期，或新依赖未在 main CI 预热 | 先在 `ubuntu-latest` 运行 CI 使其成功并保存缓存，再重跑 Release |
| `Resource not accessible by integration` | `GITHUB_TOKEN` 无创建 Release 权限 | 确认 repo Actions 默认/工作流 `contents: write` 与组织策略；不要把 PAT 写入仓库 |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE`（安装签名 APK） | 设备已装 debug/另一把密钥签名的同包名版本 | 测试设备卸载旧包后装；正式用户升级必须一直用同一生产密钥 |
| Release 有 tag 但无资产 | 工作流在签名/验证/发布前失败 | 看 Actions job 的具体失败步骤；无成功签名产物时不应当作正式版分发 |

排障顺序：**Actions 具体 Run/Job → 失败步骤日志 → 对照本手册**。`Node.js 20 deprecated`、`setup-java v4 deprecated`
是警告，不是当前失败根因；不要把警告当错误。

## 10. 后续维护清单

- [ ] 版本号 `versionCode` 已递增、`versionName` 与准备推送的 `v*` 标签一致。
- [ ] 发布说明文件名 `docs/release-notes/vX.Y.Z.md` 与标签一致（可选，不存在会生成自动说明）。
- [ ] JVM/设备回归通过，`git diff --check` 无错误，无密钥/构建产物暂存。
- [ ] 推 `main` 后 CI 成功（同时预热 Release 的 Gradle cache）。
- [ ] 在最终提交创建 annotated tag 并仅推该新标签。
- [ ] Release 成功，三个 ABI 分包 APK + `SHA256SUMS.txt` + 两个源码包共 6 个资产。
- [ ] 验签、certificate SHA-256、版本号、APK SHA-256 与 `SHA256SUMS.txt` 均核对并记录。
- [ ] Release 备注、安装说明、已知限制和许可声明正确。
- [ ] 发布标签永久保留；后续修复发新版本而不是移动已发布标签。

归档结束。本手册位于 `docs/RELEASING.md`，是仓库发布流程的唯一操作入口；README 指向此文件。
