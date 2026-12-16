@echo off
chcp 936 >nul
rem 在隔离库 pitr_demo 上演练「误删 -> 全量恢复 -> binlog 回放」，不碰业务库
powershell -ExecutionPolicy Bypass -File "%~dp0demo-pitr.ps1"
pause
