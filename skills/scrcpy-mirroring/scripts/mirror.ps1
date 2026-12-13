<#
.SYNOPSIS
    Start phone mirroring (scrcpy) for the XingRui Manager project.

.DESCRIPTION
    - Locates the repo root (contains .tools\scrcpy) from the script path,
      also works when invoked through the DSH skill junction.
    - Points TEMP/TMP at <repo>\.tmp\adb-temp: the adb daemon opens
      %TEMP%\adb.log while starting and dies with "cannot open ...adb.log:
      Permission denied" when the user temp folder is locked down, which
      stops the adb server before any device can be reached.
    - Pins $env:ADB to the repo SDK adb.exe so two adb versions do not fight
      over the adb server.
    - Starts the adb server, retries once after kill-server, and reports the
      real adb error instead of a generic failure.
    - Picks a device: prefers the USB serial (no ':'), else the first one.
    - Waits up to 15s for an "unauthorized" device while the user taps Allow.
    - Reuses an existing scrcpy window when the phone is still connected
      (exit 3); closes a stale window before starting (or on -Restart).
      Nothing is closed when no device is reachable.
    - Launches scrcpy with --opt=value tokens (window titles must not contain
      spaces) and writes logs to <repo>\.tmp\.
    - Waits 6s, then verifies the process is still alive and prints the log head.

    Exit codes: 0 = started, 1 = failed, 3 = already running.

.EXAMPLE
    mirror.cmd
.EXAMPLE
    mirror.cmd -Serial 192.168.0.114:5555 -MaxSize 1080
.EXAMPLE
    mirror.cmd -Title Phone -NoStayAwake
.EXAMPLE
    mirror.cmd -Diag
#>
[CmdletBinding()]
param(
    [string]$Serial = '',
    [string]$Title = 'Mi-MIX3',
    [int]$MaxSize = 0,
    [switch]$NoStayAwake,
    [string]$RepoRoot = '',
    [switch]$Restart,
    [switch]$Diag,
    [switch]$WithAudio
)

$ErrorActionPreference = 'Stop'

function Find-RepoRoot {
    $dir = $PSScriptRoot
    while ($dir) {
        if (Test-Path (Join-Path $dir '.tools\scrcpy')) { return $dir }
        $parent = [System.IO.Path]::GetDirectoryName($dir)
        if (-not $parent -or $parent -eq $dir) { break }
        $dir = $parent
    }
    # Invoked through %USERPROFILE%\.dsh\skills\<name> junction: resolve the target.
    try {
        $skillDir = [System.IO.Path]::GetDirectoryName($PSScriptRoot)
        $target = (Get-Item -LiteralPath $skillDir -Force).Target | Select-Object -First 1
        if ($target) {
            $cand = [System.IO.Path]::GetDirectoryName(([System.IO.Path]::GetDirectoryName($target)))
            if ($cand -and (Test-Path (Join-Path $cand '.tools\scrcpy'))) { return $cand }
        }
    } catch { }
    foreach ($cand in @($env:XRM_ROOT, 'C:\project\xingrui-manager')) {
        if ($cand -and (Test-Path (Join-Path $cand '.tools\scrcpy'))) { return $cand }
    }
    throw 'Repo root not found (needs .tools\scrcpy). Pass -RepoRoot or set $env:XRM_ROOT.'
}

$root = if ($RepoRoot) { (Resolve-Path -LiteralPath $RepoRoot).Path } else { Find-RepoRoot }
$scrcpyDir = Join-Path $root '.tools\scrcpy\scrcpy-win64-v5.0.1'
$scrcpyExe = Join-Path $scrcpyDir 'scrcpy.exe'
$adb = Join-Path $root '.tools\sdk\platform-tools\adb.exe'

if (-not (Test-Path -LiteralPath $scrcpyExe)) { throw "scrcpy not found: $scrcpyExe" }
if (-not (Test-Path -LiteralPath $adb)) { throw "adb not found: $adb" }

$tmpDir = Join-Path $root '.tmp'
$adbTemp = Join-Path $tmpDir 'adb-temp'
New-Item -ItemType Directory -Force -Path $adbTemp | Out-Null

# The adb daemon dies when it cannot create its log file in %TEMP%.
# Keep adb (and scrcpy, which inherits this) on a repo-local temp folder.
$env:TEMP = $adbTemp
$env:TMP = $adbTemp
$env:ADB = $adb

$serverLog = Join-Path $tmpDir 'adb-server.log'

