# 构建指南

本文说明 Tsuki 的本地构建环境、SDK 路径配置、Gradle 构建命令、产物位置与签名流程。强制性开发边界、稳定资源 ID、签名规则与验收档位以[开发约束](DEVELOPMENT_CONSTRAINTS.md)为权威来源，本文不重复定义。

## 1. 环境与工具链

### 基础构建环境（跨平台）

- **JDK**：JDK 21 及以上（`app/build.gradle.kts` 设置 Java 21 源码与目标兼容级别）
- **Android SDK Platform**：API 37（`compileSdk = 37`，`targetSdk = 37`，`minSdk = 33`）
- **Android SDK Build Tools**：`app/build.gradle.kts` 未显式锁定 `buildToolsVersion`，普通 Gradle 构建由 AGP 使用默认版本；**维护者签名、离线验包和设备测试中的正式包恢复预检显式要求 Build Tools `36.0.0`**
- **Android SDK Platform-Tools**：`adb`（仅在连接设备安装 APK 或执行设备测试时需要）

### 项目工具链版本

当前仓库配置如下（以 `build.gradle.kts`、`app/build.gradle.kts` 和 `gradle/wrapper/gradle-wrapper.properties` 为准）：

| 组件 | 版本 |
| --- | --- |
| Gradle Wrapper | `9.9.4` |
| Android Gradle Plugin (AGP) | `9.3.3` |
| Kotlin | `2.4.20` |
| Miuix | `0.9.4` |

### 脚本环境差异

| 场景 | 适用平台 | SDK / 工具查找方式 |
| --- | --- | --- |
| 普通 Gradle 构建（`gradlew` / `gradlew.bat`） | Windows / macOS / Linux | 读取仓库根目录 `local.properties` 的 `sdk.dir`，或环境变量 `ANDROID_HOME` / `ANDROID_SDK_ROOT` |
| 维护者签名脚本（`tools/Sign-Release.ps1`、`tools/Sign-Debug.ps1`） | 仅 Windows（PowerShell 7） | 从默认 SDK 路径下的 `build-tools/36.0.0` 调用 `zipalign.exe`、`apksigner.bat`、`aapt.exe`，并通过 Windows DPAPI 读取仓库外的维护者加密口令 |
| 验包与发布（`tools/Verify-Release.ps1`、`tools/Publish-Release.ps1`） | Windows（PowerShell 7） | 验包沿用同一套 Build Tools，无需签名材料。发布入口另用 Git，只有草稿和正式发布模式调用 GitHub CLI，见[发布指南](RELEASES.md) |
| 设备测试脚本（`tools/Run-DeviceTests.ps1`） | Windows（PowerShell 7） | 默认构建与签名复用 `gradlew.bat` 与 `Sign-Debug.ps1`；`adb` 优先查找默认 SDK 路径下的 `platform-tools/adb.exe`，不存在时回退到 `PATH` 中的 `adb`（详见[测试指南](TESTING.md)） |

## 2. 配置 Android SDK 路径

可通过 `ANDROID_HOME` 或 `ANDROID_SDK_ROOT` 指定 SDK。使用 `local.properties` 时，请在仓库根目录手动创建或编辑这个文件。**只新增或修改 `sdk.dir` 一行，保留原文件的其他配置和编码。** 该文件已被 `.gitignore` 排除，请勿提交到 Git。

以下均为虚构路径。请用本机 SDK 的完整绝对路径替换示例，不使用 `~`。Windows 路径可以使用正斜杠。

| 平台 | `local.properties` 中的示例行 |
| --- | --- |
| Windows（PowerShell 7） | `sdk.dir=C\:/Example/Android/Sdk` |
| macOS | `sdk.dir=/Users/example/Library/Android/sdk` |
| Linux（Bash） | `sdk.dir=/home/example/Android/Sdk` |

## 3. 常用构建命令与产物路径

Tsuki 是单模块项目（`:app`），应用包名为 `cafe.miafetta.tsuki`。

Windows（PowerShell 7）：

