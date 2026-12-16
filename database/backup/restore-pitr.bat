@echo off
chcp 936 >nul
rem 按位点恢复：restore-pitr.bat 全量.sql 结束位点 [库名]
powershell -ExecutionPolicy Bypass -File "%~dp0restore-pitr.ps1" -DumpFile "%~1" -StopPos %~2 -Database "%~3"
if /i not "%NO_PAUSE%"=="1" pause
