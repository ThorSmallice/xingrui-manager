# 星瑞管家 1.0.38-beta

`versionCode 38`，包名 `com.xingrui.manager`。升级必须使用与已安装版本相同的签名证书。

## 更新内容

- 壁纸页新增多选、全选和确认删除，删除操作仅限应用 Wallpaper 文件夹中的壁纸。
- 系统页“关于”增加 GitHub Releases APK 在线更新入口。下载链接限制为 HTTPS GitHub Releases 直链；下载后校验 APK 包名、版本递增和签名，再交给系统安装器确认。
- 修复和完善动态壁纸、ADB 权限说明及壁纸选择器布局。

## GitHub 发布

在 GitHub Actions 手动运行 `XingRui Manager GitHub Release`，工作流会使用仓库 Actions Secrets 中的签名密钥创建或更新预发布版本，并附加 APK、校验和与完整构建 ZIP。Secrets 配置见 `skills/xingrui-release/SKILL.md`。
