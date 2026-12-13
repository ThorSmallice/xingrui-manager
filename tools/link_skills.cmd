@echo off
rem ---------------------------------------------------------------
rem Re-link XingRui Manager skills into the DSH user skill folder.
rem   <repo>\skills\<name>  ->  %USERPROFILE%\.dsh\skills\<name>
rem Safe to run repeatedly: it removes the old junction and recreates it.
rem Usage: tools\link_skills.cmd
rem ---------------------------------------------------------------
setlocal EnableExtensions
for %%I in ("%~dp0..") do set "ROOT=%%~fI"
set "DST=%USERPROFILE%\.dsh\skills"
set "FAILED=0"

echo [info] source root : %ROOT%\skills
echo [info] link folder : %DST%

if not exist "%DST%" mkdir "%DST%" >nul 2>&1
if not exist "%DST%" (
  echo [error] cannot create "%DST%"
  exit /b 1
)

rem Auto-discovers every skill folder under <repo>\skills (each must contain SKILL.md),
rem so a newly added skill is linked without editing this script.
call :link-all

echo.
if "%FAILED%"=="0" (
  echo [ok] all skill links are ready.
  exit /b 0
)
echo [warn] some skill links failed - see messages above.
exit /b 1

:link-all
for /d %%D in ("%ROOT%\skills\*") do call :link "%%~nxD"
exit /b 0

:link
setlocal EnableExtensions
set "NAME=%~1"
set "SRC=%ROOT%\skills\%NAME%"
set "LNK=%DST%\%NAME%"

if not exist "%SRC%\SKILL.md" (
  echo [skip] source missing: "%SRC%\SKILL.md"
  endlocal & set "FAILED=1" & exit /b 0
)

rem Remove the old junction (a dangling junction is removed as well).
rmdir "%LNK%" >nul 2>&1
if exist "%LNK%" (
  echo [error] "%LNK%" exists and cannot be removed - check it manually
  endlocal & set "FAILED=1" & exit /b 0
)

mklink /J "%LNK%" "%SRC%" >nul
if not exist "%LNK%\SKILL.md" (
  echo [error] mklink failed for "%LNK%"
  endlocal & set "FAILED=1" & exit /b 0
)

echo [ok] %NAME% -^> %SRC%
endlocal & exit /b 0