```powershell
# 构建 Debug APK
.\gradlew.bat :app:assembleDebug

# 构建 Debug APK 与设备测试 APK
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest

# 构建未签名 Release APK 并运行 Release Lint
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

macOS / Linux：

```bash
# 构建 Debug APK
./gradlew :app:assembleDebug

# 构建 Debug APK 与设备测试 APK
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest

# 构建未签名 Release APK 并运行 Release Lint
./gradlew :app:assembleRelease :app:lintRelease
```

### 产物输出路径

| 构建任务 | 输出路径 |
| --- | --- |
| `:app:assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` |
| `:app:assembleDebugAndroidTest` | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |
| `:app:assembleRelease` | `app/build/outputs/apk/release/app-release-unsigned.apk` |

各改动范围对应的构建与检查要求见[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)。

## 4. 构建配置说明

- **稳定资源 ID 与资源收缩**：`app/build.gradle.kts` 通过 `--stable-ids` 传入 `app/widget-resource-ids.txt`；Release 开启 R8 代码混淆与优化（`isMinifyEnabled = true`），同时保持资源收缩关闭（`isShrinkResources = false`）。兼容性约束见[开发约束 §1](DEVELOPMENT_CONSTRAINTS.md#1-已安装实例兼容)。
- **Lint 配置**：`lint.warningsAsErrors = true`，相关验收规则见[开发约束 §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收)。
- **Debug 专用内容与 Release 行为区分**：
  - **仅打包进 Debug 构建**：`app/src/debug/` 源码集（Compose `@Preview`）以及 `debugImplementation` 依赖（`androidx.compose.ui:ui-tooling` 与 `ui-tooling-preview`）。
  - **在 Release 中处于禁用或隐藏状态**：测试用 `XiaomiProbeProvider` 声明于主清单 `app/src/main/AndroidManifest.xml`，通过 `android:enabled="${debugToolsEnabled}"` 在 Release 中置为 `false` 保持禁用；应用内“开发诊断”入口受 `BuildConfig.DEBUG` 与启动参数双重门控，在 Release 中不显示（详见[开发约束 §5](DEVELOPMENT_CONSTRAINTS.md#5-界面依赖与实现)）。

## 5. 签名流程与安装兼容性

签名边界规则见[开发约束 §7](DEVELOPMENT_CONSTRAINTS.md#7-签名)。

### 仓库中的签名材料边界

- 仓库中**不包含**任何密钥库、加密口令、签名链（`.lineage`）或 `local.properties`（均已被 `.gitignore` 排除）。
- 公开文档、提交与 Issue 中不得包含任何密钥、私钥路径或凭据信息。

### 正式版签名（维护者）

在干净的候选提交目录完成构建后，维护者用 `tools/Sign-Release.ps1` 处理本次生成的 `app/build/outputs/apk/release/app-release-unsigned.apk`。脚本不会初始化签名链。签名材料不复制到工作区。完整的参数、验包和发布顺序见[发布指南](RELEASES.md)。

1. 检查源码、提交、构建时间、输出元数据与未签名包，用 `zipalign` 执行 4 字节对齐。
2. 用 `apksigner` 沿用既有签名链签名（`--rotation-min-sdk-version 33`、`--debuggable-apk-permitted false`）。签名后仅复制为 `Tsuki-<版本>-release.apk` 和 `Tsuki.apk`。
3. 核对 API 33、37 各自唯一的当前签名证书、包名、版本、SDK、非 Debuggable、对齐、大小和两份文件的字节一致性。核验清单分别记录 APK SHA-256、签名证书 SHA-256 和构建提交。

### 自行构建与覆盖安装限制

- 自行构建的 Debug APK（使用本机默认调试证书）或自有证书签名的 Release APK，与维护者发布的正式版签名不同，**不能互相覆盖安装**。
- 优先使用未安装维护者正式版的其他设备或模拟器进行测试。在原设备上，签名冲突时须先卸载正式版才能安装自签名版本。**卸载会清除本机账号、提醒与小部件配置。**
- `tools/Sign-Debug.ps1` 仅用于维护者在已安装正式版的设备上沿用同一签名链覆盖安装 Debug 与测试包，依赖仓库外的维护者签名链，普通开发者无需使用。
