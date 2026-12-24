# 发布指南

面向获授权的维护者。普通开发者可按[构建指南](BUILDING.md)自行构建，并按[测试指南](TESTING.md)运行离线模拟。构建、设备验证与未验证项的记录要求以[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)为准。

## 1. 工具与权限

在 Windows 上通过 PowerShell 7 使用本仓的 Gradle Wrapper、Git 和默认 SDK 下的 Build Tools 36.0.0。正式构建需要 JDK 21、SDK Platform 37，并让新工作树能通过环境变量找到 SDK。创建草稿或发布还需要已授权的 GitHub CLI（`gh`），支持 `release create --verify-tag`、`release view --json` 和 `api --paginate --slurp`。

| 操作 | 范围 |
| --- | --- |
| `Publish-Release.ps1 -Version $version`（默认或 `-WhatIf`） | 本地只读预演。未指定 `-Artifacts` 时允许尚未签名，显式指定时还会验包 |
| `-VerifyOnly` | 只读核验现有 APK 与清单，无需签名材料、发布权限或联网 |
| `Sign-Release.ps1` | 仅由维护者明确执行，读取仓库外已有签名材料，在本地生成新产物 |
| `-DraftOnly` | 远端 main 和附注标签均已确认后创建并核验草稿。带 `-ReleaseId` 时只恢复本轮草稿 |
| `-Publish -ReleaseId` | 复核同一份已验收的草稿，按准确数字 ID 发布并设为 Latest |

发布入口的模式互斥。它不构建、不签名、不创建 Git 标签，也不推送。请先独立审查受信脚本、辅助文件、外部命令及参数，逐阶段确认权限。仅获准推送代码时，勿执行正式签名、打标签、上传或发布。仅获准创建草稿时，远端标签也会公开，完成 §5 后停止。

## 2. 准备候选提交并预演

对照上一正式标签、远端 main、所有可见标签、草稿和预发行版，确认确有值得分发的变更。核对应用 ID、版本和 APK 元数据，选择未占用的稳定版号及递增的 versionCode。确认当前账号在 `Miafetta/tsuki-android` 有写入权限，检查分支、标签保护与可能触发的工作流。不切换账号绕过权限。

完成代码审查与验收后，将 `app/build.gradle.kts` 的版本和 `CHANGELOG.md` 的对应条目作为独立版本提交。工作树及暂存区应干净。以下各节在同一 PowerShell 会话中分步执行，从主工作树的 `main` 分支根目录开始。先只在本地预演。

```powershell
$ErrorActionPreference = 'Stop'
function Invoke-TsukiGit {
    git @args
    if ($LASTEXITCODE -ne 0) { throw 'Git command failed' }
}

$root = (Get-Location).Path
$source = Get-Content -LiteralPath .\app\build.gradle.kts -Raw
if ($source -cnotmatch '(?m)^\s*versionName\s*=\s*"([0-9]+\.[0-9]+\.[0-9]+)"\s*$') { throw 'Invalid version' }
$version = $Matches[1]
if ($source -cnotmatch '(?m)^\s*versionCode\s*=\s*([1-9][0-9]*)\s*$') { throw 'Invalid versionCode' }
$code = [int]$Matches[1]
$sha = Invoke-TsukiGit rev-parse HEAD
$tag = "v$version"
$candidate = @{ Version = $version; VersionCode = $code; BuildSha = $sha }
.\tools\Publish-Release.ps1 -Version $version -WhatIf
```

预演核对源码、仓库、推送 URL、分支与提交，不检查远端或 GitHub 登录状态。以下只读远端检查供已获准发版的维护者使用。查看全部结果，确认仓库、权限与版本，禁止输出令牌或公开敏感配置。

```powershell
$repo = 'Miafetta/tsuki-android'
gh auth status --hostname github.com *> $null
if ($LASTEXITCODE) { throw 'Check GitHub authentication' }
gh repo view $repo --json nameWithOwner,url,viewerPermission
if ($LASTEXITCODE) { throw 'Check repository access' }
gh api "repos/$repo/releases?per_page=100" --paginate --jq '.[] | [.tag_name, .id, .draft, .prerelease]'
if ($LASTEXITCODE) { throw 'Check visible releases' }
Invoke-TsukiGit ls-remote origin refs/heads/main 'refs/tags/*'
```

## 3. 隔离构建、正式签名与离线验包

使用完整提交 SHA 创建全新分离工作树。不要复制本机配置、签名材料或旧构建输出。签名依赖既有密钥、加密口令和授权的签名链。缺件即停，不初始化、不轮换、不重新生成 lineage。构建开始时间必须在候选提交之后、首次构建之前记录。

