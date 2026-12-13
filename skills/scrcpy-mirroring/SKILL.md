---
name: scrcpy-mirroring
description: Use when mirroring or remotely controlling an Android phone from this PC — connecting the Xiaomi MIX 3 over USB or Wi-Fi ADB, launching a labelled scrcpy window, verifying it is alive, capturing the window as an image, fixing ADB/scrcpy launch errors, switching between USB and wireless, and tearing the session down. Covers the bundled scrcpy 5.0.1 in .tools. Not for casting the phone onto the vehicle head unit (that needs a receiver app on the head unit, which is not installed).
---

# 手机投屏到电脑(scrcpy)

把安卓手机的画面投到电脑并直接用鼠标键盘操作。本技能只覆盖 **手机 → 电脑**;
**手机 → 车机** 是另一条路(需要车机侧接收端 APK,目前车机未接管、未安装任何接收端,不具备条件)。

## 1. 环境(实测确认,2026-11-30)

| 项目 | 值 |
| --- | --- |
| scrcpy | `5.0.1`,`<repo>\.tools\scrcpy\scrcpy-win64-v5.0.1\scrcpy.exe`(自带 `adb.exe`、`scrcpy-server`) |
| 统一使用的 adb | `<repo>\.tools\sdk\platform-tools\adb.exe`(通过 `$env:ADB` 指定给 scrcpy) |
| 测试机 | Xiaomi MIX 3,Android 10,屏 1080×2340 |
| USB 序列号 | `40f4acc6`(首选,延迟低) |
| 无线序列号 | `192.168.0.114:5555`(手机 IP 会变) |
| 无控制台启动器 | `<repo>\.tools\scrcpy\scrcpy-win64-v5.0.1\scrcpy-noconsole.vbs` |

> 该机器上 scrcpy 渲染走 `direct3d11` + `d3d11va` 硬解,纹理 2352×1088,性能足够。
> 2026-12-07 复测:设备可见(`40f4acc6 device`),但 adb server 因 `%TEMP%\adb.log` 写不了而起不来;
> 脚本改成把 `TEMP/TMP` 指到 `<repo>\.tmp\adb-temp` 后,双击即可正常投屏(见第 4 节对应条目)。

## 2. 30 秒上手

**一键双击(最省事)**:

```text
C:\project\xingrui-manager\一键投屏.cmd          ← 仓库根目录,双击即可
桌面快捷方式:星瑞管家-手机投屏.lnk                ← 指向上面这个 .cmd,带 scrcpy 图标
```

它做四件事:定位仓库(同时把 `TEMP/TMP` 指到仓库内,避开 `%TEMP%` 不可写导致 adb 起不来)→
复用 `scripts\mirror.cmd` 的逻辑 → 已有投屏在跑就只提示(不重复开窗)→ 失败时停住窗口并打印中文排查清单(不闪退)。

参数:`-Restart` 关掉当前投屏窗口重开;`-Diag` 只打印 adb / USB / scrcpy 诊断报告后退出;
其余参数(如 `-Serial`、`-Title`、`-MaxSize`)原样转给 `mirror.ps1`;不加参数则正常启动或复用。
退出码 `0` = 已启动或已在运行,`1` = 失败(此时窗口会 `pause` 停住)。

**命令行一键**:

```powershell
# 自动找仓库、统一 adb、优先选 USB 设备、启动后 6 秒自检
C:\project\xingrui-manager\skills\scrcpy-mirroring\scripts\mirror.cmd
```

**手动等价命令**(脚本不可用时):

```powershell
$root = "C:\project\xingrui-manager"
$env:ADB = "$root\.tools\sdk\platform-tools\adb.exe"
& $env:ADB devices -l                       # 确认设备 state=device
& "$root\.tools\scrcpy\scrcpy-win64-v5.0.1\scrcpy.exe" --serial=40f4acc6 --window-title=Mi-MIX3 --stay-awake
```

## 3. 自带脚本

