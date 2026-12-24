# GitHub 发布手册

当前仓库版本为 **0.2.0**（`versionCode = 3`）。本机已经提交源码、CI、标签触发的 Release 工作流和签名脚本，
但尚未配置 Git remote，也没有向 GitHub 上传任何内容。正式签名密钥只保存在维护者本机，不应提交。

## 1. 公开前确认

- **项目许可证**：自有源码按 `LICENSE` 中的 GNU AGPL-3.0 发布，第三方归属见 `NOTICE`。这是与随包 MuPDF
  AGPL 路线一致的开源发布方式。如果项目要走 Artifex 商业授权或不想公开源码，请先由权利人确认并替换顶层
  `LICENSE`、`NOTICE` 和 README 的许可说明，再公开仓库。
- **第三方条款**：MuPDF、Google ML Kit、PP-DocLayout-S、ONNX Runtime、AndroidX 等仍受各自许可证/条款约束。
  完整工程清单在 `docs/THIRD_PARTY_LIBRARIES.md`；不要因为项目采用 AGPL 就声称第三方模型也改成了 AGPL。
- **不要提交**：`D:\keys\repdf\repdf-release.p12`、任何 `.jks/.keystore/.p12`、`local.properties`、密码、token、
  `.env`、APK/AAB、构建日志或 `.toolchain`。`.gitignore` 已补上常见密钥和产物模式；提交前仍请人工检查 `git status`。
- **隐私**：使用公开仓库时，历史提交中的提交者邮箱也会公开。当前本机 Git 身份是旧的本地占位配置；如果要关联
  GitHub 账户，可先设置你自己的姓名和 GitHub 邮箱，但已经提交的历史作者不会自动改变。不要为了改作者而随意重写
  已经发布的提交历史。
- **大小**：仓库内有约 18 MB 的 MuPDF AAR、约 4.7 MB 布局模型和样例 PDF；均小于 GitHub 普通单文件限制，不需要
  Git LFS。不要将约 166 MB 的构建 APK 提交进 Git，使用 Releases 资产。

## 2. 创建 GitHub 仓库并推送源码

用 GitHub 网页新建空仓库（不要初始化 README/.gitignore/LICENSE），然后在本机执行：

```powershell
cd <仓库目录>
git remote add origin https://github.com/<你的账号>/<仓库名>.git
git push -u origin main
```

如已安装 GitHub CLI，也可：

```powershell
gh auth login
gh repo create <仓库名> --public --source . --remote origin
git push -u origin main
```

**先不要推送 `v0.2.0` 标签**：标签会触发 Release 工作流，应先配置好第 3 节的 Secrets。

## 3. 配置 Actions 发布密钥

GitHub 仓库 → **Settings → Secrets and variables → Actions**。推荐创建名为 `release` 的 Environment 并限制
可部署分支/标签、要求维护者审批；`release.yml` 已声明 `environment: release`。在该 Environment（或仓库级）
添加以下 **Secrets**：

| Secret | 是否必需 | 内容 |
|---|---|---|
| `RELEASE_KEYSTORE_BASE64` | 必需 | 正式 `.p12` 的单行 Base64 内容 |
| `RELEASE_STORE_PASSWORD` | 必需 | PKCS12 keystore 密码 |
| `RELEASE_KEY_PASSWORD` | 可选 | key 密码；不设置时沿用 store 密码 |
| `RELEASE_KEY_ALIAS` | 可选 | 默认 `repdf-release` |

在本机把已确认的正式密钥编码为单行文本（不要把输出写进仓库或聊天）：

```powershell
[Convert]::ToBase64String(
  [IO.File]::ReadAllBytes('D:\keys\repdf\repdf-release.p12')
)
```

将输出粘贴到 `RELEASE_KEYSTORE_BASE64`。GitHub 会加密保存并在日志中遮蔽 Secret 值。
不要上传 `.p12` 到 Actions artifact、Release 附件或仓库。建议定期轮换 GitHub 登录凭据/动作权限；签名私钥一旦
用于正式发布就不能随意更换，否则已安装用户无法用同一包名覆盖升级。

还需确认 **Settings → Actions → General → Workflow permissions** 允许工作流使用 `GITHUB_TOKEN`
创建 Release（`release.yml` 本身声明 `contents: write`；若组织策略强制只读，需要调整仓库设置或改用有权限的
GitHub App token）。

