# 1.0.32-beta · 未安装 APK 列表修复

修复 Android 9/10 部分厂商系统上，外部 APK 已被扫描到，却没有显示在应用管理列表的问题。实测 MIX 3 / MIUI Android 10 的 `getPackageArchiveInfo()` 仅请求 `GET_SIGNING_CERTIFICATES` 时返回空 `signingInfo`；同时请求 `GET_SIGNATURES` 后能取得证书。

解析现在同时请求两种签名字段，让厂商实现正确填充 `signingInfo`；Android API 28 及以上仍只采用现代 API 的完整当前签名集合，不将可能包含历史证书的旧字段用作回退。没有当前证书的 APK 仍视为无效；安装前的版本、完整签名、系统应用保护和自更新回滚备份校验保持生效。

包名 `com.xingrui.manager`，versionCode 32。升级须使用与当前安装相同的证书。新增真实签名但未安装 APK 的 Android 回归测试，覆盖列表候选所用解析路径、兼容标志，以及现代系统缺少当前签名时拒绝回退到历史证书。

回退优先使用旧代码以相同证书、更高 versionCode 重新构建，保留偏好和用户文件；旧版 APK 已备份。卸载后重装旧版可能丢失应用数据，不作常规回退方式。

本轮设备验证对象为 Xiaomi MIX 3 / Android 10，车机未连接；手机结果不能视为 E02 / Flyme Auto 的实机验证。