```powershell
$tree = Join-Path $root ("build/verification/src-" + [guid]::NewGuid().ToString('N').Substring(0,12))
Invoke-TsukiGit worktree add --detach $tree $sha
Push-Location $tree
try {
    $started = [DateTimeOffset]::UtcNow
    $tasks = @(':app:testDebugUnitTest', ':app:lintDebug', ':app:assembleDebug', ':app:assembleDebugAndroidTest',
        ':app:assembleRelease', ':app:lintRelease')
    .\gradlew.bat --no-build-cache @tasks
    if ($LASTEXITCODE) { throw 'Candidate build failed' }
} finally {
    Pop-Location
}
```

复核实际执行的检查与未验证项，再明确执行签名。脚本只处理该工作树刚生成的 `app/build/outputs/apk/release/app-release-unsigned.apk`。输出目录为该工作树的 `build/verification/v<版本>-<完整 SHA>/`，已有目录不会被覆盖。签名后只允许复制 APK。

```powershell
$signed = & (Join-Path $tree 'tools/Sign-Release.ps1') @candidate -BuildStartedUtc $started
$artifacts = $signed.Artifacts
$release = @{ Version = $version; Artifacts = $artifacts }
$expected = $candidate + @{
    ApplicationId = 'cafe.miafetta.tsuki'
    CertificateSha256 = '22e27016a1e62b2ea47d33b35f3c1010b546b9e3625b37ea259820b3fed5bdf3'
}
$filename = "Tsuki-$version-release.apk"
$manifest = Join-Path $artifacts 'verification.json'
$verified = .\tools\Verify-Release.ps1 @expected -Apk (Join-Path $artifacts $filename) -Manifest $manifest
$verified
.\tools\Publish-Release.ps1 @release -VerifyOnly
```

验包可独立运行。已有产物时，执行 §2 的本地准备步骤，手动将 `$artifacts` 设为可信产物目录，从上例 `$release` 一行开始。省略 `-Artifacts` 时发布入口只查主工作树同版本和 SHA 的默认目录。独立验包要求版本化 APK 与 `Tsuki.apk` 同目录且逐字节一致，清单可以另行指定。

`BuildSha` 是构建提交，`ApkSha256` 是 APK 文件摘要，`CertificateSha256` 是可信签名证书指纹。不能用待验 APK 自报的证书替代基准。核验包含 API 33 与 37 的唯一当前签名者、包名、版本、minSdk 33、targetSdk 37、非调试、对齐、文件名和大小。构建提交由受信构建过程及本地清单关联，无法只凭 APK 推断源码提交。

## 4. 准备正文和唯一一次推送

在 `$artifacts` 新建 UTF-8 的 `release-notes.md`。根据上一正式标签至候选提交的实际差异撰写中文正文与英文摘要。说明下载文件、系统要求、升级和迁移、用户可见变化、隐私影响、实测与未测范围、应用 ID、版本与 versionCode、基于本次标签的 CHANGELOG 链接。原样列出 §3 的完整构建 SHA 和两个小写摘要。保留非官方声明、签名兼容性与 MIT 及第三方素材边界。不得包含占位符、私人路径、真实账号或日志。仅两份 APK 是上传附件，其余材料保留在本机。

最终检查远端 main、待推送提交和差异。若远端已分叉或存在不明提交，停止。以下命令先只读取并更新本地远端跟踪信息。

```powershell
Invoke-TsukiGit fetch origin
Invoke-TsukiGit merge-base --is-ancestor origin/main HEAD
Invoke-TsukiGit log --oneline origin/main..HEAD
Invoke-TsukiGit diff --stat origin/main...HEAD
Invoke-TsukiGit diff --check origin/main...HEAD
Invoke-TsukiGit status --short
.\tools\Publish-Release.ps1 @release -VerifyOnly
```

审阅完毕并获准推送后，首次发版操作只执行一次以下命令。先确认本地和远端均无该标签。

```powershell
if ((Invoke-TsukiGit rev-parse HEAD) -cne $sha) { throw 'Candidate changed' }
if (Invoke-TsukiGit tag --list $tag) { throw 'Local tag exists' }
if (Invoke-TsukiGit ls-remote origin "refs/tags/$tag") { throw 'Remote tag exists' }
Invoke-TsukiGit tag -a $tag -m "Tsuki $version" $sha
if ((Invoke-TsukiGit rev-parse "$tag^{commit}") -cne $sha) { throw 'Incorrect tag target' }
Invoke-TsukiGit push --atomic --no-follow-tags origin HEAD:refs/heads/main "refs/tags/$($tag):refs/tags/$tag"
Invoke-TsukiGit ls-remote origin refs/heads/main "refs/tags/$tag" "refs/tags/$tag^{}"
```

