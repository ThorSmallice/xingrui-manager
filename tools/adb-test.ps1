<#
星瑞管家 · 车机 ADB 一键测试
用途：在电脑上验证「App 开启 USB 调试」之后，adb 是否能连上；并只读探测
      车辆数据接口（VHAL）与行车记录仪存储，把结果写到 log\adb-test-<时间>.txt。

用法：
  .\一键ADB测试.cmd                      # USB 连接（车机已插电脑）
  .\一键ADB测试.cmd -Ip 172.20.10.6      # 无线 ADB（先 adb connect）
  .\一键ADB测试.cmd -Serial ABC123       # 多设备时指定序列号

全部命令都是只读：getprop / settings get / dumpsys / cmd ... get / ls / pm list。
不安装、不卸载、不写设置、不格式化、不删除。
#>
[CmdletBinding()]
param(
    [string]$Ip = "",
    [string]$Serial = "",
    [int]$Port = 5555
)

$ErrorActionPreference = "Continue"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$project = Split-Path -Parent $root
$logDir = Join-Path $project "log"
New-Item -ItemType Directory -Force -Path $logDir | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$logFile = Join-Path $logDir "adb-test-$stamp.txt"
$lines = New-Object System.Collections.Generic.List[string]

function Log([string]$s = "") {
    $lines.Add($s)
    Write-Host $s
}

function Add-Section([string]$title) {
    Log ""
    Log ("===== " + $title + " =====")
}

function Run([string]$desc, [string]$cmd) {
    $script:lastOut = ""
    Log ""
    Log ("### " + $desc)
    Log ("$ " + $cmd)
    if (-not $script:adb) { Log "[跳过] 未找到 adb"; return }
    $adbArgs = @()
    if ($script:serial) { $adbArgs += @("-s", $script:serial) }
    $adbArgs += @("shell", $cmd)
    try {
        $raw = & $script:adb @adbArgs 2>&1
        # 用 "$_" 取 ErrorRecord 的消息本身，避免 PowerShell 把 "At line..." 装饰写进日志
        $out = (($raw | ForEach-Object { "$_" }) -join "`n").TrimEnd()
        if ([string]::IsNullOrWhiteSpace($out)) { $out = "(无输出)" }
        Log $out
        $script:lastOut = $out
    } catch {
        Log ("[执行失败] " + $_.Exception.Message)
    }
}

function LooksLikeValue([string]$s) {
    if ([string]::IsNullOrWhiteSpace($s)) { return $false }
    if ($s -match "Can't find|Unknown|error|Error|Exception|not supported|usage|Usage") { return $false }
    return ($s -match "(?m)^\s*-?\d+(\.\d+)?\s*$") -or ($s -match "value\s*[=:]\s*-?\d")
}

# ------------------------------------------------------------------
# 0. 找 adb
# ------------------------------------------------------------------
Add-Section "环境"
$candidates = @(
    (Join-Path $project ".tools\sdk\platform-tools\adb.exe"),
    (Join-Path $project ".tools\scrcpy\scrcpy-win64-v5.0.1\adb.exe")
)
$script:adb = $null
foreach ($c in $candidates) {
    if (Test-Path $c) { $script:adb = $c; break }
}
if (-not $script:adb) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { $script:adb = $cmd.Source }
}
Log ("adb: " + $(if ($script:adb) { $script:adb } else { "未找到" }))
if ($script:adb) {
    Log ((& $script:adb version 2>&1 | Out-String).Trim())
}

# ------------------------------------------------------------------
# 1. 连接
# ------------------------------------------------------------------
Add-Section "连接"
if ($Ip -ne "") {
    Log ("$ adb connect " + $Ip + ":" + $Port)
    & $script:adb connect ($Ip + ":" + $Port) 2>&1 | ForEach-Object { Log $_ }
    if ($Serial -eq "") { $script:serial = $Ip + ":" + $Port } else { $script:serial = $Serial }
} elseif ($Serial -ne "") {
    $script:serial = $Serial
}

$devices = ""
if ($script:adb) {
    $devices = (& $script:adb devices -l 2>&1 | Out-String).Trim()
    Log ""
    Log "$ adb devices -l"
    Log $devices
}
$online = @()
foreach ($ln in ($devices -split "`n")) {
    if ($ln -match "^\S+\s+device\b") { $online += ($ln -split "\s+")[0] }
}
if ($online.Count -eq 0) {
    Log ""
    Log "!! 没有在线设备。先在车机「系统 → ADB 调试」打开开关，再用 USB 线连电脑；"
    Log "   无线调试请加 -Ip <车机IP>（车机热点网段常见 172.20.10.x）。"
    if ($devices -match "(?m)^\S+\s+unauthorized\b") {
        Log "   设备已枚举但尚未授权：检查车机上的 USB 调试确认提示，再重新运行测试。"
    } elseif ($devices -match "(?m)^\S+\s+offline\b") {
        Log "   设备已枚举但当前离线：检查数据线、USB 端口和车机 ADB 状态。"
    } else {
        Log "   adb devices -l 未发现在线车机。设备显示 ADB 已开启不代表电脑已通过 USB 建立通信。"
    }
} elseif ($script:serial -eq "") {
    if ($online.Count -gt 1) {
        Log ""
        Log ("!! 检测到 " + $online.Count + " 台设备，默认用第一台：" + $online[0])
        Log "   如果不对，请加 -Serial <序列号> 重跑。"
    }
    $script:serial = $online[0]
    Log ""
    Log ("使用设备: " + $script:serial)
}

