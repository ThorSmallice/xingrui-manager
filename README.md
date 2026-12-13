# 星瑞管家 · XingRui Manager

面向吉利星瑞昆仑版 / 亿咖通 E02 / Flyme Auto 2.3.2 的 Android 原生管理工具。

当前版本 **1.0.38-beta（versionCode 38）**。增加 Wallpaper 多选删除与 GitHub Releases 自动更新入口，并修复动态视频壁纸和 ADB 权限提示。主页面及底层逻辑沿用 **Kotlin + Jetpack + Jetpack Compose**；保留包名 `com.xingrui.manager`、原有签名身份及偏好设置，升级要求 APK 使用当前安装包的相同签名。

显示外观支持 **日间 / 夜间 / 跟随系统**（默认）。在顶部“外观”或“系统 → 关于”中选择，立即应用并自动保存；日间白底深字、夜间黑底浅字，卡片与按钮采用小圆角和少量蓝色强调。

## 功能

| 页面 | 能力 |
| --- | --- |
| 仪表盘 | 只读车辆属性、时速/油量/胎压/里程与缺失状态；Compose Canvas 仪表；应用内 A/B 计数器 |
| 应用 | 用户应用列表、存储卷 APK 扫描、SAF 手动选包、版本/权限/完整 SHA-256 签名信息、安装/升级/卸载/分享 |
| 传输 | HTTP 8899 + UDP 8900、浏览器上传/下载、SSE 进度、Range 视频、设备发现、原生端发送、服务开关与清理本机副本 |
| 文件 | 内部/SD/U 盘浏览、下载与记录仪目录入口、多选复制/移动/删除、打开/分享、路径与符号链接保护 |
| 壁纸 | 图片/视频壁纸浏览、预览与设置，Wallpaper 文件多选删除 |
| 系统 | 2×2 设备/关于/ADB/只读采集卡片，ADB 开关写入后校验 adbd/USB 运行态并显示差异，权限自检、GitHub Releases APK 在线更新、系统入口、诊断 ZIP 导出、AGPL 许可 |

车辆属性读不到时显示 `— / 未接入`，不使用演示读数。A/B 计数器只记录应用内累计，不写车辆里程。车辆信号及单位解释仍需在目标机型复核，本工具不代替车辆仪表。

## 工程与架构

- Kotlin 2.0.21、Compose BOM 2024.12.01、Material 3。
- `ComponentActivity` + Navigation Compose；各页面 `AndroidViewModel` + `StateFlow`，通过 `collectAsStateWithLifecycle` 订阅；阻塞操作在 IO 执行。
- 仪表轮询仅在页面处于 STARTED 时运行；互传由 ViewModel 管理，关闭服务/销毁时释放 socket、SSE 和 worker。
- AGP 8.7.3、Gradle 8.9、JDK 17；`compileSdk 35 / minSdk 26 / targetSdk 29`。
- 本次保留已适配车机的 targetSdk 与传统外置存储规则，后续提升 targetSdk 须单独迁移 scoped storage / 后台服务权限。

```
apps/xingrui-manager/src/main/kotlin/com/xingrui/manager/
├─ MainActivity.kt / ManagerApplication.kt
├─ ui/                  Compose 主题、组件、五页和 ViewModel
├─ Storage.kt / FileOps.kt / Apps.kt / Apks.kt
├─ WifiTransfer.kt      可独立回环测试的协议与传输引擎
├─ CarData.kt           仅 getProperty / property get
├─ Collector.kt         固定只读诊断命令与 ZIP 导出
└─ *Receiver.kt / CollectService.kt / FileProviderLite.kt
apps/xingrui-manager/src/test/           核心与传输协议 JVM 测试
apps/xingrui-manager/src/androidTest/    Compose 页面与生命周期冒烟测试
skills/                车机安全、界面设计和手机投屏规范
tools/build.py         验证、签名、打包发布物
```

## 构建

在 Android Studio 中打开仓库根目录，使用 JDK 17。安装 Android SDK API 35 与 Build Tools 34+，在本地 `local.properties` 设置 `sdk.dir`，或设置 `ANDROID_HOME`。首次构建需要下载 Gradle 与 Maven 依赖。

```powershell
.\gradlew.bat :xingrui-manager:assembleDebug :xingrui-manager:testDebugUnitTest :xingrui-manager:lintDebug
```

