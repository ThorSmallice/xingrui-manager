---
name: xingrui-ui
description: Use before adding, restyling or reviewing any XingRui Manager Compose screen; defines day/night/system Flyme design tokens, scaling, components and lifecycle conventions.
---

# 星瑞管家 · Compose 界面规范

参考 Flyme OS / Flyme Auto 的简洁设计语言：平整黑白底色、清晰字迹、小幅圆角、线性图标和少量蓝色强调，底部五项 SmartBar。支持日间、夜间、跟随系统（默认）三种模式；使用顶部“外观”或系统页入口，立即生效并保存。新增屏幕前加载本技能。修改设计语言时同步本文件和 `apps/xingrui-manager/src/main/kotlin/com/xingrui/manager/ui/AliveTheme.kt`。

## 缩放与字体

- 设计参考 1920×1080 px；实现基准 1280×720 dp（density 1.5），设计 px ÷ 1.5 转为基准 dp。
- `ManagerTheme` 根据可用宽高取 `min(width/1280,height/720)` 并通过 `LocalDensity` 等比缩放几何；禁止各页再次按屏幕重复缩放。
- 字体使用 MaterialTheme.typography，字号随系统 fontScale 和 `clamp(density/1.5,0.94,1.22)` 补偿。
- 全局左右28dp、底16dp、顶栏60dp、dock64dp，内容与dock间距12dp，内容栅格间距14dp。
- 标题20–22sp、列表17sp、次文15sp、说明13sp、仪表27–64sp。数字采用固定位置与适当对齐。

## 统一令牌

`Alive` 颜色从 CompositionLocal 获取，禁止页面新增固定深色或透明玻璃底。日间：`Background #FFFFFF`、`Card #F5F6F8`、`Control #EAECF0`、`Stroke #DADDE3`、`Text #151619`、`Muted #555860`、`Blue #1263DF`。夜间：`Background #000000`、`Card #151517`、`Control #252528`、`Stroke #36373D`、`Text #F5F5F7`、`Muted #B7B9C0`、`Blue #9CC2FF`。状态色在两个调色板中分别保证对比度，`Cyan` 保留为蓝色的兼容别名。

卡片沿用 `GlassCard` 名称（实色底、圆角12dp、内边距18dp、1dp细边框）。按钮使用 `ActionButton`（圆角8dp、最小高44dp、主按钮纯蓝）；选中导航用浅蓝/深蓝底和蓝色文字，不使用发光/渐变。图标复用向量资源并用 `LineIcon`。对话框圆角14dp，跟随同一主题；危险操作二次确认。Canvas 绘制前在 Composable 捕获 `Alive.colors`，绘制回调使用快照，不能在非 Composable 回调读取颜色。

`AppearanceViewModel` 将 `ThemeMode` 存在 `xingrui/appearance_theme`，未知/缺省值跟随系统；由事件处理器写入偏好，不在重组体写入。系统模式使用 `isSystemInDarkTheme()` 自动响应配置变化，手动模式覆盖系统设置但不修改系统；Activity重建/进程重启要恢复选择。

## 页面

应用外壳 `MainActivity.kt`：顶部品牌/页面/网络/时钟 → Navigation Compose 内容 → 底部仪表盘/应用/传输/文件/系统。

- 仪表盘 `DashboardScreen`：左右大表，中间胎压与小表；仪表用 Compose Canvas，不包装旧View。缺失值为 — / 未接入，无演示值。可编辑的A/B是应用内计数器，不能写车辆数据。
- 应用 `AppsScreen`：可安装/升级优先、搜索、扫描与SAF选包、详情、完整签名信息，loading与错误可见。
- 传输 `TransferScreen`：横屏两面板，服务开关位于卡片头，列表可滚动；操作进度在记录中显示，删除记录与清理文件区分。
- 文件 `FilesScreen`：卷导航+文件列表，长按多选，底部全选/复制/移动/删除；多选不套滑动手势。`SwipeDeleteRow` 动作宽度随手势增长，红色只显示在露出区域，同一时刻只展开一行。
- 系统 `SystemScreen`：固定2×2等宽等高卡片，设备|关于 / ADB|数据采集。正文单独 `weight(1f).verticalScroll()`，动作固定底并留10dp；整个2×2不套滚动。动态状态最多3行，详细信息对话框滚动。

## 状态与生命周期

每页 ViewModel + StateFlow + collectAsStateWithLifecycle。阻塞扫描/复制/安装/诊断用IO。轮询使用 LifecycleStartEffect，离页或退后台停止。不能在重组体执行文件扫描、网络或写偏好。列表使用稳定key，危险操作确认后执行。按钮/正文不得互相挤压；1280×720与1920×1080横屏均需截图验证。

实现位于 `apps/xingrui-manager/src/main/kotlin/com/xingrui/manager/ui/`；设计参考保留 `design/*.html`。旧 D.java / Ui.java / Page 接口已由 Compose 主题、组件与导航取代，不再新增旧View实现。