| 脚本 | 作用 |
| --- | --- |
| `<repo>\一键投屏.cmd` | **面向人的入口**:双击启动投屏;已运行时只提示不重开;支持 `-Restart` / `-Diag`;失败时 `pause` 并打印 `help-zh.txt` 中文排查清单 |
| `scripts\mirror.cmd` | **入口**:包一层 `powershell -ExecutionPolicy Bypass`,绕开本机执行策略;参数原样转发 |
| `scripts\mirror.ps1` | 启动投屏:定位仓库根 → 把 `TEMP/TMP` 指到 `<repo>\.tmp\adb-temp` → 统一 adb 并起 server(失败重试一次)→ 选设备(优先 USB,`unauthorized` 时等 15 秒让用户点允许)→ 复用/清理已有窗口 → 启动 scrcpy → 6 秒后校验进程 → 打印 PID 与日志路径 |
| `scripts\help-zh.txt` | 中文排查清单(手机端 + 电脑端),由 `一键投屏.cmd` 在失败后用 `type` 原样打印 |
| `scripts\capture.cmd` | **入口**:同上,包 `capture-window.ps1` |
| `scripts\capture-window.ps1` | 用 `EnumWindows` + `PrintWindow` 把投屏窗口截成 PNG,证明画面是实时的 |

```powershell
& "...\scripts\mirror.cmd"                                  # 默认标题 Mi-MIX3,USB 优先
& "...\scripts\mirror.cmd" -Serial 192.168.0.114:5555 -MaxSize 1080
& "...\scripts\mirror.cmd" -Title Phone -NoStayAwake
& "...\scripts\mirror.cmd" -Restart                         # 关掉现有窗口重开
& "...\scripts\mirror.cmd" -Diag                            # 只出诊断报告,不动投屏
& "...\scripts\capture.cmd"                                 # 默认 .tmp\mirror-window.png
& "...\scripts\capture.cmd" -Title Mi-MIX3 -Out C:\temp\phone.png
```

`mirror.ps1` 退出码:`0` 已启动 / `3` 已在运行(未重开) / `1` 失败(`一键投屏.cmd` 据此决定是否暂停)。

实现约定:

- `.ps1` 正文**纯 ASCII**(注释/输出用英文):Windows PowerShell 5.1 会按 ANSI 读无 BOM 的 UTF-8,中文会解析崩。
- `.cmd` 正文同样**只写 ASCII**:cmd.exe 在 `chcp 65001` 下按字节偏移续读批处理文件,中文一多就会错位(实测后一行被拆成 `'ing' is not recognized`)。中文提示放 `help-zh.txt`,用 `type` 原样打印。
- 启动前把 `TEMP`/`TMP` 指到 `<repo>\.tmp\adb-temp`:adb 守护进程启动时要写 `%TEMP%\adb.log`,写不了就直接 fatal 退出,表现为「手机明明连着却连不上」。
- 路径处理统一用 `[System.IO.Path]::GetDirectoryName()`,不用 `Split-Path -LiteralPath -Parent`(见第 4 节)。
- 启动参数一律 `--opt=value` 单 token;日志写 `<repo>\.tmp\scrcpy.out.log`、`.tmp\scrcpy.err.log`、`.tmp\adb-server.log`。
- 仓库根寻找:向上找 `.tools\scrcpy`;通过 DSH 技能联接调用时按联接目标回推;再退到 `$env:XRM_ROOT` / `C:\project\xingrui-manager`。

## 4. 实测踩过的坑

