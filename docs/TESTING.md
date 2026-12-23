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

设备测试通过自定义 Instrumentation（`cafe.miafetta.tsuki.test/cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation`）在真机上驱动生产页面与内存样本。

### 运行前提与保护边界

- **优先使用独立测试环境**。默认安装会尝试用签名相容的 Debug 包和测试包覆盖已有版本，原有应用数据仍可能被访问。`-SkipInstall` 只跳过前置构建、签名与安装，不能隔离数据，也不取消显式指定的 `-RestoreRelease`。
- **默认场景也可能写入本地状态**。它们不主动保存账号或编辑已有部件绑定。部分场景会先启动真实应用界面，再加载内存样本，可能触发正常联网、缓存更新和角色选择偏好写入。测试会尝试恢复临时改动的屏幕方向及部分偏好，但不能保证恢复所有状态，尤其是各游戏的角色选择。
- **保护测试产物**。日志、截图和录屏可能含设备序列号、角色信息和页面内容，分享前请脱敏。
- **保持设备解锁亮屏**：锁屏状态会导致 Instrumentation 阻塞直至超时。
- **按改动选择场景**：日常验证只运行与改动相关的场景即可。

### 常用命令

Windows（PowerShell 7）：

```powershell
# 预演模式：仅打印计划执行的命令，不触碰设备
.\tools\Run-DeviceTests.ps1 -WhatIf

# 跳过前置安装，使用设备上已有的 Debug 包和测试包运行默认场景
.\tools\Run-DeviceTests.ps1 -Serial <设备序列号> -SkipInstall

# 仅运行指定场景
.\tools\Run-DeviceTests.ps1 -Serial <设备序列号> -SkipInstall -Scenarios appUi,reminders

# 拉取本次运行产生的设备产物，并在结束后恢复已签名的正式包
.\tools\Run-DeviceTests.ps1 -Serial <设备序列号> -Scenarios render -PullArtifacts -RestoreRelease <正式包路径>
```

### 脚本参数说明

| 参数 | 说明 |
| --- | --- |
| `-Serial <string>` | 目标设备的 `adb` 序列号；连接多台设备时必须指定 |
| `-Scenarios <string[]>` | 要运行的场景名称列表，或自定义 `key=value` 形式的 Instrumentation 参数；省略时依次运行全部 14 个默认场景 |
| `-OutputDirectory <string>` | 日志与摘要输出目录，默认为 `build/verification/device-<yyyyMMdd-HHmm>`；每个场景输出 `<场景名>.log` 并生成 `summary.md` |
| `-SkipInstall` | 跳过前置 Gradle 构建、重签与安装。仍检查 `adb get-state`，也仍会执行显式指定的 `-RestoreRelease` |
| `-RestoreRelease <string>` | 场景结束后用 `adb install -r` 覆盖安装指定正式包，检查安装结果、包信息与非 `DEBUGGABLE` 状态。将 APK 摘要、读到的版本和标志写入 `installed-release.txt`，需自行比对预期版本 |
| `-PullArtifacts` | 将本次运行期间设备写入应用外部文件目录的新文件（截图、录屏与日志）拉取到输出目录的 `device-files/` |
| `-TimeoutMinutes <int>` | 单个场景的超时时间（分钟），默认 `30` |
| `-WhatIf` | 预演计划，不执行设备命令。仍会查找 `adb`、校验场景名称和参数格式，并检查指定的 `-RestoreRelease` 路径是否存在 |

## 3. 平台、签名要求与手动运行

### 维护者环境（Windows、PowerShell 7 与维护者签名链）

不传 `-SkipInstall` 时，`tools/Run-DeviceTests.ps1` 在 Windows（PowerShell 7）下运行。通过 `gradlew.bat` 构建 Debug 与 AndroidTest 包，调用 `tools/Sign-Debug.ps1` 使用仓库外的维护者签名链签名，并通过 `adb install -r` 覆盖安装。`adb` 优先查找默认 SDK 路径下的 `platform-tools/adb.exe`，不存在时回退到 `PATH` 中的 `adb`。

### 其他开发者（自行安装 + `-SkipInstall`）

仓库不包含维护者签名链。请在未安装维护者正式版的设备或模拟器上，先自行构建并安装普通 Debug 包与测试包，再使用 `-SkipInstall` 运行脚本：

Windows（PowerShell 7）：

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
adb install -r app\build\outputs\apk\debug\app-debug.apk
adb install -r app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
.\tools\Run-DeviceTests.ps1 -SkipInstall
```

> 说明：`tools/Run-DeviceTests.ps1` 内部使用 `adb install -r` 安装包。手动安装本地构建的 Debug 或测试包时，如设备提示 `INSTALL_FAILED_TEST_ONLY` 等限制，可改用 `adb install -r -t`。

macOS / Linux：

构建并安装 Debug 与测试包后，可直接通过 `adb shell am instrument -w -r` 调用（完整场景与参数映射以 `tools/Run-DeviceTests.ps1` 中的 `$catalog` 为准）：

```bash
# 运行 render（默认无额外 -e 参数）
adb shell am instrument -w -r cafe.miafetta.tsuki.test/cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation

# 运行 appUi
adb shell am instrument -w -r -e appUi true cafe.miafetta.tsuki.test/cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation

