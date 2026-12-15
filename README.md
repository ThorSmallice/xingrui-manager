# 星瑞管家 · XingRui Manager

星瑞管家是一款面向吉利星瑞车机的 Android 应用，帮助车主查看车辆信息、管理车机文件和应用、设置壁纸，并在同一局域网内传输文件。

## 功能

- **仪表盘** 显示车速、油量、里程和胎压等车辆数据。
- **应用管理** 浏览已安装应用，查看信息并管理 APK。
- **文件管理** 浏览设备存储和移动存储，管理和分享文件。
- **壁纸** 预览和设置图片壁纸及动态视频壁纸。
- **文件传输** 通过浏览器和 Android 设备在局域网内传输文件。
- **系统工具** 查看设备信息、诊断权限和 ADB 状态。

车机开放的接口、系统策略和权限会影响具体功能的可用情况。

## 技术栈

- Kotlin 2.0
- Android SDK 与 AndroidX
- Jetpack Compose 和 Material 3
- Navigation Compose、ViewModel、Kotlin Coroutines 和 StateFlow
- Gradle、Android Gradle Plugin

## 安装和构建

使用 Android Studio 打开项目，安装 JDK 17、Android SDK Platform 35 和 Android SDK Build Tools 34 或更高版本。首次构建需要联网下载 Gradle 和 Android 依赖。

Windows PowerShell：

```powershell
.\gradlew.bat :xingrui-manager:assembleDebug :xingrui-manager:testDebugUnitTest :xingrui-manager:lintDebug
```

Linux 或 macOS：

```sh
./gradlew :xingrui-manager:assembleDebug :xingrui-manager:testDebugUnitTest :xingrui-manager:lintDebug
```

调试版 APK 输出在 `apps/xingrui-manager/build/outputs/apk/debug/`。如需安装到车机，请确认目标设备和 APK 签名相匹配。
