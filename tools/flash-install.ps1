#Requires -Version 5.1
<#
  星瑞管家 · 一键抢装
  ---------------------------------------------------------------
  车机的 ADB 开关只开约 10 秒。本脚本常驻轮询，一旦探测到设备，
  立刻在窗口内完成：读型号 → 安装 APK → 授权外置卷 → 拉起应用，
  全程打印带倒计时的实时反馈。

  用法（双击 一键抢装.cmd 即可，也可手动传参）：
    .\flash-install.ps1                      # 等设备，装默认 APK
    .\flash-install.ps1 -Ip 192.168.43.6     # 车机走无线 ADB，先 connect
    .\flash-install.ps1 -Apk ..\dist\xingrui-manager-system.apk
    .\flash-install.ps1 -Serial 40f4acc6     # 指定已连接设备（本机测试用）
#>
[CmdletBinding()]
param(
    [string]$Apk = "",
    [string]$Serial = "",
    [string]$Ip = "",
    [int]$Window = 8,
    [int]$TimeoutSec = 1800,
    [switch]$NoPause,
    [switch]$NoAutoConfirm,
    [switch]$AutoConfirmInstall
)

$ErrorActionPreference = 'Continue'
try {
    [Console]::OutputEncoding = [Text.Encoding]::UTF8
    $OutputEncoding = [Text.Encoding]::UTF8
} catch { }

$Root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$AutoConfirm = $AutoConfirmInstall -and -not $NoAutoConfirm
if (-not $Serial -and -not $Ip) {
    Write-Error '请使用 -Serial 精确指定已授权设备，或用 -Ip 指定已授权车机地址。'
    exit 2
}
if (-not $Serial) { $Serial = "${Ip}:5555" }

# adb 默认把 adb.log 写到 %TEMP%，个别机器上会被占用导致 daemon 起不来；改用工程内临时目录
$AdbTmp = Join-Path $Root '.tmp\adbtmp'
New-Item -ItemType Directory -Force -Path $AdbTmp | Out-Null
$env:TMP = $AdbTmp
$env:TEMP = $AdbTmp

function Pause-Exit {
    param([int]$Code)
    if (-not $NoPause) { Read-Host "按回车退出" | Out-Null }
    exit $Code
}

function Find-Adb {
    $cands = @(
        (Join-Path $Root '.tools\sdk\platform-tools\adb.exe'),
        (Join-Path $Root '.tools\pt\platform-tools\adb.exe'),
        (Join-Path $Root '.tools\platform-tools\adb.exe')
    )
    foreach ($c in $cands) { if (Test-Path $c) { return (Resolve-Path $c).Path } }
    $onPath = Get-Command adb -ErrorAction SilentlyContinue
    if ($onPath) { return $onPath.Source }
    return $null
}

function Find-Apk {
    param([string]$explicit)
    if ($explicit) {
        if (Test-Path $explicit) { return (Resolve-Path $explicit).Path }
        Write-Host "  找不到指定 APK：$explicit" -ForegroundColor Red
        Pause-Exit 1
    }
    $configuredVersion = [regex]::Match(
        (Get-Content (Join-Path $Root 'apps/xingrui-manager/build.gradle.kts') -Raw),
        'versionName\s*=\s*"([^"]+)"'
    ).Groups[1].Value
    $names = @()
    if ($configuredVersion) { $names += "xingrui-manager-system-$configuredVersion.apk" }
    $names += @('xingrui-manager-system.apk', 'xingrui-manager.apk')
    foreach ($n in $names) {
        $p = Join-Path $Root "dist\$n"
        if (Test-Path $p) { return (Resolve-Path $p).Path }
    }
    return $null
}

function Ts { return (Get-Date).ToString('HH:mm:ss') }

function Line {
    param([string]$Text, [string]$Color = 'Gray', [switch]$NoNewline)
    $prefix = "[$(Ts)] "
    if ($NoNewline) { Write-Host "$prefix$Text" -ForegroundColor $Color -NoNewline }
    else { Write-Host "$prefix$Text" -ForegroundColor $Color }
}

$adb = Find-Adb
$apkPath = Find-Apk $Apk

if (-not $adb) {
    Write-Host "找不到 adb.exe。请确认 .tools\sdk\platform-tools\adb.exe 存在。" -ForegroundColor Red
    Pause-Exit 1
}
if (-not $apkPath) {
    Write-Host "dist\ 下没有 APK，请先执行：python tools\build.py" -ForegroundColor Red
    Pause-Exit 1
}

$apkName = Split-Path $apkPath -Leaf
$apkSize = [Math]::Round((Get-Item $apkPath).Length / 1KB, 0)