# Do NOT start adb through Start-Process -Wait: on a cold start the client
# spawns the adb daemon and -Wait then blocks until that daemon exits (it
# never does), so the script would hang before scrcpy is launched.
# A direct call returns as soon as the client is done; the daemon redirects
# its own stdio to adb.log, so the captured pipe closes normally.
function Invoke-Adb {
    param([string[]]$Arguments = @())
    $prev = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $raw = @()
    $code = 1
    try {
        $raw = @(& $adb @Arguments 2>&1)
        if ($null -ne $LASTEXITCODE) { $code = [int]$LASTEXITCODE }
    } catch {
        $raw = @($_.Exception.Message)
        $code = 1
    } finally {
        $ErrorActionPreference = $prev
    }
    $lines = @($raw | Where-Object { $null -ne $_ } | ForEach-Object { [string]$_ })
    [pscustomobject]@{ ExitCode = $code; Lines = $lines }
}

function Get-DeviceSets {
    $r = Invoke-Adb @('devices', '-l')
    $list = @()
    foreach ($row in ($r.Lines | Select-Object -Skip 1)) {
        if ($row -notmatch '\S') { continue }
        $parts = @(($row -split '\s+') | Where-Object { $_ })
        if ($parts.Count -lt 2) { continue }
        $model = ''
        foreach ($p in $parts) { if ($p -like 'model:*') { $model = $p.Substring(6) } }
        $list += [pscustomobject]@{ Serial = $parts[0]; State = $parts[1]; Model = $model }
    }
    $ok = @($list | Where-Object { $_.State -eq 'device' })
    [pscustomobject]@{
        ExitCode     = $r.ExitCode
        Lines        = $r.Lines
        All          = $list
        Ok           = $ok
        Serial       = @($ok | ForEach-Object { $_.Serial })
        Unauthorized = @($list | Where-Object { $_.State -eq 'unauthorized' } | ForEach-Object { $_.Serial })
        Offline      = @($list | Where-Object { $_.State -eq 'offline' } | ForEach-Object { $_.Serial })
    }
}

function Show-Diag {
    $d = Get-DeviceSets
    "repo root      : $root"
    "adb            : $adb"
    "scrcpy         : $scrcpyExe"
    "TEMP           : $env:TEMP"
    "adb.log path   : $(Join-Path $env:TEMP 'adb.log') (exists: $(Test-Path (Join-Path $env:TEMP 'adb.log')))"
    "adb version    : $((Invoke-Adb @('version')).Lines -join ' ')"
    ''
    '--- adb devices -l ---'
    if ($d.All) {
        $d.All | Format-Table Serial, State, Model -AutoSize | Out-String | Write-Host
    } else {
        '(no devices)'
    }
    if ($d.Lines) { '--- adb raw output ---'; $d.Lines | Write-Host }
    '--- adb server log ---'
    $srv = @(Get-Content -LiteralPath $serverLog -ErrorAction SilentlyContinue | Select-Object -Last 5)
    if ($srv) { $srv | Write-Host } else { '(empty)' }
    '--- scrcpy processes ---'
    $procs = @(Get-Process -Name scrcpy -ErrorAction SilentlyContinue)
    if ($procs) {
        $procs | Select-Object Id, Responding, MainWindowTitle | Format-Table -AutoSize | Out-String | Write-Host
    } else {
        '(none)'
    }
    '--- Android USB devices ---'
    Get-PnpDevice -ErrorAction SilentlyContinue |
        Where-Object { $_.InstanceId -match 'VID_18D1|VID_2717' -or $_.FriendlyName -match 'ADB|Android|MIX' } |
        Select-Object Status, Class, FriendlyName | Format-Table -AutoSize | Out-String | Write-Host
}

if ($Diag) {
    try { Show-Diag } catch { Write-Host "ERROR: $($_.Exception.Message)"; exit 1 }
    exit 0
}

