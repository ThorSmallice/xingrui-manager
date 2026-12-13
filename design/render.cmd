@echo off
setlocal
set EDGE=C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe
set ROOT=%~dp0
set OUT=%ROOT%preview
set PROFILE=%ROOT%..\.edge-profile
if not exist "%OUT%" mkdir "%OUT%"

for %%F in (01-home 02-files 03-apk 04-hotspot 05-transfer) do (
  if exist "%ROOT%%%F.html" (
    echo Rendering %%F ...
    "%EDGE%" --headless=new --no-sandbox --disable-gpu --hide-scrollbars --no-first-run ^
      --no-default-browser-check --disable-crash-reporter --user-data-dir="%PROFILE%" ^
      --force-device-scale-factor=1 --window-size=1920,1080 ^
      --screenshot="%OUT%\%%F.png" --virtual-time-budget=4000 ^
      "file:///%ROOT:\=/%"%%F.html
  )
)
echo Done.
