# Tsuki

<p align="center">
  <img src="docs/assets/Tsuki.png" width="120" alt="Tsuki icon">
</p>

<p align="center">
  <a href="https://github.com/Miafetta/tsuki-android/releases/latest"><img src="https://img.shields.io/github/v/release/Miafetta/tsuki-android?label=Release" alt="Latest release"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License: MIT"></a>
  <a href="#系统要求"><img src="https://img.shields.io/badge/Android-13%2B-3DDC84?logo=android&logoColor=white" alt="Android 13+"></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin"></a>
</p>

<p align="center">
  <a href="docs/README.md">English</a> | 简体中文
</p>

Tsuki 是一款面向小米 HyperOS 的 Android 桌面小部件应用，通过森空岛在桌面和应用内查看《明日方舟》与《明日方舟：终末地》的实时游戏数据，账号与数据仅保存在本机。

> Tsuki 是非官方的第三方应用，与鹰角网络（Hypergryph）及森空岛没有任何关联。

## 功能

- **桌面小部件**：提供固定 4×2 尺寸的“明日方舟数据工具”（浅色、深色）与“明日方舟：终末地数据工具”（与官方一致固定为深色），每个小部件独立绑定角色并单独刷新。名称沿用官方名称，实际由 Tsuki 提供；已放置的《明日方舟》小部件可在编辑页修改配色配置，但需移除后重新添加才能切换桌面材质。
- **游戏数据概览**：分别查看《明日方舟》的实时与基建进度及恢复时间，以及《明日方舟：终末地》的理智、日常与周期进度，完整指标见[使用指南](docs/USAGE.md)。
- **多账号与多角色**：支持最多 10 个森空岛账号（网页登录或手动填写 Cred），可在概览顶部切换游戏并在概览与小部件中自由切换角色。
- **通知提醒**：默认关闭。开启后可按角色配置两款游戏的提醒规则，在后台定时检查并推送通知，点按通知直达对应角色概览。
- **HyperOS 风格界面**：基于 [Miuix](https://github.com/compose-miuix-ui/miuix) 构建，支持跟随系统、浅色与深色模式。开启模糊时，设备支持则优先使用 HyperOS 原生材质，否则回退到 miuix-blur 或不透明外观。
- **隐私保护**：没有自建服务器，不含广告、统计分析或追踪类第三方 SDK；已保存账号的凭据使用 Android Keystore 密钥加密，不参与云备份与换机迁移。

## 系统要求

- **最低版本**：Android 13（API 33）及以上。
- **已验证平台**：已在部分小米 HyperOS 4 设备上进行实机验证，原生模糊效果取决于设备能力和系统设置。
- **未验证平台**：其他满足最低系统要求的设备可尝试安装，界面效果与桌面小部件兼容性尚未验证。
- **账号要求**：一个可用的森空岛账号（已绑定《明日方舟》或《明日方舟：终末地》角色）。

## 安装

从 [Releases](https://github.com/Miafetta/tsuki-android/releases) 下载最新的 `Tsuki-<版本>-release.apk` 安装，发布页附有 APK 与签名证书的 SHA-256 校验值。

维护者签名的正式版可在签名相容且版本允许时覆盖安装，保留账号、提醒和桌面小部件。[自行构建](#构建)的版本若签名不同，请优先使用其他设备或模拟器测试。卸载正式版会清除本机账号、提醒和小部件配置。

## 使用

1. 在“我的”页点击右上角添加按钮，通过“在森空岛网页登录”自动填入 Cred，或手动粘贴 Cred 后验证并导入角色。
2. 在“概览”页顶部切换游戏，在角色卡片中切换角色，下拉或点击右上角按钮刷新数据。
3. 在“部件”页或系统桌面小部件列表中添加 4×2 桌面小部件；在小米桌面上从应用内添加需授予“桌面快捷方式”权限。
4. 点按小部件主体打开对应角色概览，点按未配置小部件进入配置，点按刷新按钮单独刷新；在“部件”页或桌面长按编辑可更改绑定角色与配置（《明日方舟》已放置小部件切换深浅桌面材质需移除后重新添加）。
5. 如需提醒，前往“我的 → 通知提醒”打开总开关并按角色配置规则。

详细说明（含手动获取 Cred、账号名称回退规则、小米桌面权限与通知提醒行为）见[使用指南](docs/USAGE.md)。

## 隐私

Tsuki 没有自己的服务器，不包含广告、统计分析或追踪类第三方 SDK，也不收集设备标识符。

- **本地存储与凭据保护**：账号、角色、缓存数据、小部件配置与提醒设置均保存在应用私有目录，不参与系统云备份或换机迁移。已保存账号的 Cred 使用 Android Keystore 不可导出密钥经 AES-256-GCM 加密，不写入日志、崩溃信息或界面恢复状态。删除账号会清除对应凭据、角色缓存和提醒，解除小部件绑定。同时清除相关角色选择和放置暂存，并请求撤回对应通知。桌面实例可重新配置。其他账号、通用偏好和公开头像缓存保留。
- **网络请求与剪贴板**：Tsuki 通过 `zonai.skland.com` 获取账号和游戏数据，从 `web.hycdn.cn` 下载公开头像（不含账号信息）。点击 Cred 输入框的“粘贴”按钮时读取一次剪贴板。名称留空且 Cred 格式有效时，保存前就会尝试查询森空岛昵称。
- **可选网页登录**：WebView 对可拦截的主框架导航只放行 `skland.com`、`hypergryph.com` 及其子域的 HTTPS 页面。官方页面还可加载人机验证等服务。密码和验证码直接提交给网页，Tsuki 不读取或保存。只从官网起始站点读取 Cred 并回填，保存需你确认。重建恢复原登录页时保留未结束的会话。退出或取得 Cred 后请求清理，异常中断后按标记重试。应用会核查 Cookie，并在新登录前清空和检查起始站点本地存储。无法确认所有网站数据均已删除。
- **刷新与提醒**：概览成功读取缓存后，无快照或已满 5 分钟才尝试自动刷新，已有失败或刷新中会跳过。同一角色请求在 20 秒内去重，小部件限流且有未来重试时间时最多自动补刷一次。提醒默认关闭，启用规则且允许通知后由 `JobScheduler` 调度。同一角色的提醒联网请求至少间隔 30 分钟，期间可根据缓存提前判定。Tsuki **不会自动签到**。

网页登录清理和账号删除的具体范围见[使用指南](docs/USAGE.md#1-添加与管理账号)。应用内说明见“我的 → 数据与隐私”（[`PrivacyPage.kt`](app/src/main/java/cafe/miafetta/tsuki/ui/pages/PrivacyPage.kt)）。

## 构建

需要 JDK 21 及以上与 Android SDK Platform 37（运行仓库中的维护者签名脚本另需 Build Tools 36.0.0）。首次构建前需通过 `local.properties` 或环境变量配置 Android SDK 路径。

Windows（PowerShell 7）：

```powershell
.\gradlew.bat :app:assembleDebug
```

macOS / Linux：

```bash
./gradlew :app:assembleDebug
```

Debug APK 输出位于 `app/build/outputs/apk/debug/app-debug.apk`。正式版由维护者使用仓库外的私钥签名（`tools/Sign-Release.ps1`）。测试自签名版本请优先使用其他设备或模拟器。若签名冲突，**卸载正式版会清除本机账号、提醒与小部件配置**。

完整环境配置、工具链版本与签名流程见[构建指南](docs/BUILDING.md)。

## 测试

基础本地验证入口为 JVM 单元测试与 Debug Lint：

Windows（PowerShell 7）：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

macOS / Linux：

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

请在专用测试设备或模拟器运行 `tools/Run-DeviceTests.ps1`。默认界面场景使用离线样本，不保存账号或更改已有小部件绑定。测试会生成日志或截图，启动应用也可能触发遗留网页登录数据清理。默认安装使用维护者签名链覆盖安装，`-SkipInstall` 不隔离设备数据。参数、场景和副作用见[测试指南](docs/TESTING.md)，强制验收档位见[开发约束 §8](docs/DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)。

## 项目结构

| 路径 | 说明 |
| --- | --- |
| `app/src/main/` | 应用源码、资源与随包分发的第三方许可全文，包分层见[代码与仓库结构](docs/PROJECT_STRUCTURE.md#2-包与目录) |
| `app/src/test/` | JVM 单元测试与脱敏接口样本 |
| `app/src/androidTest/` | 设备上的界面、生命周期与小部件渲染测试 |
| `docs/` | 使用、构建、测试与开发文档及公开文档资源 |
| `gradle/` | Gradle Wrapper 及其版本配置 |
| `tools/` | 设备测试、签名、验包与发布脚本 |

## 文档

- [使用指南](docs/USAGE.md)：账号管理、数据指标、小部件配置、小米桌面权限与通知提醒说明。
- [构建指南](docs/BUILDING.md)：SDK 路径配置、工具链版本、Release 构建与签名流程。
- [发布指南](docs/RELEASES.md)：维护者签名、离线验包、草稿核验与正式发布。
- [测试指南](docs/TESTING.md)：单元测试、设备测试脚本参数、场景目录与副作用说明。
- [开发约束](docs/DEVELOPMENT_CONSTRAINTS.md)：兼容性、凭据安全、小部件放置、模糊材质、签名与验收要求。
- [架构决策](docs/ARCHITECTURE_DECISIONS.md)：进程划分、数据流、后台提醒与多游戏扩展。
- [界面设计约定](docs/UI_DESIGN_CONVENTIONS.md)：布局、配色、动效、玻璃材质与自定义组件规格。
- [代码与仓库结构](docs/PROJECT_STRUCTURE.md)：包分层、代码风格与目录约定。
- [添加新游戏支持](docs/ADDING_A_GAME.md)：多游戏扩展点、接入步骤与提交前检查清单。
- [素材来源](docs/UI_ASSET_SOURCES.md)：商标、官方小部件元素、Miuix 图标与自绘图标的权利人与出处。
- [更新日志](CHANGELOG.md)：各版本面向用户的变更记录。

## 参与贡献

欢迎提交 Issue 和 Pull Request。开始之前请阅读[贡献指南](CONTRIBUTING.md)。

安全问题请按照[安全政策](SECURITY.md) 私下报告。

## 许可证

本项目代码及自绘应用图标素材以 [MIT License](LICENSE) 发布。以下第三方内容**不在** MIT 许可范围内，逐项出处见[素材来源](docs/UI_ASSET_SOURCES.md)：

- **鹰角网络（Hypergryph）商标与素材**：森空岛、《明日方舟》与《明日方舟：终末地》的名称、图标、官方小部件元素及运行时下载的角色头像，归上海鹰角网络科技有限公司及其关联公司所有，仅用于标识所接入的平台、游戏与数据。
- **Miuix 与 Apache License 2.0 第三方资源**：源自 [Miuix](https://github.com/compose-miuix-ui/miuix) 的图标资源（含桌面小部件导出图标）及 Miuix、Jetpack Compose、AndroidX、Kotlin、`kotlinx.serialization` 等开源依赖，均按 Apache License 2.0 分发；许可证全文打包在 [`app/src/main/assets/third_party/MIUIX_LICENSE.txt`](app/src/main/assets/third_party/MIUIX_LICENSE.txt)，也可在应用内“我的 → 开源许可”查看。