| 现象 | 原因 | 处理 |
| --- | --- | --- |
| `ERROR: Unexpected additional argument: MIX` | `Start-Process -ArgumentList @('--window-title','Mi MIX 3')` 会在空格处拆参数 | 用 `--window-title=Mi-MIX3`(单 token),标题避免空格 |
| scrcpy 因多设备拒绝启动 | 同一台手机 USB 与无线(`tcpip`)两条 transport 同时在线 | 必须显式 `--serial=<USB 序列号>` |
| `WARN: Audio disabled: it is not supported before Android 11` | Android 10 无音频投送能力 | `mirror.ps1` 默认加 `--no-audio`,不再刷这条警告;需要音频时用 `-WithAudio` |
| adb 版本不一致导致设备短暂 `offline` | scrcpy 目录自带 adb 与 SDK adb 各自拉起 server | 启动前 `$env:ADB` 指到 SDK 的 adb.exe |
| `FindWindow(null,"Mi-MIX3")` 返回 0,但窗口其实在 | P/Invoke 按标题查找在该窗口上不可靠 | 改用 `EnumWindows` 枚举标题(`capture-window.ps1` 已这么做) |
| 截出来是黑屏 | D3D 合成的窗口 `PrintWindow` 可能不给帧 | 降级证据:用 `adb -s <serial> exec-out screencap -p > phone.png` 截手机屏 |
| `无法加载文件 … 因为在此系统上禁止运行脚本` | 本机 PowerShell 执行策略(默认 Restricted)禁止跑 `.ps1` | 用 `mirror.cmd` / `capture.cmd` 包裹(内部 `-ExecutionPolicy Bypass`);或 `powershell -ExecutionPolicy Bypass -File x.ps1` |
| `Parameter set cannot be resolved … AmbiguousParameterSet`,指向 `Split-Path` | Windows PowerShell 5.1 中 `Split-Path -LiteralPath … -Parent` 无此参数组合 | 改用 `[System.IO.Path]::GetDirectoryName()`;本技能脚本已按此实现 |
| 中文注释的 `.ps1` 报语法错、引号「不闭合」 | PS 5.1 按 ANSI(GBK)解析无 BOM 的 UTF-8 文件,中文变乱码并吃掉引号 | `.ps1` 正文只写 ASCII;中文说明放 `SKILL.md` |
| `.cmd` 静默退出、后面几行像没执行 | `if (...)` 块里的 `echo (说明文字)` 那个 `)` 会提前闭合块,后续 `exit` 变成无条件执行 | `if` 块内 echo 不要出现未转义的 `(` `)`;需要时用 `^(` `^)` |
| 启动后进程立刻消失 | 用管道 `cmd /c x.cmd | Out-String` 捕获输出时,scrcpy 继承了管道句柄;杀掉捕获进程会把整棵进程树带走 | 用 `Start-Process -WindowStyle Hidden` 分离启动;投屏进程不要挂在被捕获的管道下 |
| `F adb: main.cpp:54 cannot open …\Temp\adb.log: Permission denied` → `could not read ok from ADB Server` → `failed to start daemon`,手机明明连着也连不上 | adb 守护进程启动时必须写 `%TEMP%\adb.log`,系统临时目录不可写(权限被改/安全软件/受限沙箱)就直接 fatal;CLI 本身能读设备,一拉 server 就死。实测 2026-12-07:同一个 adb.exe 在 `C:\Users\Thor\AppData\Local\Temp` 下必败,换到 `<repo>\.tmp` 立刻正常 | `mirror.ps1` / `一键投屏.cmd` 已把 `TEMP`/`TMP` 指到 `<repo>\.tmp\adb-temp`;手工排查:`$env:TEMP='<repo>\.tmp\adb-temp'` 后再跑 adb,或清空该目录 |
| 脚本卡在起 adb 那一步,scrcpy 窗口一直不出现,adb server 其实已经起来了 | 用 `Start-Process adb.exe start-server -Wait` 冷启动 adb:客户端会拉起常驻 daemon,`-Wait` 一直等到这个永不退出的守护进程结束(实测 45 秒也未返回) | 直接用 `& $adb start-server 2>&1` 捕获输出(`mirror.ps1` 已改为这种写法);要 `Start-Process` 就不要加 `-Wait`,或用 `.WaitForExit(ms)` |
| `.cmd` 加了中文行后报 `'ing' is not recognized` / `'TMP' is not recognized`,像后半段没执行 | cmd.exe 在 `chcp 65001` 下按字节偏移续读批处理文件,遇到多字节字符后定位错位,把行尾当命令 | `.cmd` 只写 ASCII;中文提示放 `help-zh.txt`,用 `type` 打印(见第 3 节) |
| 手机接着却提示 `already running`,窗口其实是旧的/卡住的 | 上一次的 scrcpy 进程还挂着,默认复用不重开 | `一键投屏.cmd -Restart`(或先关掉那个窗口);`-Diag` 可看当前 scrcpy 进程与窗口标题 |

