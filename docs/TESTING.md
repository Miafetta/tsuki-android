# 测试指南

本文说明 Tsuki 的单元测试、Lint 检查以及设备测试脚本的运行方式、参数、场景目录与副作用。各改动范围必须满足的强制验收档位与“未验证”记录规则以[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)为权威来源，本文不重复维护。

## 1. 本地单元测试与 Lint

Windows（PowerShell 7）：

```powershell
# 运行 JVM 单元测试与 Debug Lint
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug

# 发布前另行运行 Release Lint（连同 :app:assembleRelease）
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

macOS / Linux：

```bash
# 运行 JVM 单元测试与 Debug Lint
./gradlew :app:testDebugUnitTest :app:lintDebug

# 发布前另行运行 Release Lint（连同 :app:assembleRelease）
./gradlew :app:assembleRelease :app:lintRelease
```

JVM 单元测试位于 `app/src/test/`，覆盖：

- 森空岛接口解析与业务协议（脱敏样本位于 `app/src/test/resources/skland/`）
- 账号安全规则、凭据校验、缓存读写与迁移兼容
- 小部件布局、XML 契约与稳定资源 ID 核对（`ProbeManifestTest`）
- 后台提醒能力登记、观测读取、判定去重、调度计算、持久化格式与通知文案
- 界面组件、动效参数与玻璃材质计算

## 2. 设备测试脚本（`tools/Run-DeviceTests.ps1`）

设备场景统一由 `tools/Run-DeviceTests.ps1` 驱动，使用自定义 Instrumentation（`cafe.miafetta.tsuki.test/cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation`）。仅检查脚本逻辑时可在 Windows 上用 PowerShell 7 运行以下离线模拟。模拟在临时目录中使用假命令，不启动设备、不签名、不访问 GitHub。

```powershell
pwsh -NoProfile -NonInteractive -File .\tools\Test-DeviceTests.ps1
pwsh -NoProfile -NonInteractive -File .\tools\Test-ReleaseChecks.ps1
pwsh -NoProfile -NonInteractive -File .\tools\Test-PublishRelease.ps1
```

### 运行前提与保护边界

- 使用已授权、解锁亮屏的专用设备或模拟器。安装、启动应用、界面操作、截图与日志均有副作用。默认安装会覆盖签名相容的包，`-SkipInstall` 沿用现有包与数据，**不提供数据隔离**。请勿在日常使用的设备上运行。
- Debug 界面测试（含生命周期）在 Activity 首次组合前注入内存状态。普通场景不请求真实账号或概览数据，不保存账号、提醒或小部件绑定，也不因测试启动而清除真实的放置暂存。已有后台任务、系统桌面和进程启动后的网页清理仍可能作用于设备原有数据。三个编辑器场景会读取已放置实例，只有两个显式保存场景允许对目标实例写入配置。
- 测试结束时尝试恢复并核对主题、模糊、全局和各游戏角色偏好，包括原先不存在的键。自动旋转和锁定角度只读核对，不冻结屏幕。主动杀进程、外部中断或超时可能绕过收尾，请人工核对。网页清理和缓存更新无法靠恢复偏好撤销。
- 日志、截图和录屏可能包含设备、角色和页面信息。仅保留在本机，分享前脱敏。

### 常用命令

在仓库根目录的 PowerShell 7 运行。除预演外，以下示例假定已按 §3 装好匹配的 Debug 包和测试包。

```powershell
.\tools\Run-DeviceTests.ps1 -WhatIf -SkipInstall -Scenarios appUi,reminders
$serial = Read-Host '专用测试设备序列号'
.\tools\Run-DeviceTests.ps1 -Serial $serial -SkipInstall -Scenarios appUi,reminders -PullArtifacts
.\tools\Run-DeviceTests.ps1 -Serial $serial -SkipInstall -Scenarios web-login,web-login-kill,web-login-after-kill
```

### 脚本参数说明

| 参数 | 说明 |
| --- | --- |
| `-Serial` | 目标 adb 序列号。省略时设备列表必须恰有一项。所选设备须为 `device`，并通过 `get-state` 复核 |
| `-Scenarios` | 场景名数组，也接受表中精确的 `键=值` 写法。区分大小写，拒绝空项、任意参数和重复场景（含别名）。默认只运行 §4 的 14 项 |
| `-OutputDirectory` | 新目录或空目录，默认 `build/verification/device-<yyyyMMdd-HHmmss-fff>`。场景日志按场景名保存，步骤结果见 `summary.md` |
| `-SkipInstall` | 跳过前置 Gradle、重签和安装。仍选择并检查设备，也仍会尝试显式要求的正式包恢复 |
| `-RestoreRelease` | 指定已独立核验、可覆盖安装的正式 APK。执行前用 Build Tools 36.0.0 的 `aapt` 检查完整包名、版本及非 Debuggable。见 §6 |
| `-PullArtifacts` | 先在设备上创建时间标记，拉取应用外部文件目录中更新且路径合规的 `.png`、`.txt`、`.mp4` 到 `device-files/`。检查列举、逐文件拉取和标记清理结果，拒绝重复或覆盖，记录 `pull.log` |
| `-TimeoutMinutes` | 每个场景 1 至 1440 分钟，默认 30。超时终止本地 adb 调用，不保证设备端任务已经结束 |
| `-WhatIf` | 校验输入和次序，打印计划。不启动外部工具、不连接设备、不创建目录，也不验证 APK 是否存在或可安装 |

## 3. 平台、签名要求与手动运行

### 维护者环境（Windows、PowerShell 7 与维护者签名链）

不传 `-SkipInstall` 时，脚本调用 `gradlew.bat` 构建 Debug 与测试包，再用 `tools/Sign-Debug.ps1` 和已有维护者签名链重签，逐个执行 `adb install -r`。此路径仅供获授权的维护者在专用环境使用。脚本优先查找默认 SDK 的 `platform-tools/adb.exe`，其次查找 `PATH` 中的 `adb`。

### 其他开发者（自行安装 + `-SkipInstall`）

普通开发者在没有维护者正式版的专用设备上使用自己的 Debug 签名。示例使用 Windows PowerShell 7，手动安装时 `adb` 须在 `PATH` 中。签名不兼容时请换用测试设备，勿卸载原应用。

```powershell
$serial = Read-Host '专用测试设备序列号'
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
if ($LASTEXITCODE) { throw 'Build failed' }
adb -s $serial install -r -t app\build\outputs\apk\debug\app-debug.apk
if ($LASTEXITCODE) { throw 'Debug install failed' }
adb -s $serial install -r -t app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
if ($LASTEXITCODE) { throw 'Test install failed' }
.\tools\Run-DeviceTests.ps1 -Serial $serial -SkipInstall -Scenarios render,appUi
```

macOS / Linux 可使用 `./gradlew` 构建。下表中的 `键=值` 对应 `adb shell am instrument -w -r` 的 `-e 键 值`。直接调用 Instrumentation 只适合定位单项问题，不具备脚本的结果判断、配对和恢复检查。

## 4. 默认测试场景

| 场景名 | Instrumentation 参数 | 验证内容与前提 |
| --- | --- | --- |
| `render` | 无 | 原生 RemoteViews 渲染与头像裁剪 |
| `appUi` | `appUi=true` | 生产页面综合套件，覆盖深浅色、模糊回退、大字体、长名称、空状态和菜单 |
| `lifecycle` | `lifecycle=true` | 窗口生命周期、重建与未保存的配色选择 |
| `read-lifecycle` | `redesignV4=read-lifecycle` | 缓存错误去重、成功或切换角色后重置、提示消息跨重建交付 |
| `session-restore` | `redesignV4=session-restore` | 会话与配置面板状态恢复 |
| `widget-editor` | `redesignV4=widget-editor` | 至少一个已放置实例，可未配置。重建后编辑器仍打开，关闭不额外启动主界面，绑定不变。无实例时 `SKIP` |
| `widget-navigation` | `redesignV4=widget-navigation` | 已配置、未配置与加载态点击路由，区分配置和编辑入口 |
| `top-refresh` | `redesignV4=top-refresh` | 顶栏刷新回顶部、下拉指示与重复点击保护 |
| `errors` | `redesignV4=errors` | 刷新失败、切页、关闭面板与 Toast 计数。`errors-before`（`redesignV4=errors-before`）为同一场景别名 |
| `menu` | `redesignV4=menu` | 深浅色下菜单触摸展开、返回关闭与中断 |
| `dock` | `redesignV4=dock` | 底栏切换、拖动取消、尺寸、滚动保持与字体缩放 |
| `widget-tabs` | `redesignV4=widget-tabs` | 部件页切换条、拖动、预览轮播及配色联动 |
| `page-swipe` | `redesignV4=page-swipe` | 主标签页横向滑动与底栏同步 |
| `reminders` | `redesignV4=reminders` | 内存样本核对账号、后台运行入口、关闭和启用规则时的阈值控件及逐级返回。拒绝提醒写入，不请求通知权限或发通知 |

## 5. 需要单独指定的场景与副作用说明

| 场景名 | Instrumentation 参数 | 验证内容与前提 |
| --- | --- | --- |
| `web-login` | `redesignV4=web-login` | 虚构账号的更新页、粘贴、深浅色、网页内返回、重建保留会话、加载失败与重试、正常退出、立即重进、合成 Cred 只回填不保存，且无昵称查询 |
| `web-login-kill` | `redesignV4=web-login-kill` | 写入并复核测试 Cookie、同源本地存储和本轮凭证，发出就绪标记后终止自身进程 |
| `web-login-after-kill` | `redesignV4=web-login-after-kill` | 只能紧随上一项，脚本另传 `webLoginProof`。启动主界面前核对凭证和残留，启动后复查清理 |
| `widget-editor-save` | `redesignV4=widget-editor-save` | 原样保存已有配置，核对返回值、关闭和返回取消不更改配置 |
| `widget-editor-change` | `redesignV4=widget-editor-change` | 分别保存并还原可用的配色、角色变更。终末地跳过配色，同游戏只有一个角色时跳过换角 |

**网页登录**使用禁网 WebView、`about:blank` 与官网起始源下的内联文档，不连接官网或登录真实账号。测试也会请求清理应用原有的网页数据。`web-login` 临时更换主题和剪贴板，仅当剪贴板仍为测试项时才尝试还原，外部更改会保留并报错。中断恢复用独立只读文档核对来源、测试 Cookie、指定本地存储键和清理标记，不能证明所有网站数据、缓存、历史和表单均已删除。

**编辑器保存**针对首个已配置且属于常规游戏的实例。无实例、全未配置或仅有诊断绑定时 `SKIP`。菜单不可读、原角色失效、无法唯一选择替代角色等均为失败。保存可能触发真实刷新、缓存和桌面重绘，配色不改变 Provider 材质。正常和异常退出都会尝试核对并在必要时恢复绑定。若需兜底恢复、恢复失败或无法核对，检查实际桌面和日志。`widget-editor-change` 只要一个分支通过就可能整体 `PASS`，两个都不适用才整体 `SKIP`，请分别记录两个分支。

## 6. 结果判定与真机验收

- 脚本优先判定超时、adb 非零退出、Instrumentation 标准错误、异常崩溃及失败输出。正常结果须有对应场景格式的明确 `PASS` 及 `INSTRUMENTATION_CODE: -1`。只有表中的三个编辑器场景可返回明确的 `result=SKIP:`。
- `web-login-kill` 只接受本轮 `tsukiWebLoginKillReady`、状态码 1 和预期的 `Process crashed.`、结束码 0 组合。先记 `PENDING`，只有紧邻的恢复场景确认杀前会话存在且清理通过后，两项才都记 `PASS`。任意崩溃本身不能作为通过证据。
- 首次失败后停止后续场景，未执行步骤记 `NOT RUN`。已开始的产物收集会尝试收尾。已通过恢复目标预检且设备选择成功时，即使中途失败，也会尝试用户指定的 `-RestoreRelease`。安装前重验 APK 摘要，再用 `adb install -r` 和 `dumpsys package` 核实包名、versionCode、versionName 与非调试标志。成功后写 `installed-release.txt`。这只恢复应用包，不还原应用数据、测试包或桌面状态。
- `summary.md` 中有 `FAIL` 或 `NOT RUN` 时退出码为 1。零退出码仍可能包含 `SKIP`。未覆盖分支、设备状态与真实宿主验收按[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)记录。
