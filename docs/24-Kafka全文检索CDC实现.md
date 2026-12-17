# Kafka 全文检索 CDC 实现说明

## 1. 总体链路

```text
MySQL binlog (ROW)
  → Debezium Engine (backend1)
  → Kafka topic: campus.cdc (key=业务主键 id，3 分区)
  → CdcKafkaConsumer (group=campus-cdc-es，3 并发消费)
  → CdcIndexService
  → 按主键回查 MySQL 最新数据 / 判断删除
  → Elasticsearch（IK: 写入 ik_max_word，查询 ik_smart）
  ↘ Kafka 不可用或发送失败 → 进程内直接写 ES 兜底
```

只监听三张检索表：`dish`、`shop`、`knowledge_base`。

## 2. 关键代码

| 文件 | 作用 |
|---|---|
| `modules/search/cdc/MysqlCdcService.java` | Debezium 回调；解析 table/op/id；Kafka 主路径 + 直写 ES 兜底 |
| `modules/search/cdc/CdcKafkaConsumer.java` | Kafka 消费；手动 ACK；3 次重试；死信 topic |
| `modules/search/cdc/CdcIndexService.java` | 按主键回查数据库并写 ES，保证幂等 |
| `modules/mq/KafkaTopicConfig.java` | 声明订单、行为、CDC、CDC-DLT topic |
| `modules/mq/MqConstants.java` | topic/group 名称统一常量 |
| `modules/search/document/*.java` | ES 字段类型与 IK analyzer |
| `application-dev.yml` | Kafka、CDC、超时、手动 ACK 配置 |
| `docker-compose.yml` | Kafka KRaft 单节点、MySQL binlog、CDC 账号、ONLY backend1 启动 Debezium |

## 3. 核心实现思路

### 3.1 生产者：Debezium 只负责解析 binlog

`MysqlCdcService` 订阅 `dish / shop / knowledge_base`，只取 `table`、`op`、`id` 三个字段：

- `c = insert`、`u = update`、`r = snapshot read`：消费端回查 MySQL 后 upsert ES
- `d = delete`：消费端删除 ES 文档

不把整行数据放进消息，避免 binlog 旧值/新值在 Kafka 中混用，同时保证 ES 文档内容始终与数据库当前值一致。

### 3.2 Kafka 主路径与 ES 兜底

```java
boolean viaKafka = kafkaEnabled && properties.isViaKafka();
if (viaKafka) {
    if (!sendToKafka(id, cdcEvent)) {
        cdcIndexService.apply(cdcEvent);   // Kafka 发送失败，直接写 ES
    }
} else {
    cdcIndexService.apply(cdcEvent);       // 未启用 Kafka，保持直写 ES
}
```

- `kafkaTemplate.send(topic, id, payload).get(2, SECONDS)`：同步等待发送结果
- 发送成功：只等消费端写 ES，避免正常路径重复写
- 发送失败/中断/超时：立即直写 ES，保证搜索不中断
- Producer 配置 `max.block.ms=2000`、`request.timeout.ms=4000`、`delivery.timeout.ms=8000`，避免 Kafka 故障时长时间卡住 binlog 线程

### 3.3 分区与顺序

- 消息 key 使用业务主键 `id`，同一菜品/店铺/知识库文档的事件落到同一分区
- topic 3 分区，消费端 3 个并发线程；同一文档按分区局部有序
- 即使出现重复消费，`CdcIndexService` 也是按主键回查数据库并幂等 upsert/delete，不会产生重复文档

### 3.4 消费端可靠性与死信

`CdcKafkaConsumer` 使用 `manual_immediate` 手动 ACK：

- 反序列化失败：不重试，原报文直接投递 `campus.cdc.dlt`
- 写 ES 失败：最多尝试 3 次，间隔 300ms / 600ms
- 重试耗尽：写入 `campus.cdc.dlt`，然后 ACK，避免阻塞分区
- 死信投递失败：不 ACK，抛异常让 Kafka 重新投递
- 消费成功才提交 offset，实现至少一次投递

### 3.5 幂等与一致性

- ES 文档主键与 MySQL 主键一致
- 消费端不直接使用 Kafka 中的旧行数据，而是按 id 回查 MySQL 当前值
- 删除事件只根据 `op=d` 删 ES；`tombstones.on.delete=false`，避免产生无效墓碑
- 启动时 Debezium 可做初始 snapshot，叠加原有的 ES 全量同步；重复写入同一 id 仍幂等
- 另有定时增量同步和管理端全量重建，用于兜底修复

### 3.6 IK 分词