# ------------------------------------------------------------------
# 2. 设备与 App 状态
# ------------------------------------------------------------------
Add-Section "设备信息"
Run "型号 / 版本" "getprop ro.product.model; getprop ro.product.device; getprop ro.build.version.release; getprop ro.build.display.id"
Run "ADB 开关" "settings get global adb_enabled"
Run "ADB 守护进程状态" "getprop init.svc.adbd"
Run "当前 USB 功能配置" "getprop sys.usb.config; getprop sys.usb.state"
Run "USB 线连接与主机配置" "getprop sys.usb.connected; getprop sys.usb.configured"
Run "App 是否安装" "pm path com.xingrui.manager"
Run "App 版本" "dumpsys package com.xingrui.manager | grep -E 'versionName|versionCode|firstInstallTime'"
Run "App 关键权限" "dumpsys package com.xingrui.manager | grep -E 'WRITE_SECURE_SETTINGS|DUMP|READ_LOGS|INSTALL_PACKAGES|android.car.permission'"

# ------------------------------------------------------------------
# 3. VHAL / 车辆数据探针（只读）
# ------------------------------------------------------------------
Add-Section "车辆数据 VHAL"
Run "cmd car_service 帮助（看是否支持 property 子命令）" "cmd car_service 2>&1 | head -40"
Run "车速 PERF_VEHICLE_SPEED_DISPLAY (291504648)" "cmd car_service property get 291504648 0"
Run "车速 PERF_VEHICLE_SPEED (291504647)" "cmd car_service property get 291504647 0"
Run "总里程 PERF_ODOMETER (291504644)" "cmd car_service property get 291504644 0"
Run "油量 FUEL_LEVEL (291504903)" "cmd car_service property get 291504903 0"
Run "续航 RANGE_REMAINING (291504904)" "cmd car_service property get 291504904 0"
Run "左前胎压 TIRE_PRESSURE area=1" "cmd car_service property get 392168201 1"
Run "属性目录（确认 ID 存在）" "dumpsys car_service | grep -E 'PERF_VEHICLE_SPEED|PERF_ODOMETER|FUEL_LEVEL|TIRE_PRESSURE|ENGINE_RPM|ENGINE_COOLANT_TEMP|GEAR'"

# ------------------------------------------------------------------
# 4. 行车记录仪存储
# ------------------------------------------------------------------
Add-Section "存储 / 行车记录仪"
Run "卷列表" "sm list-volumes all"
Run "挂载点" "ls -la /storage; ls -la /mnt/media_rw"
Run "mmc/外置块设备" "ls -l /dev/block/vold"
Run "疑似记录仪应用" "pm list packages -f -U | grep -iE 'dvr|dash|record|camera|tcam|jica|avm'"
Run "DVR 相关 VHAL 属性" "dumpsys car_service | grep -iE 'DVR|RECORD'"
Run "DVR 日志" "logcat -d -v threadtime | grep -iE 'dvr|dashcam|sdcard' | tail -80"

# ------------------------------------------------------------------
# 5. 汇总判定
# ------------------------------------------------------------------
Add-Section "结论"
Run "复核车速" "cmd car_service property get 291504648 0"
$speed = $script:lastOut
Run "复核里程" "cmd car_service property get 291504644 0"
$odo = $script:lastOut
Run "复核卷" "sm list-volumes all"
$vol = $script:lastOut
Log ""
Log ("- cmd car_service property: " + $(if ((LooksLikeValue $speed) -or (LooksLikeValue $odo)) { "可用（仪表可接 VHAL）" } else { "不可用（App 走 Car API 反射）" }))
Log ("- 外置卷: " + $(if ($vol -match "public:") { "检测到（见上）" } else { "未检测到" }))
Log ("- 电脑 ADB 通信: " + $(if ($online.Count -gt 0) { "设备在线，请检查授权状态和后续 shell 探针" } elseif ($devices -match "(?m)^\S+\s+unauthorized\b") { "设备已枚举，等待电脑端确认授权" } else { "尚未检测到在线设备" }))
Log "- adb_enabled、adbd 状态和 sys.usb 运行态不能单独证明电脑已成功连接车机。"
Log ("- App 权限: " + $(if ($script:adb) { "见上面 dumpsys package 段" } else { "未连接" }))
Log ""
Log ("日志已保存: " + $logFile)

$lines | Set-Content -Path $logFile -Encoding UTF8
Write-Host ""
Write-Host "完成。把日志发我即可继续分析：" -ForegroundColor Green
Write-Host $logFile -ForegroundColor Cyan
