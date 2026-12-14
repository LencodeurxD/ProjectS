@echo off
setlocal
cd /d "%~dp0"
powershell.exe -NoProfile -ExecutionPolicy Bypass -File "%~dp0scripts\publish_github.ps1"
set "exitCode=%ERRORLEVEL%"
echo.
if not "%exitCode%"=="0" echo Publication non terminée. Lis le message ci-dessus.
if "%exitCode%"=="0" echo Publication terminée.
pause
exit /b %exitCode%