远端 main 和以 `^{}` 结尾的解引用结果都必须等于 `$sha`。标签对象自身应匹配本地附注标签对象。推送失败或结果未知时按 §7 处理，不能拆分推送或强推。

## 5. 创建并核验草稿

```powershell
$draft = .\tools\Publish-Release.ps1 @release -DraftOnly
$draft
$id = $draft.ReleaseId
```

脚本用 `gh release create` 指定仓库、现有标签、`--verify-tag`、`--draft`、标题 `Tsuki <版本>`、正文文件及两个精确文件名。核查账号、远端 main 和标签、草稿 ID、标题、正文、预发行状态及附件集合、上传状态、大小和摘要。GitHub 缺少摘要时，从认证的资产 API 下载到新临时目录复算。REST 数字 ID 用于恢复，GraphQL 节点 ID 用于交叉核对。

请打开返回的草稿地址审阅内容、附件和验收记录。仅创建草稿时到此结束。

## 6. 发布与公开回验

确认授权、验收结论与草稿未变后再执行。脚本按数字 ID 更新同一份草稿并设置 Latest，复查正式版状态、公开地址、附件及最新版本。

```powershell
$published = .\tools\Publish-Release.ps1 @release -Publish -ReleaseId $id
$published
```

通过公开下载地址重新下载，不使用草稿资产缓存。以下示例还会单独检查 Latest 的固定文件名，均与签名时保留的原始清单核对。

```powershell
$download = Join-Path $artifacts ("public-" + [guid]::NewGuid().ToString('N'))
$null = New-Item -ItemType Directory -Path $download
$base = "https://github.com/$repo/releases"
$headers = @{ 'Cache-Control' = 'no-cache' }
foreach ($name in $filename,'Tsuki.apk') {
    $url = "$base/download/$tag/$name"
    if ($published.DownloadUrls -cnotcontains $url) { throw 'Unexpected download URL' }
    Invoke-WebRequest -Uri $url -Headers $headers -OutFile (Join-Path $download $name)
}
$publicApk = Join-Path $download $filename
.\tools\Verify-Release.ps1 @expected -Apk $publicApk -Manifest $manifest
$latest = (New-Item -ItemType Directory -Path (Join-Path $download 'latest')).FullName
Copy-Item -LiteralPath $publicApk -Destination $latest
$fixed = @($base,'latest','download','Tsuki.apk') -join '/'
Invoke-WebRequest -Uri $fixed -Headers $headers -OutFile (Join-Path $latest 'Tsuki.apk')
.\tools\Verify-Release.ps1 @expected -Apk (Join-Path $latest $filename) -Manifest $manifest
```

## 7. 失败恢复

- 签名或本地验包失败时，不推送。核对工具、输入与构建时间。若签名已创建输出目录，保留现场并在新的干净工作树重新构建。源码或依赖有变动时重新确认候选提交，禁止复用旧包。
- 原子推送失败或网络结果未知时，先用 §4 的 `ls-remote` 读回 main、标签对象与解引用结果。两者已推送成功时直接从草稿阶段继续，不重复推送。远端状态异常或不支持原子推送时停止，不删除、替换标签。
- `draft-request.json` 记录本轮请求，`draft-verified.json` 记录通过复核的草稿。保留两个文件与原产物，不手改。创建中断后先查远端。若确认没有创建且没有已验收收据，可重试原 `-DraftOnly` 命令。若已有草稿，先核实其数字 ID 和归属，再恢复本轮请求。

```powershell
$id = Read-Host '已核实的本轮草稿数字 ID'
.\tools\Publish-Release.ps1 @release -DraftOnly -ReleaseId $id
```

- 恢复会复核已有附件，仅在本轮尚未验收且其余内容一致时补传缺失文件。陌生草稿、多余或冲突附件、正文或构建变化均须停止。验收通过后按权限决定是否执行 §6。
- 发布中断先按 ID 查明实际状态。仍为同一草稿且复核无误时，才可重试 `-Publish`。若已公开，勿再次发布。公开复核失败应报告“已公开，验证异常”，注明失败项，保留现场。不要覆盖公开附件、删除发行版或改用新版本掩盖问题。
