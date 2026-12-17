# Docker 部署说明

## 服务组成

| 服务 | 镜像/构建 | 端口/说明 |
|---|---|---|
| mysql | mysql:8.0 | 仅容器内使用；开启 ROW binlog；初始化脚本 `deploy/mysql-init/00-campus.sql`、`01-cdc.sql` |
| redis | redis:5-alpine | 缓存和登录/黑名单 |
| elasticsearch | 基于 8.11.1 构建，内置 IK 8.11.1 | `campus_dish/campus_shop/campus_knowledge` |
| rabbitmq | rabbitmq:3.12-management-alpine | 后台 http://localhost:15672，账号 campus/Campus@2026 |
| kafka | apache/kafka:3.8.0 | KRaft 单节点；全文检索 CDC topic `campus.cdc` / `campus.cdc.dlt` |
| backend1 / backend2 | backend/Dockerfile | 两个实例；仅 backend1 启动 Debezium，两个实例消费 Kafka |
| nginx | frontend/Dockerfile | 前端静态资源 + `/api` + WebSocket 代理，宿主机 **8088** |

## 首次部署

前提：本机已安装 Docker Desktop / Docker Engine 和 Compose v2。

```powershell
cd D:\SE\smart-campus-food-platform-main

# 可选：修改环境变量（至少确认数据库密码、Jasypt 口令）
Copy-Item .env.example .env

# 构建并启动
docker compose up -d --build

# 查看状态
docker compose ps
docker compose logs -f backend1
```

访问：<http://localhost:8088>

RabbitMQ 管理台：<http://localhost:15672>（campus / Campus@2026）

## 关键说明

1. **数据库初始化**
   - `deploy/mysql-init/00-campus.sql`：当前数据库完整 dump（含 92 道菜、菜单、权限、演示账号、已加密手机号/地址）。
   - `deploy/mysql-init/01-cdc.sql`：创建 Debezium 使用的 `cdc` 账号。
   - 仅首次初始化数据卷时执行；已有数据卷需要手工执行一次 `01-cdc.sql`。
   - 重置：`docker compose down -v` 会删除所有 volume，再 `up -d --build`。

2. **IK 分词器**
   - `deploy/elasticsearch/Dockerfile` 构建时安装 IK 8.11.1，不需要宿主机 ES。
   - 首次启动后调用一次 `POST /api/admin/es/sync`，或管理端“搜索同步”全量重建。

3. **全文检索 CDC / Kafka**
   - MySQL 已开启 `log-bin`、`binlog-format=ROW`、`binlog-row-image=FULL`。
   - 只有 backend1 启动 Debezium，消息写入 `campus.cdc`（key=业务主键，3 分区）。
   - backend1/backend2 都属于消费组 `campus-cdc-es`，写 ES 前按主键回查数据库，幂等 upsert/delete。
   - 消费失败重试 3 次后进入 `campus.cdc.dlt`；Kafka 不可用时 Debezium 直写 ES 兜底。
   - 实现与排查详见 `docs/24-Kafka全文检索CDC实现.md`。

4. **Jasypt 与密钥**
   - 默认 `JASYPT_ENCRYPTOR_PASSWORD=campus-demo`，与 `application.yml` 中 JWT 密钥密文一致。
   - 生产请修改 `.env` 中的 MySQL 密码、Jasypt 口令，并重新生成 ENC 密文；不要把真实 Key 提交 Git。
   - 数据库初始化 dump 中的手机号/地址是 AES-GCM 密文，需要保留默认 `CAMPUS_DATA_KEY`；生产请使用统一密钥。

5. **Nginx 负载均衡**
   - `deploy/nginx.container.conf` 的 upstream 指向 `backend1:8080`、`backend2:8080`。
   - 两个后端实例共享 MySQL、Redis、ES、RabbitMQ、Kafka。
   - 只在一个实例启动 Debezium，避免重复读取 binlog。

6. **其他中间件**
   - RabbitMQ 已包含并启用（手动 ACK/DLQ/publisher confirm）。
   - Kafka 已包含并用于全文检索 CDC。
   - Flink 未加入本 compose；需要演示行为热度时按 `docs/16-CDC实时同步（binlog+Kafka）.md` 单独启动。

7. **AI**
   - `.env` 中 `LLM_API_KEY` 留空时 AI 走知识库降级；填写后使用 DashScope OpenAI 兼容接口。
   - 菜品图片识别使用镜像内 `backend/models/dish.onnx`，不需要外部 Key。

## 常用命令

```powershell
docker compose up -d --build
docker compose restart backend1 backend2
docker compose down
docker compose down -v   # 清空数据卷

# Kafka / CDC 排查
docker exec campus-kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list
docker exec campus-kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --describe --group campus-cdc-es
docker logs campus-backend1 2>&1 | Select-String 'CDC|Kafka|Debezium'
```