Linux/macOS 使用 `./gradlew`。调试 APK 在 `apps/xingrui-manager/build/outputs/apk/debug/`。CI 对每次 push / PR 执行构建、单元测试与 Lint。

### 签名与发布压缩包

私钥、证书、设备日志、本地 SDK 和浏览器资料均被 `.gitignore` 排除。请自行保管现有签名，不能用新签名覆盖旧应用。

```powershell
$env:JAVA_HOME = '你的 JDK 17 路径'
$env:ANDROID_HOME = '你的 Android SDK 路径'
$env:XR_KEYSTORE = '本地 release.jks 路径'
$env:XR_KEY_ALIAS = '你的 alias'
$env:XR_KEYSTORE_PASSWORD = '你的密码'
# 只有平台密钥确实属于已授权开发环境时添加 --platform
python tools/build.py --platform
```

普通包 `xingrui-manager.apk` 使用现有自签证书；平台包 `xingrui-manager-system.apk` 使用本地平台证书，**只有证书确实被目标设备信任且权限规则允许时才有对应能力**。AOSP 测试平台证书不等于厂商私有平台签名。本版不构建加入 `android.uid.system` 的包，也不使用 `su` / 强制降级安装。

`dist/xingrui-manager-<version>.zip` 包含 APK、对应源码 ZIP、License / Notice、说明、构建元信息和 SHA-256 清单。私钥不会打包。GitHub Actions 支持手动签名构建并创建或更新 Releases；密钥配置见 [发布技能](skills/xingrui-release/SKILL.md)。

GitHub Actions 还支持在仓库的 **Actions → XingRui Manager GitHub Release → Run workflow** 手动构建并发布 Releases。首次运行前，仓库管理员须在 **Settings → Secrets and variables → Actions** 设置 `XR_PLATFORM_KEY_BASE64` 与 `XR_PLATFORM_CERT_BASE64`，内容分别为对应正式 beta 签名文件的 Base64。工作流只发布与车机已安装版本证书一致的 APK；不要将私钥提交到仓库。

## 安装和运行

在获得设备所有者许可、车辆驻车时操作。安装前保存同签名旧 APK；自更新会校验版本递增、完整签名集合并备份当前 APK。普通应用不会获得系统签名权限；不可用功能明确说明原因。

```powershell
adb -s <已确认的目标序列号> install -r dist/xingrui-manager.apk
adb -s <已确认的目标序列号> shell am start -n com.xingrui.manager/.MainActivity --es page dashboard
```

`page` 可取 `dashboard / apps / transfer / files / wallpaper / system`。本版验证范围与限制记录在 [重构验证记录](docs/重构验证记录.md)。旧版回滚受 Android 版本递增规则限制，请依照 [版本说明](docs/RELEASE-1.0.31-beta.md) 操作。

互传仅用于可信局域网，由用户开启开关。浏览器访问 `http://<设备IP>:8899`。无需 iOS App；局域网服务提供对应源代码 `/source.zip` 和许可 `/license`。勿通过公网隧道暴露文件服务。协议见 [互传协议](docs/互传协议.md)。

## 安全边界

不刷写固件、不写系统分区、不修改行驶安全设置；车辆数据只读。文件写入限制于用户存储；不删除/移动记录仪录像，不卸载或停止系统/核心应用。数据采集仅使用固定只读命令和只读系统 API，不读取应用私有数据、不录制音视频。完整档在方向盘步骤弹出前台引导，依次提示上一曲、下一曲、播放/暂停、滚轮音量 +、滚轮音量 −；每项仅保留用户确认的最多 32 条事件元数据（键码、扫描码、设备编号、输入来源、按下/松开/重复、时间、滚轮轴值），支持重试、跳过、结束。操作须在驻车时进行；系统仍可能正常切歌、播放或调整音量。结束、离页或退到后台立即停采集；快速档不监听，后台自动完整采集将方向盘项记为 `no-foreground-ui` 并继续。结果保存到 `20-wheel-input.txt`，只说明收到的候选与用户确认关系，不能据此断言方向盘来源或系统私有通道可用；导出文件由用户决定是否分享。

项目构建及发布不等于授权安装到任何车辆。详细边界见 [安全说明](docs/安全边界.md)。

## License

遵循远程仓库已有 **GNU Affero General Public License v3.0**，完整原文见 [LICENSE](LICENSE)。未更换远程许可。第三方依赖说明见 [NOTICE](NOTICE)。对本程序的修改仍须履行适用的 AGPL 源码提供义务。
