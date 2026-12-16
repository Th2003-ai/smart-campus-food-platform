# 按位点恢复：导入全量备份，再回放 binlog 到指定位置之前
# 用法：restore-pitr.bat 全量.sql 结束位点 [库名]
param(
    [Parameter(Mandatory = $true)][string]$DumpFile,
    [Parameter(Mandatory = $true)][long]$StopPos,
    [string]$Database = "campus_ai_delivery"
)
$ErrorActionPreference = "Continue"
$BIN = "C:\Program Files\MySQL\MySQL Server 8.0\bin"
$MYSQL = Join-Path $BIN "mysql.exe"
$LOGBIN = Join-Path $BIN "mysqlbinlog.exe"
$PW = "Campus@123456"
$TmpInc = Join-Path $env:TEMP ("incr_" + (Get-Random) + ".sql")

if (-not (Test-Path $DumpFile)) {
    Write-Host "备份文件不存在：$DumpFile"
    exit 1
}

# 从备份文件头部的 CHANGE MASTER 注释里读出 binlog 文件名与起始位点
$head = Get-Content $DumpFile -TotalCount 40 -Encoding UTF8
$line = ($head | Select-String -Pattern "MASTER_LOG_FILE" | Select-Object -First 1).Line
if (-not $line) {
    Write-Host "备份文件中未找到位点信息，请确认备份时使用了 --source-data=2"
    exit 1
}
$m = [regex]::Match($line, "MASTER_LOG_FILE='([^']+)'.*MASTER_LOG_POS=(\d+)")
if (-not $m.Success) {
    Write-Host "位点解析失败，原始行：$line"
    exit 1
}
$LogFile = $m.Groups[1].Value
$StartPos = [long]$m.Groups[2].Value
Write-Host "binlog 文件：$LogFile    起始位点：$StartPos    结束位点：$StopPos"

Write-Host "[1/3] 导入全量备份 $DumpFile"
& $MYSQL -uroot "-p$PW" -e "source $DumpFile" 2>$null
if ($LASTEXITCODE -ne 0) { Write-Host "导入全量备份失败"; exit 1 }

Write-Host "[2/3] 导出增量：$StartPos -> $StopPos"
& $LOGBIN --read-from-remote-server --host=127.0.0.1 --port=3306 -uroot "-p$PW" `
    "--start-position=$StartPos" "--stop-position=$StopPos" "--database=$Database" `
    $LogFile "--result-file=$TmpInc" 2>$null
if ($LASTEXITCODE -ne 0) { Write-Host "导出增量失败"; exit 1 }

Write-Host "[3/3] 回放增量"
& $MYSQL -uroot "-p$PW" -e "source $TmpInc" 2>$null
if ($LASTEXITCODE -ne 0) { Write-Host "回放失败"; exit 1 }

Remove-Item $TmpInc -ErrorAction SilentlyContinue
Write-Host "恢复完成，请核对数据"
