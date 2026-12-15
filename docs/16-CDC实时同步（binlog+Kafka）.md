# CDC 实时同步（MySQL binlog → Debezium → Kafka → ES）

> 方案三落地：不靠 60 秒轮询，数据库一改，1~2 秒内 ES 就更新。
> 实现位置：`backend/src/main/java/com/campus/delivery/modules/search/cdc/`

## 1. 架构

```
MySQL binlog
   │  (ROW 格式)
   ▼
Debezium Engine（嵌入式，随 Spring Boot 启动）
   │  解析出 {table, op, id}
   ├──────────────► CdcIndexService → EsSyncService → ES（主链路，保证实时）
   │
   └──► Kafka topic: campus.cdc（事件分发，可选消费）
```

设计要点：

- 事件只带 **表名、操作类型、主键**，不带整行数据；
- 消费逻辑按主键回 MySQL 查最新数据再写 ES，避免 binlog 旧值/字段缺失；
- ES 同步不依赖 Kafka 可用性：Kafka 挂了仍能实时写 ES；
- 事件同时投递 Kafka，供其他系统/扩展消费，演示时可查看 topic 消息。

## 2. 代码文件

| 文件 | 作用 |
|---|---|
| `cdc/CdcProperties.java` | `campus.cdc.*` 配置 |
| `cdc/CdcEvent.java` | 事件体：table / op / id |
| `cdc/MysqlCdcService.java` | 启动 Debezium Engine，解析 binlog 事件 |
| `cdc/CdcIndexService.java` | 按表分发：dish / shop / knowledge_base |
| `cdc/CdcKafkaConsumer.java` | 可选的 Kafka 消费者（默认不启用监听，见第 4 节） |
| `search/service/EsSyncService.java` | 按主键写/删 ES 文档 |
| `application-dev.yml` | CDC 开关与连接配置 |

## 3. 前置条件

### 3.1 MySQL 开启 binlog

```sql
SHOW VARIABLES WHERE Variable_name IN
  ('log_bin','binlog_format','binlog_row_image','server_id');
```

要求：

```
log_bin = ON
binlog_format = ROW
binlog_row_image = FULL
server_id = 1
```

### 3.2 创建 CDC 账号

```sql
CREATE USER IF NOT EXISTS 'cdc'@'%'
  IDENTIFIED WITH mysql_native_password BY 'Cdc@Campus2026';
GRANT SELECT, RELOAD, SHOW DATABASES,
      REPLICATION SLAVE, REPLICATION CLIENT ON *.* TO 'cdc'@'%';
FLUSH PRIVILEGES;
```

### 3.3 Kafka

本机 Kafka 目录：`D:\SE\kafka\kafka_2.13-4.1.2`。

Windows 的 `kafka-server-start.bat` 依赖 `wmic`，Win11 默认没有，会启动失败。
直接跑 Java 主类即可：

```powershell
$k = "D:\SE\kafka\kafka_2.13-4.1.2"
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"

# 第一次需要格式化 KRaft 存储（只执行一次）
java -cp "$k\libs\*" kafka.tools.StorageTool format --standalone `
  -t (New-Guid).Guid -c "$k\config\server.properties"

# 启动
java -cp "$k\libs\*" kafka.Kafka "$k\config\server.properties"
```

验证：

```powershell
Get-NetTCPConnection -LocalPort 9092 -State Listen
```

Topic `campus.cdc` 由生产者首次发送时自动创建（broker 默认 `auto.create.topics.enable=true`）。

## 4. 配置

`application-dev.yml`：

```yaml
campus:
  cdc:
    enabled: true
    host: localhost
    port: 3306
    database: campus_ai_delivery
    user: cdc
    password: Cdc@Campus2026
    server-id: 184054
    topic: campus.cdc
    via-kafka: true
```

环境变量可覆盖：

| 变量 | 默认 |
|---|---|
| `CAMPUS_CDC_ENABLED` | `true` |
| `CAMPUS_CDC_VIA_KAFKA` | `true` |
| `CAMPUS_CDC_TOPIC` | `campus.cdc` |
| `CAMPUS_CDC_SERVER_ID` | `184054` |

> Kafka 只负责事件分发；即使 Kafka 没启动，CDC 仍会把变更实时写入 ES。
> `spring.kafka.listener.auto-startup` 默认跟随 `CAMPUS_MQ_KAFKA_ENABLED`，
> 因此 `CdcKafkaConsumer` 默认不启动；需要演示 Kafka 消费时设置 `CAMPUS_MQ_KAFKA_ENABLED=true`。

## 5. 启动与验证

1. 启动 MySQL、Redis、Elasticsearch、Kafka
2. 启动后端，日志出现：

```
CDC 已启动: localhost:3306/campus_ai_delivery → Kafka topic=campus.cdc
Connected to binlog at localhost:3306 ...
```

3. 改一条菜品（直接改库，不经过后端）：

```sql
UPDATE dish SET dish_name='肉夹馍CDC验证', update_time=NOW()
WHERE id='DI000000000000000000000000000143';
```

4. 1~2 秒后查 ES：

```powershell
curl.exe "http://127.0.0.1:9200/campus_dish/_doc/DI000000000000000000000000000143"
```

应看到 `dishName` 已变成新名字，日志同时出现：

```
CDC 收到 binlog: table=dish, op=u, id=DI...
CDC 实时同步: table=dish, op=u, id=DI...
```

5. 逻辑删除测试：

```sql
UPDATE dish SET deleted=1 WHERE id='DI000000000000000000000000000143';
```

ES 文档应被移除；恢复 `deleted=0` 后重新出现。

## 6. 与定时同步的关系

| 机制 | 延迟 | 作用 |
|---|---|---|
| CDC | 1~2 秒 | 主通道，写库即同步 |
| 定时增量 | ≤60 秒 | CDC 故障/关闭时的兜底 |
| 启动全量 | 启动时 | 索引为空时重建 |
| 手动全量 | 手动 | 修数据/演示 |

CDC 关闭：`CAMPUS_CDC_ENABLED=false`，自动回退定时同步。

## 7. 注意事项

- `backend/data/cdc-offsets.dat`、`cdc-schema-history.dat` 是 Debezium 的位点与表结构历史，**不要提交**；
- 删除 `cdc-offsets.dat` 后重启会重新做一次全量快照；
- 表结构变更（加字段）Debezium 会自动记录 schema history，不需要重配；
- Kafka 不可用时，事件仍会直写 ES，但 `campus.cdc` 不再有新消息；
- 生产环境建议把 Debezium 拆成独立服务（Debezium Server / Kafka Connect），避免和业务进程同生命周期。

## 8. 答辩口径

> “实时同步用 CDC：Debezium 读 MySQL binlog，解析出表名、操作和主键，消费者按主键回表写 ES；事件同时投递 Kafka 做解耦，Kafka 挂掉也不影响主链路。实测改库后 1~2 秒 ES 就能搜到，逻辑删除也会同步移除文档。定时增量保留作为兜底。”
