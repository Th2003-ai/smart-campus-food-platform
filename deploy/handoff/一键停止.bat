@echo off
chcp 65001 >nul
cd /d "%~dp0"
title Campus Food Platform - Stop
docker compose down
echo.
echo Stopped. Data volumes are kept.
pause