Clear-Host
Write-Host ""
Write-Host "  +==================================================+" -ForegroundColor DarkCyan
Write-Host "  |      星瑞管家 - 一键抢装（ADB 窗口内安装）       |" -ForegroundColor Cyan
Write-Host "  +==================================================+" -ForegroundColor DarkCyan
Write-Host ""
Write-Host "    APK      : $apkName  ($apkSize KB)" -ForegroundColor DarkGray
Write-Host "    adb      : $adb" -ForegroundColor DarkGray
Write-Host "    窗口预算 : ${Window}s（探测到设备后开始倒计时）" -ForegroundColor DarkGray
Write-Host "    等待上限 : ${TimeoutSec}s" -ForegroundColor DarkGray
Write-Host ""

Line "抢装运行中 ...." Cyan
Line "正在等待 ADB 设备连接 ..." Yellow -NoNewline

$sw = [Diagnostics.Stopwatch]::StartNew()
$target = $null
$lastDot = -1
while (-not $target -and $sw.Elapsed.TotalSeconds -lt $TimeoutSec) {
    if ($Ip) { & $adb connect "${Ip}:5555" *> $null }

    $raw = & $adb devices 2>$null
    $dev = @($raw | Select-Object -Skip 1 | Where-Object { $_ -match "^\S+\s+device" })
    $dev = @($dev | Where-Object { ($_ -split '\s+')[0] -eq $Serial })

    if ($dev.Count -eq 1) {
        $target = ($dev[0] -split "\s+")[0].Trim()
        break
    }
    if ($sw.Elapsed.TotalSeconds -lt 1) { Write-Host "." -NoNewline -ForegroundColor DarkYellow }
    elseif (([int]$sw.Elapsed.TotalSeconds) -gt $lastDot) {
        $lastDot = [int]$sw.Elapsed.TotalSeconds
        Write-Host "." -NoNewline -ForegroundColor DarkYellow
    }
    Start-Sleep -Milliseconds 400
}

if (-not $target) {
    Write-Host ""
    Line "等待超时（${TimeoutSec}s），没有探测到任何 ADB 设备。" Red
    Line "检查：数据线 / 车机 ADB 开关 / 是否弹过「允许调试」授权框。" Yellow
    Pause-Exit 2
}

$t0 = Get-Date
$model = (& $adb -s $target shell getprop ro.product.model 2>$null | Out-String).Trim()
$name = (& $adb -s $target shell getprop ro.product.name 2>$null | Out-String).Trim()

$desc = if ($model) { "$target · $model" } else { $target }
$short = if ($name -and $name -ne $model) { " · $name" } else { "" }

Write-Host ""
Line "ADB 设备（$desc$short）已连接（同步倒计时 ${Window}S）" Green
Write-Host ""

function Get-Elapsed { return ((Get-Date) - $t0).TotalSeconds }

function Show-Left {
    $el = Get-Elapsed
    $left = [Math]::Max(0, $Window - [Math]::Floor($el))
    $tag = if ($left -gt 0) { "剩余 ${left}S" } else { "窗口已结束" }
    return ("[+{0:N1}s {1}]" -f $el, $tag)
}

function Run-Adb {
    param([string]$Label, [string[]]$AdbArgs)
    Line "$(Show-Left) 正在执行 adb $Label" Gray
    $out = & $adb @AdbArgs 2>&1 | Out-String
    return $out.Trim()
}

$failed = $false

# ---- 1. 设备型号 -------------------------------------------------------
$r = Run-Adb "shell getprop ro.product.model" @('-s', $target, 'shell', 'getprop', 'ro.product.model')
Line "      设备型号：$r" DarkGray

# ---- 2. 安装 APK -------------------------------------------------------
# 有些 ROM（小米 / 部分车机）会在安装时弹「是否继续安装」，7 秒不点就自动取消。
# 所以安装放在后台 Job 里跑，前台轮询弹窗并自动点确认，保证 10 秒窗口内能过。
Line "$(Show-Left) $apkName 安装中 ..." Cyan
$instJob = Start-Job -ScriptBlock {
    param($adbPath, $serial, $apk)
    & $adbPath -s $serial install -r -g $apk 2>&1
} -ArgumentList $adb, $target, $apkPath

