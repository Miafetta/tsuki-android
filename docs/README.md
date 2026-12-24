# Tsuki

<p align="center">
  <img src="assets/Tsuki.png" width="120" alt="Tsuki icon">
</p>

<p align="center">
  <a href="https://github.com/Miafetta/tsuki-android/releases/latest"><img src="https://img.shields.io/github/v/release/Miafetta/tsuki-android?label=Release" alt="Latest release"></a>
  <a href="../LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License: MIT"></a>
  <a href="#requirements"><img src="https://img.shields.io/badge/Android-13%2B-3DDC84?logo=android&logoColor=white" alt="Android 13+"></a>
  <a href="https://kotlinlang.org/"><img src="https://img.shields.io/badge/Kotlin-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin"></a>
</p>

<p align="center">
  English | <a href="../README.md">简体中文</a>
</p>

Tsuki is an Android home screen widget app built for Xiaomi HyperOS to view real-time *Arknights* and *Arknights: Endfield* game data via Skland on your home screen and in-app, with all accounts and data kept locally on your device.

> Tsuki is an unofficial third-party application and is not affiliated with Hypergryph or Skland.

## Features

- **Home Screen Widgets**: Fixed 4×2 widgets for *Arknights* (`明日方舟数据工具`, light and dark) and *Arknights: Endfield* (`明日方舟：终末地数据工具`, always dark like the official widget), each bound to a character and refreshed independently. Labels follow the official names while the widgets are provided by Tsuki; palette config on a placed *Arknights* widget can be edited and saved, but changing the launcher's light/dark host material requires removing and re-adding the widget.
- **Game Data Overview**: View *Arknights* real-time and base progress with timers, plus *Arknights: Endfield* Sanity and daily/periodic progress; see the [Usage Guide](USAGE.md) (Chinese) for the full metric list.
- **Multiple Accounts and Roles**: Supports up to 10 Skland accounts (in-app web sign-in or manual Cred), game switching at the top of Overview, and flexible character switching across Overview and widgets.
- **Notifications and Reminders**: Disabled by default. Once enabled, configure per-role rules for both games; Tsuki checks in the background and opens the matching character overview when tapped.
- **HyperOS-Style Interface**: Built with [Miuix](https://github.com/compose-miuix-ui/miuix). Choose light, dark, or system mode. With blur enabled, Tsuki uses native HyperOS materials when supported, falling back to miuix-blur or an opaque background.
- **Privacy Protection**: Runs without its own server and includes no advertising, analytics, or tracking SDKs; saved account credentials are encrypted using an Android Keystore key and excluded from cloud backup and device transfer.

## Requirements

- **Minimum OS**: Android 13 (API 33) or higher.
- **Tested Platform**: Tested on selected Xiaomi devices running HyperOS 4. Native blur depends on device capabilities and system settings.
- **Unverified Platforms**: Other devices meeting the minimum Android requirement may try installing it, though visual effects and home screen widget compatibility are unverified.
- **Account**: A valid Skland account with *Arknights* or *Arknights: Endfield* roles bound.

## Installation

Download the latest `Tsuki-<version>-release.apk` from [Releases](https://github.com/Miafetta/tsuki-android/releases). Each release lists SHA-256 checksums for both the APK and the signing certificate.

Maintainer-signed releases support in-place updates when the signature and version are compatible, preserving accounts, reminders, and placed widgets. If your [self-built APK](#building) uses a different signature, test it on another device or emulator. Uninstalling the official app deletes local accounts, reminders, and widget configurations.

## Usage

1. Tap the top-right add button on the "Me" (`我的`) tab, sign in via the official Skland web login to auto-fill Cred or paste Cred manually, then verify to import your roles.
2. Switch games at the top of "Overview" (`概览`), switch characters from the role card, and pull down or tap the top-right button to refresh.
3. Add 4×2 widgets from the "Widgets" (`部件`) tab or your launcher's widget picker; adding from within the app on Xiaomi Launcher requires the "Home screen shortcuts" (`桌面快捷方式`) permission.
4. Tap a widget to open its role's overview, tap an unconfigured widget to configure it, or tap its refresh button to update it individually; edit from the "Widgets" tab or by long-pressing the widget to update its role or saved config (switching a placed *Arknights* widget's light/dark launcher material requires removing and re-adding it).
5. Optionally open "Me → Notification Reminders" (`我的 → 通知提醒`), enable the master switch, and configure per-role rules.

For full metrics, account management, permissions, and reminder details, see the [Usage Guide](USAGE.md) (Chinese).

## Privacy

Tsuki has no server of its own, contains no advertising, analytics, or tracking SDKs, and does not collect device identifiers.

- **Local Storage and Credential Protection**: Accounts, roles, cached snapshots, widget configs, and reminder settings are kept in app-private storage and excluded from cloud backup and device transfer. Saved Cred values are encrypted with AES-256-GCM using a non-exportable Android Keystore key and never enter logs, crash reports, or saved UI state. Deleting an account removes its credentials, cached role data, and reminders and unlinks its widgets. Tsuki also clears matching role selections and pending widget requests and asks Android to withdraw those notifications. You can reconfigure the widgets. Other accounts, general preferences and cached public avatars remain.
- **Network Requests and Clipboard**: Tsuki fetches account and game data from `zonai.skland.com` and public avatars from `web.hycdn.cn` without sending account information to the asset server. Tsuki reads the clipboard once when you tap Paste in the Cred field. If the name is blank and the Cred format is valid, Tsuki attempts to fetch your Skland nickname before you save.
- **Optional Web Sign-In**: For main-frame navigations that WebView can intercept, Tsuki allows only HTTPS pages on `skland.com`, `hypergryph.com`, and their subdomains. The official page may load other services such as CAPTCHA. Tsuki does not read or store your password or verification codes. Only the starting site's local storage can supply the Cred. You confirm before saving. Restoring the same sign-in page preserves an active session. Tsuki requests cleanup on exit or Cred handoff and retries interrupted cleanup using a local marker. It checks cookies and clears and checks the starting site's local storage before a new sign-in. It cannot confirm that every site's data was erased.
- **Refreshes and Reminders**: After a successful cache read, Overview tries to refresh missing snapshots or snapshots at least five minutes old unless a failure or refresh is already present. Requests for the same role are deduplicated for 20 seconds. A rate-limited widget retries automatically at most once if given a future retry time. Reminders are off by default. With rules and notifications enabled, `JobScheduler` schedules reminder requests at least 30 minutes apart per role. Cached data may be evaluated sooner. Tsuki **never** checks in automatically.

See the [Usage Guide](USAGE.md#1-添加与管理账号) (Chinese) for details on web data cleanup and account removal. The in-app notice is under “Me → Data & Privacy” (`我的 → 数据与隐私`, [`PrivacyPage.kt`](../app/src/main/java/cafe/miafetta/tsuki/ui/pages/PrivacyPage.kt)).

## Building

Requires JDK 21+ and Android SDK Platform 37 (Build Tools 36.0.0 is additionally required by the maintainer signing scripts). Configure your Android SDK path via `local.properties` or environment variables before your first build.

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:assembleDebug
```

macOS / Linux:

```bash
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The maintainer signs releases with a key stored outside the repository (`tools/Sign-Release.ps1`). Prefer a separate device or emulator for self-signed builds. If signatures conflict, **uninstalling the official app deletes local accounts, reminders, and widget configurations**.

For full environment setup, toolchain versions, and signing details, see the [Building Guide](BUILDING.md) (Chinese).

## Testing

The baseline local verification runs JVM unit tests and Debug Lint:

Windows (PowerShell 7):

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug
```

macOS / Linux:

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug
```

Run `tools/Run-DeviceTests.ps1` on a dedicated test device or emulator. Default UI scenarios use offline fixtures without saving accounts or changing widget bindings. Tests generate logs or screenshots. App startup can trigger cleanup of an interrupted web sign-in. The default install uses the maintainer's signing chain to replace compatible builds. `-SkipInstall` does not isolate existing data. See the [Testing Guide](TESTING.md) (Chinese) for scenarios and side effects and [Development Constraints §8](DEVELOPMENT_CONSTRAINTS.md#8-测试与验收) (Chinese) for required checks.

## Project Structure

| Path | Description |
| --- | --- |
| `app/src/main/` | Application source code, resources, and bundled third-party license text; see [Project Structure](PROJECT_STRUCTURE.md#2-包与目录) (Chinese) for package layers |
| `app/src/test/` | JVM unit tests and redacted API fixtures |
| `app/src/androidTest/` | On-device UI, lifecycle, and widget rendering tests |
| `docs/` | User, build, test, and developer documentation plus public documentation assets |
| `gradle/` | Gradle Wrapper and version configuration |
| `tools/` | PowerShell scripts for device testing, signing, verification and releases |

## Documentation

- [Usage Guide](USAGE.md) (Chinese): Account management, game metrics, widget setup, Xiaomi shortcut permissions, and notification reminders.
- [Building Guide](BUILDING.md) (Chinese): SDK path setup, toolchain versions, release builds, and APK signing workflow.
- [Release Guide](RELEASES.md) (Chinese) covers maintainer signing, offline verification, draft review and publication.
- [Testing Guide](TESTING.md) (Chinese): Unit tests, device test script options, scenario catalog, and side effects.
- [Development Constraints](DEVELOPMENT_CONSTRAINTS.md) (Chinese): Compatibility, credential security, widget pinning, blur materials, signing, and verification rules.
- [Architecture Decisions](ARCHITECTURE_DECISIONS.md) (Chinese): Process boundaries, data flow, background reminders, and multi-game design.
- [UI Design Conventions](UI_DESIGN_CONVENTIONS.md) (Chinese): Layout, color, motion, glass materials, and custom component specifications.
- [Project Structure](PROJECT_STRUCTURE.md) (Chinese): Package layering, coding conventions, and repository layout.
- [Adding a Game](ADDING_A_GAME.md) (Chinese): Extension points, integration steps, and pre-submission checklist for new games.
- [UI Asset Sources](UI_ASSET_SOURCES.md) (Chinese): Ownership and provenance for trademarks, official widget elements, Miuix icons, and Tsuki-original icons.
- [Changelog](../CHANGELOG.md) (Chinese): User-facing release history.

## Contributing

Issues and Pull Requests are welcome. Please read the [Contributing Guide](../CONTRIBUTING.md) (Chinese) before getting started.

Please report security issues privately according to the [Security Policy](../SECURITY.md) (Chinese).

## License

Tsuki's source code and self-drawn app icon assets are released under the [MIT License](../LICENSE). The following third-party assets and dependencies are **not** covered by the MIT License (see [UI Asset Sources](UI_ASSET_SOURCES.md) (Chinese) for item-by-item provenance):

- **Hypergryph Trademarks and Assets**: Names, icons, official widget elements for Skland, *Arknights*, and *Arknights: Endfield*, as well as character avatars downloaded at runtime, belong to Shanghai Hypergryph Network Technology Co., Ltd. and its affiliates, and are used solely to identify supported platforms, games, and data.
- **Miuix and Apache License 2.0 Resources**: Icons derived from [Miuix](https://github.com/compose-miuix-ui/miuix) (including widget-exported icons) and open-source dependencies including Miuix, Jetpack Compose, AndroidX, Kotlin, and `kotlinx.serialization` are distributed under the Apache License 2.0. The full license text is bundled in [`app/src/main/assets/third_party/MIUIX_LICENSE.txt`](../app/src/main/assets/third_party/MIUIX_LICENSE.txt) and viewable in-app under "Me → Open Source Licenses" (`我的 → 开源许可`).
