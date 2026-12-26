@echo off
setlocal
cd /d "%~dp0"
set "NODE=%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\node\bin\node.exe"
if not exist "%NODE%" set "NODE=node.exe"
curl.exe --noproxy "*" -fsS --max-time 2 http://127.0.0.1:18080/ 2>nul | findstr /c:"X-Flow" >nul
if not errorlevel 1 goto browser
powershell.exe -NoProfile -Command "Start-Process -WindowStyle Hidden -FilePath $env:NODE -ArgumentList 'manager.cjs' -WorkingDirectory (Get-Location).Path"
for /l %%i in (1,1,8) do (
  powershell.exe -NoProfile -Command "Start-Sleep -Milliseconds 350"
  curl.exe --noproxy "*" -fsS --max-time 2 http://127.0.0.1:18080/ 2>nul | findstr /c:"X-Flow" >nul
  if not errorlevel 1 goto browser
)
echo Unable to start FlowTV. Check Node.js and port 18080.
pause
exit /b 1
:browser
if /i not "%~1"=="check" start "" "http://127.0.0.1:18080/"
exit /b 0
