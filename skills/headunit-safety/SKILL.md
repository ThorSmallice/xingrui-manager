---
name: headunit-safety
description: Use before and during any operation that connects to the vehicle head unit (吉利星瑞昆仑版 / 亿咖通 E02 / Flyme Auto 2.3.2), reads head-unit SDK, APIs, system permissions, vehicle information, driving data or firmware details, or changes 星瑞管家 (com.xingrui.manager) while targeting that unit. Enforces a read-only-first safety boundary, forbids firmware/safety/driving-data modifications, and requires evidence and rollback for every write.
---

# 车机操作安全边界

本技能约束「连接车机 → 抓取车机信息（SDK / API / 系统权限 / 车辆信息 / 行驶数据 / 固件）→ 修改星瑞管家 → 回到车机验证」的全过程。

## 三条硬边界（不可协商）

1. **不触碰车机固件数据。** 只读访问；不得刷写、不得重新挂载为可写、不得 OTA、不得恢复出厂、不得删除/停用系统应用、不得修改 `/system`、`/vendor`、`/product`、`/odm`、`/persist` 中的任何文件。
2. **不影响行驶安全相关设定。** 不修改 ADAS/辅助驾驶、制动、转向、灯光、气囊、安全带提醒、限速、胎压、驻车、仪表告警、驾驶模式等任何与行车安全相关的配置或服务状态。
3. **行驶数据只读。** 车速、里程、能耗、档位、GPS 轨迹、故障码等信息只做读取与导出，绝不写入、清零、覆盖或伪造。

任何操作只要存在触及以上三条的可能，立即停止，先报告再等指令。

## 操作分级

| 级别 | 含义 | 例子 |
| --- | --- | --- |
| A 允许 | 纯读取，不改动车机状态 | `getprop`、`dumpsys`、`pm list packages`、`settings get`、`logcat`、`uiautomator dump`、截图、`df`/`ls` 只读列举、拉取日志文件 |
| B 需确认 | 会改变车机可观察状态，但可回退且与安全无关 | 安装/更新星瑞管家、安装用户自备 APK、蓝牙配对与可发现、清理后台进程、导出文件到 `/sdcard/Download`、创建目录 |
| C 禁止 | 触及固件、安全设定或行驶数据 | 刷机/OTA/恢复出厂、`adb root` 后写分区、`mount -o rw,remount`、`pm disable/uninstall` 系统应用、写 `/proc`/`/sys` 车辆节点、CAN/串口写入、修改 ADAS 或仪表配置、改写行驶数据、改系统签名或将应用加入 `android.uid.system` 后回装到**他人车辆** |

对 B 级操作：执行前说明「改什么、为什么、如何回退」，执行后立即验证并记录；一次只做一件，做完立刻回报。

## 每次接管车机的标准流程

1. **确认对象**：哪台车机（序列号 / 型号 / 系统版本），是否本人车辆，本次目标是什么。
2. **只读侦察**：先跑 A 级命令，建立基线（见 `references/操作清单.md`），全程留痕。
3. **写前声明**：涉及 B 级操作，先给出一句话计划 + 回退方式，得到明确同意才执行。
4. **最小改动**：一次只改一处；改完立即验证（`dumpsys` / 截图 / 应用内自检页）。
5. **收尾**：恢复临时状态（关闭可发现模式、退出 immersive 调试、清理推送到车机的临时文件），输出操作记录。

## 证据与留痕

- 每条会改变判断的命令，记录「命令 + 输出摘要 + 时间」到 `docs/车机操作记录.md`（新建追加，不覆盖历史）。
- 截图存入 `dist/screenshots/`（车机）与 `.tmp/`（过程中），命名 `车机_页面_时间.png`。
- 抓到的 SDK/API/权限/固件信息整理进 `docs/车机信息.md`，标注来源命令与时间，区分「实测确认」与「推断」。

## 绝不执行的清单

- `adb root` / `adb remount` / `mount -o rw` / `dd` 写入任何块设备
- `pm uninstall`、`pm disable-user`、`pm clear` 作用于系统应用或车机核心服务
- 修改 `Settings.Global/Secure` 中与安全、ADAS、仪表、车辆网络相关的键
- 向 `/sys/class/...`、`/proc/...` 车辆节点写入（含 CAN gateway、MCU、电源管理）
- 任何形式的固件下载、刷写、校验绕过、签名替换、OTA 触发
- 把星瑞管家（或任何应用）签名替换为平台密钥后安装到**不属于本次授权的车辆**
- 清零/改写里程、能耗、保养记录、故障码

## 与项目的关系

- 应用侧只改 `C:\project\xingrui-manager` 内的源码与构建脚本；产物为 `dist/xingrui-manager.apk`（普通签名）与 `dist/xingrui-manager-system.apk`（平台签名，仅用于已授权的开发车机）。
- 详细命令白名单/黑名单与检查表见 `references/操作清单.md`；面向人的说明见 `docs/安全边界.md`。
- 与 `docs/车机适配说明.md` 冲突时，以本技能的三条硬边界为准。
- 本技能源码位于 `C:\project\xingrui-manager\skills\headunit-safety`，随项目一起维护；DSH 通过目录联接 `%USERPROFILE%\.dsh\skills\headunit-safety` 加载，会话技能目录里显示为 `headunit-safety`。