@echo off
chcp 936 >nul
setlocal enabledelayedexpansion
rem ============================================================
rem  全量备份 + 记录 binlog 位点
rem  用法：双击运行，或命令行执行 backup-full.bat
rem  产物：backup\full_时间戳.sql，并打印当前 binlog 位点
rem  说明：--single-transaction 保证 InnoDB 一致性快照且不锁表
rem        --source-data=2 把 binlog 位点写进备份文件（MySQL 8.0.26+）
rem ============================================================

set DB=campus_ai_delivery
set DBUSER=root
set DBPWD=Campus@123456
set MYSQLBIN=C:\Program Files\MySQL\MySQL Server 8.0\bin
set OUTDIR=%~dp0backup

if not exist "%OUTDIR%" mkdir "%OUTDIR%"

for /f %%i in ('powershell -NoProfile -Command "Get-Date -Format yyyyMMdd_HHmmss"') do set TS=%%i

echo [1/2] 当前 binlog 位点：
"%MYSQLBIN%\mysql.exe" -u%DBUSER% -p%DBPWD% -e "show master status;" 2>nul

echo [2/2] 正在备份数据库 %DB% ...
"%MYSQLBIN%\mysqldump.exe" -u%DBUSER% -p%DBPWD% --single-transaction --source-data=2 --routines --triggers --databases %DB% --result-file="%OUTDIR%\full_!TS!.sql" 2>nul

if exist "%OUTDIR%\full_!TS!.sql" (
  echo 备份完成：%OUTDIR%\full_!TS!.sql
) else (
  echo 备份失败，请检查 mysql 账号密码与路径
)
if /i not "%NO_PAUSE%"=="1" pause
