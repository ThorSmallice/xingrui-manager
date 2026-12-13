@echo off
setlocal
chcp 65001 >nul
title StarRui Manager - Flash Install
set "PS1=%~dp0flash-install.ps1"

where pwsh >nul 2>nul
if %errorlevel%==0 (
    pwsh -NoProfile -NoLogo -ExecutionPolicy Bypass -File "%PS1%" %*
    goto :done
)
where powershell >nul 2>nul
if %errorlevel%==0 (
    powershell -NoProfile -NoLogo -ExecutionPolicy Bypass -File "%PS1%" %*
    goto :done
)
echo [ERROR] Neither pwsh nor powershell was found.
pause
exit /b 1

:done
set "RC=%errorlevel%"
if not "%RC%"=="0" echo [exit %RC%]
exit /b %RC%