- `DishDoc`、`ShopDoc`、`KnowledgeDoc` 文本字段：`analyzer=ik_max_word`、`searchAnalyzer=ik_smart`
- `id`、`shopId` 为 Keyword，用于精确过滤和排序
- 索引通过 `createWithMapping()` 生成显式 mapping

## 4. 运行配置

### Docker 默认配置

`docker-compose.yml` 已包含 Kafka，默认：

```yaml
CAMPUS_CDC_ENABLED: "true"       # 仅 backend1
CAMPUS_MQ_KAFKA_ENABLED: "true"
CAMPUS_CDC_VIA_KAFKA: "true"
KAFKA_BOOTSTRAP: kafka:9092
CAMPUS_CDC_USER: cdc
CAMPUS_CDC_PASSWORD: Cdc@Campus2026
```

- 仅 `backend1` 启动 Debezium，避免两个实例重复读取 binlog（同一 server-id 冲突）
- `backend2` 也开启 Kafka 消费，两个实例共同消费 `campus-cdc-es` 组
- MySQL 启动参数启用 `log-bin`、`binlog-format=ROW`、`binlog-row-image=FULL`
- 初始化脚本 `deploy/mysql-init/01-cdc.sql` 创建 CDC 账号
- 已有 MySQL 数据卷不会重新执行初始化脚本，需要手工执行一次 `01-cdc.sql`

### 本机不用 Docker 时

```powershell
$env:CAMPUS_MQ_KAFKA_ENABLED='true'
$env:CAMPUS_CDC_ENABLED='true'
$env:CAMPUS_CDC_VIA_KAFKA='true'
$env:KAFKA_BOOTSTRAP='localhost:9092'
```

并确保本机 MySQL 已开启 ROW binlog、存在具备复制权限的 `cdc` 账号。

## 5. 联调验证

已实测：

1. 启动后 Debezium 完成初始 snapshot：Kafka `campus.cdc` 三个分区共 103 条消息（92 菜品 + 3 店铺 + 8 知识库），消费组 lag = 0
2. 直接执行：
   ```sql
   UPDATE dish SET description='KAFKA_CDC_TEST_MARKER' WHERE id='...';
   ```
   ES 文档出现标记，日志显示 consumer 消费完成；还原后 ES 标记消失
3. 停止 Kafka 后再次更新数据库，ES 仍出现标记，日志记录“CDC 发 Kafka 失败，降级直写 ES”；重启 Kafka 后恢复正常链路
4. 搜索接口返回正常，ES mapping 为 IK
5. Nginx 双实例下，consumer group 分区分别分配给两个后端实例，验证了多消费者并行

## 6. 常用排查命令

```powershell
# topic 列表
docker exec campus-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list

# 查看 CDC topic 消息（调试用）
docker exec -it campus-kafka /opt/kafka/bin/kafka-console-consumer.sh `
  --bootstrap-server localhost:9092 --topic campus.cdc --from-beginning --max-messages 5

# 消费组 lag
docker exec campus-kafka /opt/kafka/bin/kafka-consumer-groups.sh `
  --bootstrap-server localhost:9092 --describe --group campus-cdc-es

# 查看 CDC 日志
docker logs campus-backend1 2>&1 | Select-String 'CDC|Kafka|Debezium'

# 从头查看死信
docker exec campus-kafka /opt/kafka/bin/kafka-console-consumer.sh `
  --bootstrap-server localhost:9092 --topic campus.cdc.dlt --from-beginning --max-messages 10
```

## 7. 故障恢复口径

- Kafka 宕机：生产端 2 秒超时后直写 ES；恢复 Kafka 后可继续消费新事件
- ES 宕机：消费端重试 3 次后进入 `campus.cdc.dlt`；恢复后按管理端全量重建或重放死信
- 消费端重复消费：ES 按主键幂等 upsert/delete，不会重复数据
- 数据库 binlog 被清理：需要重新部署/重置 Debezium offset 并做全量同步

## 8. 当前局限与可扩展方向

- 单节点 Kafka，副本数 1，适合课程演示；生产应 3 broker + 副本 3 + min.insync.replicas=2
- Debezium offset/schema history 目前是容器内文件；生产应使用 Kafka Connect 或持久化 offset 存储
- 消费端没有做跨分区的事务性 exactly-once；当前通过“至少一次 + 幂等回表写 ES”保证最终一致
- 尚未对死信做自动重放接口；当前可通过管理端全量重建 ES 或人工重放 DLT 修复
- Flink 行为热度任务仍是独立扩展，本次未纳入构建和联调