# 运行基于 redesignV4 分发的场景（例如 reminders）
adb shell am instrument -w -r -e redesignV4 reminders cafe.miafetta.tsuki.test/cafe.miafetta.tsuki.widget.WidgetRenderInstrumentation
```

## 4. 默认测试场景

不传 `-Scenarios` 时，`tools/Run-DeviceTests.ps1` 依次运行以下 14 个默认场景：

| 场景名 | 验证内容 |
| --- | --- |
| `render` | 原生 RemoteViews 小部件渲染与头像裁剪用例 |
| `appUi` | 应用主界面综合套件（概览、部件、我的、深浅色、模糊回退、大字体、长名称、空状态等） |
| `lifecycle` | 窗口生命周期验证 |
| `read-lifecycle` | 缓存错误去重、成功／切换重置及一次性提示消息跨重建交付 |
| `session-restore` | 会话与配置面板状态跨重建恢复 |
| `widget-editor` | 需要至少一个已放置的 Tsuki 小部件，无须已配置。没有实例时记为 `SKIP`。检查重建后编辑器保持打开、关闭时不重复创建 `MainActivity`，不保存配置 |
| `widget-navigation` | 已配置／未配置／加载态小部件点击跳转概览或配置页，以及编辑入口隔离 |
| `top-refresh` | 顶栏刷新回到顶部、显示下拉指示及忽略重复点击 |
| `errors` | 刷新失败提示、切页、关闭面板与 Toast 事件计数 |
| `menu` | 浅色与深色模式下下拉菜单的真实触摸展开、返回关闭与中断操作 |
| `dock` | 底栏真实触摸切换、拖动取消、尺寸与滚动保持（覆盖深浅色、模糊开关与字体缩放） |
| `widget-tabs` | 部件页“已添加／全部小部件”切换条的真实触摸、拖动与不触发翻页约束 |
| `page-swipe` | 主标签页横向滑动与底栏状态同步 |
| `reminders` | 使用内存样本打开“我的 → 通知提醒”，核对账号行和末尾的“后台运行”入口。检查规则关闭时没有滑块，启用样本规则后检查下拉值和阈值滑块，再逐级返回。拒绝提醒写入，不保存规则、不改总开关、不申请权限、不发通知 |

## 5. 需要单独指定的场景与副作用说明

以下 5 个场景不在默认列表中，必须通过 `-Scenarios` 显式指定（规则见[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)）：

### 网页登录场景

| 场景名 | 行为与副作用 |
| --- | --- |
| `web-login` | 联网打开森空岛官方首页，不登录。**会请求清理 Tsuki 的网页数据**，并临时更换剪贴板内容和主题，在 `finally` 中尝试恢复两者。会检查重建后会话保留及正常离开后测试 Cookie、标记和测试存储值的状态 |
| `web-login-kill` | 联网打开官方首页，在登录页写入测试数据后主动终止应用进程，不锁定或恢复屏幕旋转。**需紧接着运行 `web-login-after-kill`**，仅进程终止符合预期不能证明清理完成 |
| `web-login-after-kill` | 下次启动后最多等待 5 秒，检查测试 Cookie 和清理标记文件均不存在。此场景不检查 WebStorage、WebView 缓存、历史或表单数据，不能证明所有网页数据都已删除 |

### 已放置小部件保存与编辑场景

| 场景名 | 行为与副作用 |
| --- | --- |
| `widget-editor-save` | 需要至少一个已配置的桌面实例，缺少时记为 `SKIP`。会原样重新保存现有配置，并验证关闭或返回取消时配置不变 |
| `widget-editor-change` | 取首个已配置的实例，缺少时记为 `SKIP`。**会保存配色变更并尝试换角**。只改配色配置不会替换已放置实例的 Provider 材质。若选中终末地实例（如仅放置了终末地部件），没有配色行，场景可能失败。没有第二个可选角色时跳过换角分支，整场仍可 `PASS`。换角会触发数据刷新。测试逐项改回并核对，异常时在 `finally` 中尝试还原，结束后请复查实际配置 |

## 6. 结果判定与真机验收

脚本依次检查以下条件，先命中的条件决定场景结果。

1. 超时记为 `FAIL`。
2. `widget-editor*` 场景的详情提示需要已有实例或已配置实例时，记为 `SKIP`。这表示前提不满足，不能计为通过。
3. `web-login-kill` 输出包含 `Process crashed` 且 `INSTRUMENTATION_RESULT` 无 `failure` 键时，记为 `PASS`。
4. 常规通过条件为 `INSTRUMENTATION_CODE` 等于 `-1`、结果无 `failure` 键，且结果含 `result` 键或 `stream` 以 `PASS` 开头。其余情况记为 `FAIL`。

摘要中有任一 `FAIL` 时脚本以状态码 1 退出。仅凭零退出码无法排除 `SKIP`。请结合场景日志记录未覆盖的分支。网页登录的正常清理与异常恢复范围见[使用指南](USAGE.md#1-添加与管理账号)。

编译与 JVM 单元测试不能替代真实桌面宿主、原生模糊观感、GPU 开销及手势体验验证。所有未实际执行的测试或检查，须按[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)与[贡献指南](../CONTRIBUTING.md)明确记为“未验证”。
