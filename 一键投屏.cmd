@echo off
setlocal
chcp 65001 >nul
title XingRui Manager - Phone Mirroring

rem One-click launcher for skills\scrcpy-mirroring (phone to PC mirroring).
rem Double-click friendly: keeps the window open on failure so the error is visible.
rem
rem   %~nx0            start mirroring, reuse a healthy session
rem   %~nx0 -Restart   close the current session and open a fresh one
rem   %~nx0 -Diag      print adb / USB / scrcpy diagnostics and exit
rem
rem Keep this file ASCII-only. cmd.exe mis-parses UTF-8 batch files once the
rem byte count and the character count diverge; Chinese help lives in
rem help-zh.txt and is printed with type.

set "HERE=%~dp0"
set "MIRROR=%HERE%skills\scrcpy-mirroring\scripts\mirror.cmd"
set "HELP=%HERE%skills\scrcpy-mirroring\scripts\help-zh.txt"

if not exist "%MIRROR%" (
    echo [ERROR] mirror script not found:
    echo         %MIRROR%
    echo.
    echo Make sure this .cmd sits in the xingrui-manager repo root.
    pause
    exit /b 1
)

rem Keep adb's daemon log inside the repo. Some Windows setups deny
rem %TEMP%\adb.log, and then the adb daemon dies with "cannot open adb.log:
rem Permission denied" before it can see the phone at all. mirror.ps1 repeats
rem this on its own; doing it here also helps anything else this window runs.
if not exist "%HERE%.tmp\adb-temp" mkdir "%HERE%.tmp\adb-temp" >nul 2>nul
set "TEMP=%HERE%.tmp\adb-temp"
set "TMP=%HERE%.tmp\adb-temp"

call "%MIRROR%" %*
set "RC=%errorlevel%"

if "%RC%"=="0" exit /b 0

if "%RC%"=="3" (
    echo.
    echo Phone mirroring is already running - switch to that window.
    echo Add -Restart to close it and open a fresh one.
    ping -n 4 127.0.0.1 >nul
    exit /b 0
)

echo.
echo [exit %RC%] Phone mirroring failed to start.
echo.
if exist "%HELP%" (
    type "%HELP%"
) else (
    echo Check the phone: USB debugging on, Allow the USB debugging prompt,
    echo unlock the screen, set USB mode to File transfer.
    echo Check the PC: another cable, a direct rear USB port, no hub.
)
echo.
pause
exit /b %RC%
