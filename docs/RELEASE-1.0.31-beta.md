# 1.0.31-beta · Kotlin / Jetpack Compose 首版

本版将既有 build 30 的界面与底层逻辑迁移至 Kotlin、AndroidX Jetpack 和 Compose，包名仍为 `com.xingrui.manager`。版本号 31 确保从同签名旧版正常升级。GitHub 仓库沿用远程 master 与 AGPLv3 初始提交。

## 变化

- 五页使用 Compose / Material3；Navigation Compose 管理导航，ViewModel / StateFlow 管理状态，IO 协程处理扫描与文件操作。
- 深色玻璃卡片、蓝青强调、底部五项导航和横屏等比缩放；系统页固定2×2。
- 仪表采用 Canvas，真实缺失显示未接入；离开页面/退后台停止轮询，车辆属性只读。
- APK 自更新使用完整 SHA-256 签名集合、版本递增验证、私有安装暂存及旧包备份；移除 su 和强制降级路径。
- 文件复制/移动/删除校验用户存储边界、符号链接、自目录与原子落盘；保护系统路径及记录仪数据。
- 互传保留浏览器兼容端点，支持 Range/SSE/SAF、失败与中断清理、资源关闭和重启；新安装默认关闭服务，旧用户开关保留。
- AGPL 原文与对应源码随 APK / ZIP 分发，并在互传网页提供 `/license` 和 `/source.zip`。

## 下载内容

发布压缩包含普通签名 APK、平台签名 APK（若此发布启用本地平台证书）、source.zip、LICENSE、NOTICE、README、build-info.json、SHA256SUMS.txt。源码与发布压缩包不包含签名私钥、用户凭据、设备日志或本地SDK。

普通 APK 与旧普通版签名一致；平台 APK 与旧平台版证书一致。平台能力取决于目标设备是否实际信任证书及权限规则，本版没有 sharedUserId/system UID 包。

## 验证范围

具体构建、测试、Lint 与模拟器结果见 [重构验证记录](重构验证记录.md)。本版发布不包含车辆安装；真实车机的信号、单位、权限与 GPU 表现仍需在授权开发环境验证。使用Beta包时以车辆原生仪表为准。

编译 API 35，最低 API 26，target API 29 暂保留以维持现有车机外置存储行为。本版本不面向 Google Play。

## 安装与回退

- 仅在已确认的目标设备上安装对应签名APK，升级前保留旧包与必要的应用数据。安装不会授予签名不匹配的系统权限。
- Android 通常不允许 release 包降级。若需回退，优先将旧代码以同签名、更高 versionCode 重新构建；先备份应用数据。卸载后安装旧版会丢失应用数据，不建议作为常规回退。
- 平台测试证书只用于已授权开发环境，不能替代厂商生产密钥。不得为安装修改固件或安全设置。