### Actions 页面推荐设置（最小权限）

- **Actions permissions**：选 `Allow pfc1999, and select non-pfc1999, actions...`，不要选 Allow all。
  在允许列表加入 `actions/checkout@*`、`actions/setup-java@*`、`actions/upload-artifact@*`、
  `android-actions/setup-android@*`。仓库中不需要 `pfc1999` 自定义 Action。
- **Require actions to be pinned to a full-length commit SHA**：可以且推荐勾选。本仓库的 CI/Release 已将
  上述 Action 固定到完整 commit SHA（注释标出 v4/v3）；以后升级 Action 必须换成新的 SHA。
- **Retention**：保持默认 **90 天**或改为 30 天均可；这只影响 Actions 日志/debug artifact，不影响 GitHub Release 附件。
- **Fork pull request workflows**：只允许维护者提交时可不勾选；公开接受外部 PR 时，建议要求外部贡献者审批，
  不要给 fork 的普通 CI 授权 Secrets/写权限。发布标签工作流不会被 fork PR 触发。
- **Workflow permissions**：选 **Read repository contents and packages permissions**（默认最小权限）。
  `release.yml` 已在工作流级别声明 `contents: write` 以创建 Release；CI 仅需读权限，不需要把仓库默认权限改成全局读写。
- **Allow GitHub Actions to create and approve pull requests**：**取消勾选**，当前工作流不创建/审批 PR。
- **Access**：选 **Not accessible**。本项目没有需要被其他仓库复用的自定义 Action；源码公开本身不依赖此项。

## 4. 检查后推送标签

本地标签 `v0.2.0` 已由准备流程创建为 annotated tag。最终提交和标签确认后执行：

```powershell
git status
git show --stat v0.2.0
git push origin main
git push origin v0.2.0
```

推送标签后 `.github/workflows/release.yml` 会：

1. 在 `windows-latest` 检出该标签源码并安装 JDK 17、Android Platform 35/Build-Tools 35.0.0；
2. 将 `RELEASE_KEYSTORE_BASE64` 解码到 runner 临时目录，运行 `tools/sign-release.ps1 -Build`；
3. 离线/网络依赖按仓库现有镜像设置解析，构建并签名 `dist\repdf-0.2.0-release.apk`；
4. 验证签名并生成 `SHA256SUMS.txt`；
5. 使用 `GITHUB_TOKEN` 创建/更新 GitHub Release，附加签名 APK、校验文件和源码压缩包，读取
   `docs/release-notes/v0.2.0.md` 作为说明。

若没有配置 Secrets，工作流会明确失败，不会生成 unsigned 或 debug 签名冒充正式版。

## 5. 发布后验收

从 GitHub Releases 下载 APK 后，在本机核对：

```powershell
$tools = "$env:LOCALAPPDATA\Android\Sdk\build-tools\35.0.0"
& "$tools\apksigner.bat" verify --verbose --print-certs .\repdf-0.2.0-release.apk
Get-FileHash .\repdf-0.2.0-release.apk -Algorithm SHA256
Get-Content .\SHA256SUMS.txt
```

检查 `Verifies`、v2/v3、证书不是 `CN=Android Debug`，并核对下载文件哈希与 `SHA256SUMS.txt` 一致。
本机 `tools/sign-release.ps1` 仍可用于无 GitHub 环境的手动签名或离线复现；它与 Actions 使用同一套脚本。

## 6. 下次发布

1. 修改 `app/build.gradle.kts` 的 `versionCode`（递增）和 `versionName`，同步 README/第三方清单中的版本文本。
2. 重新运行回归和 release 构建，新增 `docs/release-notes/vX.Y.Z.md`。
3. 提交变更，创建 annotated tag：`git tag -a vX.Y.Z -m "Repdf X.Y.Z"`。
4. 推分支并推标签：`git push origin main`、`git push origin vX.Y.Z`。
5. 约 2–5 分钟后在 Actions/Releases 核验产物签名与哈希。

不要在旧标签上强制移动/重推同名版本；已下载旧 APK 的用户仍需同一签名密钥才能升级，问题修复应发新版本。