try {
    # --- adb server ---------------------------------------------------------
    $server = Invoke-Adb @('start-server')
    if ($server.ExitCode -ne 0) {
        Invoke-Adb @('kill-server') | Out-Null
        Start-Sleep -Milliseconds 800
        $server = Invoke-Adb @('start-server')
    }
    Set-Content -LiteralPath $serverLog -Value $server.Lines -Encoding UTF8 -ErrorAction SilentlyContinue
    if ($server.ExitCode -ne 0) {
        $detail = (@($server.Lines) -join ' / ')
        throw "adb server failed to start (exit=$($server.ExitCode)): $detail"
    }

    # --- device -------------------------------------------------------------
    $d = Get-DeviceSets

    # USB enumeration right after plugging in takes a moment: retry a few times.
    for ($i = 0; $i -lt 3 -and $d.Serial.Count -eq 0 -and $d.Unauthorized.Count -eq 0 -and $d.Offline.Count -eq 0; $i++) {
        Start-Sleep -Milliseconds 1500
        $d = Get-DeviceSets
    }

    # "unauthorized" clears as soon as the user taps Allow on the phone.
    if ($d.Serial.Count -eq 0 -and $d.Unauthorized.Count -gt 0) {
        'Waiting for the phone to allow USB debugging (tap Allow, up to 15s)...'
        for ($i = 0; $i -lt 10 -and $d.Serial.Count -eq 0 -and $d.Unauthorized.Count -gt 0; $i++) {
            Start-Sleep -Milliseconds 1500
            $d = Get-DeviceSets
        }
    }

    if (-not $Serial) {
        $usb = @($d.Serial | Where-Object { $_ -notmatch ':' })
        $Serial = if ($usb.Count -gt 0) { $usb[0] } elseif ($d.Serial.Count -gt 0) { $d.Serial[0] } else { '' }
    }

    if ($d.Serial.Count -eq 0) {
        if ($d.Unauthorized.Count -gt 0) {
            throw "Device(s) unauthorized: $($d.Unauthorized -join ', ') -- tap Allow on the USB debugging prompt on the phone; if no prompt appears, check the notification shade or unlock the screen."
        }
        if ($d.Offline.Count -gt 0) {
            throw "Device(s) offline: $($d.Offline -join ', ') -- replug the USB cable; if it stays offline run 'adb kill-server' or reboot the phone."
        }
        $errText = (@($d.Lines | Where-Object { $_ -notmatch 'devices attached|^\s*$' }) -join ' ').Trim()
        if ($errText) { throw "No device in state=device. adb said: $errText" }
        throw 'No device in state=device. Plug the cable and enable USB debugging.'
    }
    if ($d.Serial -notcontains $Serial) {
        throw "Serial '$Serial' is not connected. Connected: $($d.Serial -join ', ')"
    }

    # --- existing session ---------------------------------------------------
    # Only touched once a device is known to be reachable, so a stale window
    # is never closed when the phone is simply unplugged.
    $running = @(Get-Process -Name scrcpy -ErrorAction SilentlyContinue)
    if ($running.Count -gt 0) {
        if (-not $Restart) {
            'Phone mirroring is already running - switch to that window:'
            $running | Select-Object Id, MainWindowTitle | Format-Table -AutoSize | Out-String | Write-Host
            'Pass -Restart to close it and open a fresh window.'
            exit 3
        }
        "Closing current scrcpy process(es): $($running.Id -join ', ')"
        $running | Stop-Process -Force -ErrorAction SilentlyContinue
        Start-Sleep -Milliseconds 600
    }

    # --- scrcpy -------------------------------------------------------------
    $argList = @("--serial=$Serial", "--window-title=$Title")
    if (-not $NoStayAwake) { $argList += '--stay-awake' }
    if (-not $WithAudio) { $argList += '--no-audio' }
    if ($MaxSize -gt 0) { $argList += "--max-size=$MaxSize" }

    $outLog = Join-Path $tmpDir 'scrcpy.out.log'
    $errLog = Join-Path $tmpDir 'scrcpy.err.log'

    $proc = Start-Process -FilePath $scrcpyExe -ArgumentList $argList -WorkingDirectory $scrcpyDir `
        -RedirectStandardOutput $outLog -RedirectStandardError $errLog -PassThru

    Start-Sleep -Seconds 6

    if ($proc.HasExited) {
        '--- stderr ---'
        Get-Content -LiteralPath $errLog -Tail 20 -ErrorAction SilentlyContinue | Write-Host
        throw "scrcpy exited immediately (exit=$($proc.ExitCode))"
    }

    "serial   : $Serial"
    "devices  : $($d.Serial -join ', ')"
    "pid      : $($proc.Id)"
    "window   : $Title"
    "stdout   : $outLog"
    "stderr   : $errLog"
    '--- scrcpy log (head) ---'
    Get-Content -LiteralPath $outLog -ErrorAction SilentlyContinue | Select-Object -First 12
    exit 0
} catch {
    Write-Host "ERROR: $($_.Exception.Message)"
    exit 1
}
