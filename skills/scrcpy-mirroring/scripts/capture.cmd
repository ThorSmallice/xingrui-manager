@echo off
rem Thin wrapper: runs capture-window.ps1 regardless of PowerShell execution policy.
rem Usage: capture.cmd [-Title <name>] [-Out <png path>]
setlocal
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0capture-window.ps1" %*
set "RC=%ERRORLEVEL%"
endlocal & exit /b %RC%