## 5. 操作方式

投屏窗口内:鼠标左键 = 点击,右键 = 返回,中键 = 主页,滚轮 = 滑动;电脑键盘直接输入(中文输入法需在手机侧切换)。

常用快捷键(默认 MOD = 左 Alt 或左 Win,以本机 scrcpy 版本为准):

| 快捷键 | 作用 |
| --- | --- |
| `MOD+f` | 全屏切换 |
| `MOD+g` | 窗口按 1:1 / 适应屏幕切换 |
| `MOD+h` / `MOD+b` / `MOD+s` | 主页 / 返回 / 多任务 |
| `MOD+p` | 电源键 |
| `MOD+o` | 只关手机屏、不中断投屏 |
| `MOD+r` | 旋转屏幕 |
| `MOD+n` | 下拉通知栏 |
| `MOD+c` / `MOD+v` | 复制 / 粘贴(手机↔电脑剪贴板) |

## 6. USB 与无线互切

```powershell
$adb = "C:\project\xingrui-manager\.tools\sdk\platform-tools\adb.exe"
# 有线 → 无线(手机需与电脑同网段)
& $adb -s 40f4acc6 tcpip 5555
& $adb connect 192.168.0.114:5555
# 无线 → 有线(恢复 USB 模式,否则拔线后设备会消失)
& $adb -s 192.168.0.114:5555 usb
```

无线投屏用 `mirror.cmd -Serial 192.168.0.114:5555`。IP 变了先 `adb shell ip route` 或看手机 Wi-Fi 详情。

## 7. 验证与收尾

**验证投屏真的活着**(缺一不可):

1. `Get-Process scrcpy | Select-Object Id,MainWindowTitle,Responding` → 有窗口标题且 `Responding=True`;
2. `.tmp\scrcpy.out.log` 里有 `Device: [Xiaomi] Xiaomi MIX 3 (Android 10)` 与 `Texture (D3D11VA)`;
3. `scripts\capture.cmd` 截一张图,确认是当前手机画面(2026-12-07 实测:448×975;窗口小只是缩放,画面是实时的)。

`-Diag` 是一次性体检:仓库根、adb 路径与版本、`TEMP`、`adb devices -l`、adb server 日志、scrcpy 进程、Android USB 设备状态,出问题时先跑它。

**收尾**:

```powershell
Stop-Process -Id <scrcpy PID>      # 或直接关窗口
```

关掉投屏不会影响手机上的任何应用;若不再需要 ADB,再执行 `& $adb kill-server`。

## 8. 与项目的关系

- 用途:调试星瑞管家时用投屏代替"抬头看手机",也方便在电脑上直接操作手机(装 APK、开 USB 调试、看授权弹窗)。
- 与车机无关:本技能不连车机、不改车机侧任何内容;涉及车机时仍以 `headunit-safety` 为准。
- 源码位于 `<repo>\skills\scrcpy-mirroring`,随项目维护;DSH 通过目录联接 `%USERPROFILE%\.dsh\skills\scrcpy-mirroring` 加载。
- 新增/删除技能后运行 `tools\link_skills.cmd`;该脚本会**自动遍历** `skills\` 下所有含 `SKILL.md` 的目录建立联接,新增技能无需改脚本。
- 手机截图/录屏产物放 `.tmp/`(过程)或 `dist/screenshots/`(需要长期留存时)。
