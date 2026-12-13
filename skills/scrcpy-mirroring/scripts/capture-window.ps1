<#
.SYNOPSIS
    Capture the mirroring window to a PNG to prove the picture is live.

.DESCRIPTION
    Finds the window handle by title via EnumWindows (more reliable than
    FindWindow here), then uses PrintWindow with PW_RENDERFULLCONTENT.
    If the window is not found, all visible window titles are listed.

.EXAMPLE
    capture.cmd
.EXAMPLE
    capture.cmd -Title Mi-MIX3 -Out C:\temp\phone.png
#>
[CmdletBinding()]
param(
    [string]$Title = 'Mi-MIX3',
    [string]$Out = '',
    [string]$RepoRoot = ''
)

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

if (-not ('MirrorWin' -as [type])) {
    Add-Type -TypeDefinition @'
using System;
using System.Text;
using System.Collections.Generic;
using System.Runtime.InteropServices;

public class MirrorWin
{
    public delegate bool EnumProc(IntPtr hWnd, IntPtr lParam);

    [DllImport("user32.dll")] public static extern bool EnumWindows(EnumProc cb, IntPtr lParam);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetWindowText(IntPtr hWnd, StringBuilder text, int max);
    [DllImport("user32.dll")] public static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll")] public static extern bool GetWindowRect(IntPtr hWnd, out RECT rect);
    [DllImport("user32.dll")] public static extern bool PrintWindow(IntPtr hWnd, IntPtr hdc, uint flags);

    [StructLayout(LayoutKind.Sequential)]
    public struct RECT { public int Left, Top, Right, Bottom; }

    public static IntPtr Find(string title)
    {
        IntPtr found = IntPtr.Zero;
        EnumWindows(delegate(IntPtr h, IntPtr l)
        {
            StringBuilder sb = new StringBuilder(512);
            GetWindowText(h, sb, 512);
            if (sb.ToString() == title) { found = h; return false; }
            return true;
        }, IntPtr.Zero);
        return found;
    }

    public static List<string> VisibleTitles()
    {
        List<string> res = new List<string>();
        EnumWindows(delegate(IntPtr h, IntPtr l)
        {
            if (!IsWindowVisible(h)) return true;
            StringBuilder sb = new StringBuilder(512);
            GetWindowText(h, sb, 512);
            if (sb.Length > 0) res.Add(sb.ToString());
            return true;
        }, IntPtr.Zero);
        return res;
    }
}
'@
}

function Find-RepoRoot {
    $dir = $PSScriptRoot
    while ($dir) {
        if (Test-Path (Join-Path $dir '.tools\scrcpy')) { return $dir }
        $parent = [System.IO.Path]::GetDirectoryName($dir)
        if (-not $parent -or $parent -eq $dir) { break }
        $dir = $parent
    }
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
    throw 'Repo root not found. Pass -RepoRoot.'
}

if (-not $Out) {
    $root = if ($RepoRoot) { (Resolve-Path -LiteralPath $RepoRoot).Path } else { Find-RepoRoot }
    $tmpDir = Join-Path $root '.tmp'
    New-Item -ItemType Directory -Force -Path $tmpDir | Out-Null
    $Out = Join-Path $tmpDir 'mirror-window.png'
} else {
    $parent = [System.IO.Path]::GetDirectoryName($Out)
    if ($parent) { New-Item -ItemType Directory -Force -Path $parent | Out-Null }
}

$hWnd = [MirrorWin]::Find($Title)
if ($hWnd -eq [IntPtr]::Zero) {
    Write-Host "Window '$Title' not found. Visible windows:"
    [MirrorWin]::VisibleTitles() | ForEach-Object { "  - $_" }
    throw "Window '$Title' does not exist: start scrcpy first, or pass another -Title."
}

$rect = New-Object MirrorWin+RECT
[void][MirrorWin]::GetWindowRect($hWnd, [ref]$rect)
$width = $rect.Right - $rect.Left
$height = $rect.Bottom - $rect.Top
if ($width -le 0 -or $height -le 0) { throw "Invalid window size: ${width}x${height}" }

$bitmap = New-Object System.Drawing.Bitmap($width, $height)
$graphics = [System.Drawing.Graphics]::FromImage($bitmap)
$hdc = $graphics.GetHdc()
try {
    $ok = [MirrorWin]::PrintWindow($hWnd, $hdc, 2)   # 2 = PW_RENDERFULLCONTENT
} finally {
    $graphics.ReleaseHdc($hdc)
    $graphics.Dispose()
}
$bitmap.Save($Out, [System.Drawing.Imaging.ImageFormat]::Png)
$bitmap.Dispose()

"handle   : $hWnd"
"size     : ${width}x${height}"
"printwin : $ok"
"saved    : $Out ($((Get-Item -LiteralPath $Out).Length) bytes)"
if (-not $ok) { Write-Warning 'PrintWindow returned False; fall back to: adb exec-out screencap -p > phone.png' }