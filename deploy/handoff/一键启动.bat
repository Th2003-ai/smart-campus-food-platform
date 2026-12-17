@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Campus Food Platform - Docker One-Click Start
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0start.ps1"
set EXITCODE=%ERRORLEVEL%
echo.
if not "%EXITCODE%"=="0" (
  echo Startup failed. Please check the error above.
) else (
  echo Startup finished. Browser should be open.
)
pause
exit /b %EXITCODE%
