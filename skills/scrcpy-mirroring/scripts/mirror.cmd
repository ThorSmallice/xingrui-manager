@echo off
rem Thin wrapper: runs mirror.ps1 regardless of PowerShell execution policy.
rem Usage: mirror.cmd [-Serial <serial>] [-Title <name>] [-MaxSize <px>] [-NoStayAwake]
rem                    [-Restart] [-Diag] [-WithAudio] [-RepoRoot <path>]
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0mirror.ps1" %*
set "RC=%ERRORLEVEL%"
endlocal & exit /b %RC%
