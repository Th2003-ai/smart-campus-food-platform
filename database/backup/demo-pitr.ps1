# 按位点恢复演练：在隔离库 pitr_demo 上完成，全程不影响 campus_ai_delivery
$ErrorActionPreference = "Continue"
$BIN = "C:\Program Files\MySQL\MySQL Server 8.0\bin"
$MYSQL = Join-Path $BIN "mysql.exe"
$DUMP = Join-Path $BIN "mysqldump.exe"
$LOGBIN = Join-Path $BIN "mysqlbinlog.exe"
$PW = "Campus@123456"
$WORK = Join-Path $env:TEMP "pitr_demo"
New-Item -ItemType Directory -Force -Path $WORK | Out-Null

function Q($sql) { return (& $MYSQL -uroot "-p$PW" -N -B -e $sql 2>$null) }

Q "DROP DATABASE IF EXISTS pitr_demo; CREATE DATABASE pitr_demo DEFAULT CHARSET utf8mb4;" | Out-Null
Q "CREATE TABLE pitr_demo.t_order(id INT PRIMARY KEY, amount DECIMAL(10,2)); INSERT INTO pitr_demo.t_order VALUES (1,10.00),(2,20.00);" | Out-Null
Write-Host "[1] 初始数据 2 行"

Q "FLUSH BINARY LOGS;" | Out-Null
$cols = (((Q "SHOW MASTER STATUS;") -join "`n") -split "`t")
$binlogFile = $cols[0]
$dumpPos = $cols[1]
Write-Host "[2] 全量备份，位点 $dumpPos，binlog $binlogFile"
& $DUMP -uroot "-p$PW" --single-transaction --source-data=2 --databases pitr_demo "--result-file=$WORK\full.sql" 2>$null

Q "INSERT INTO pitr_demo.t_order VALUES (3,30.00);" | Out-Null
$posBeforeDelete = (((Q "SHOW MASTER STATUS;") -join "`n") -split "`t")[1]
Write-Host "[3] 备份后又新增 1 行，误操作前位点 $posBeforeDelete"

Q "DELETE FROM pitr_demo.t_order;" | Out-Null
Write-Host "[4] 模拟误操作：整表被删，当前 $(Q 'SELECT COUNT(*) FROM pitr_demo.t_order;') 行"

Q "DROP DATABASE pitr_demo;" | Out-Null
& $MYSQL -uroot "-p$PW" -e "source $WORK/full.sql" 2>$null
Write-Host "[5] 导入全量备份后 $(Q 'SELECT COUNT(*) FROM pitr_demo.t_order;') 行"

& $LOGBIN --read-from-remote-server --host=127.0.0.1 --port=3306 -uroot "-p$PW" `
    "--start-position=$dumpPos" "--stop-position=$posBeforeDelete" --database=pitr_demo `
    $binlogFile "--result-file=$WORK\incr.sql" 2>$null
& $MYSQL -uroot "-p$PW" -e "source $WORK/incr.sql" 2>$null
$detail = (Q "SELECT GROUP_CONCAT(CONCAT(id,':',amount) ORDER BY id) FROM pitr_demo.t_order;") -join ""
Write-Host "[6] 回放 binlog 到误操作之前，数据恢复到 $(Q 'SELECT COUNT(*) FROM pitr_demo.t_order;') 行：$detail"

Q "DROP DATABASE IF EXISTS pitr_demo;" | Out-Null
Write-Host "演练结束，临时库已清理"