$confirmed = 0
$deadline = (Get-Date).AddSeconds(40)
while ((Get-Job -Id $instJob.Id).State -eq 'Running' -and (Get-Date) -lt $deadline) {
    Start-Sleep -Milliseconds 450
    if (-not $AutoConfirm) { continue }
    $focus = (& $adb -s $target shell "dumpsys window | grep mCurrentFocus" 2>$null | Out-String)
    if ($focus -notmatch 'install|permissioncontroller|securitycenter') { continue }
    & $adb -s $target shell uiautomator dump /sdcard/.xr_ui.xml *> $null
    $xml = (& $adb -s $target shell "cat /sdcard/.xr_ui.xml" 2>$null) -join "`n"
    foreach ($label in @('继续安装', '继续', '安装', '允许', '确定', 'INSTALL', 'Continue', 'OK')) {
        $pat = 'text="' + [regex]::Escape($label) + '"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"'
        if ($xml -match $pat) {
            $cx = [int]((([int]$Matches[1]) + ([int]$Matches[3])) / 2)
            $cy = [int]((([int]$Matches[2]) + ([int]$Matches[4])) / 2)
            & $adb -s $target shell "input tap $cx $cy" *> $null
            Line "      已自动确认安装弹窗：$label" Yellow
            $confirmed++
            break
        }
    }
}
Wait-Job -Id $instJob.Id -Timeout 40 | Out-Null
$install = (Receive-Job -Id $instJob.Id | Out-String).Trim()
Remove-Job -Id $instJob.Id -Force

Line "$(Show-Left) 安装指令发送完成" Cyan

$okInstall = ($install -match '(?m)^\s*Success\s*$') -and ($install -notmatch 'Failure')

if ($okInstall) {
    Line "      安装结果：成功" Green
    $vp = (& $adb -s $target shell "dumpsys package com.xingrui.manager | grep versionName" 2>$null | Out-String).Trim()
    if ($vp) { Line "      $vp" DarkGray }
} else {
    $failed = $true
    Line "      安装结果：失败" Red
    foreach ($l in ($install -split "`r?`n" | Where-Object { $_.Trim() } | Select-Object -First 4)) {
        Write-Host "        $l" -ForegroundColor DarkRed
    }
    if ($install -match 'USER_RESTRICTED') {
        Line "小米/红米：需在 开发者选项 -> USB安装 打开开关后重试" Yellow
    }
    elseif ($install -match 'UPDATE_INCOMPATIBLE') {
        Line "签名不一致：使用与已安装版本相同的签名重新构建；保留原应用及数据" Yellow
    }
    elseif ($install -match 'VERSION_DOWNGRADE') {
        Line "禁止降级：在 apps/xingrui-manager/build.gradle.kts 递增 versionCode 后使用同签名重新构建" Yellow
    }
}

# ---- 3. 外置卷写权限（Android 11+ 才有 MANAGE_EXTERNAL_STORAGE）---------
if ($okInstall) {
    $sdk = (& $adb -s $target shell getprop ro.build.version.sdk 2>$null | Out-String).Trim()
    $sdkInt = 0
    [int]::TryParse($sdk, [ref]$sdkInt) | Out-Null
    if ($sdkInt -ge 30) {
        $r = Run-Adb "shell appops set com.xingrui.manager MANAGE_EXTERNAL_STORAGE allow" `
            @('-s', $target, 'shell', 'appops', 'set', 'com.xingrui.manager', 'MANAGE_EXTERNAL_STORAGE', 'allow')
        Line "      外置卷写权限：$(if ($r) { $r } else { '已提交' })" DarkGray
    }
    else {
        Line "      Android $sdkInt 走 legacy 存储，无需 MANAGE_EXTERNAL_STORAGE" DarkGray
    }

    # ---- 4. 拉起应用 ---------------------------------------------------
    $r = Run-Adb "shell am start -n com.xingrui.manager/.MainActivity" `
        @('-s', $target, 'shell', 'am', 'start', '-n', 'com.xingrui.manager/.MainActivity', '--es', 'page', 'system')
    if ($r -match 'Error') {
        Line "      拉起失败：$r" Red
        Line "      兜底：开机自启 / 桌面图标，或手动执行上面这条 am start" Yellow
    }
    else {
        Line "      应用已拉起（系统页）" Green
    }
}

Write-Host ""
if ($failed) {
    Line "流程结束：安装未完成，请按提示处理后重新运行。" Red
    Write-Host ""
    Pause-Exit 1
}

Line "全部完成。" Green
Write-Host ""
Write-Host "  +--------------------------------------------------+" -ForegroundColor DarkYellow
Write-Host "  |   请立即关闭 adb 开关（车机会自动关，别等）      |" -ForegroundColor Yellow
Write-Host "  +--------------------------------------------------+" -ForegroundColor DarkYellow
Write-Host ""
Write-Host "  下一步：车机上打开 星瑞管家 -> 系统 -> 车机信息采集" -ForegroundColor DarkGray
Write-Host "          插入 U 盘，点「开始采集到 U 盘」" -ForegroundColor DarkGray
Write-Host ""
Pause-Exit 0
