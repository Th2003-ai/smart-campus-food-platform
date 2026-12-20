# Docker 部署说明

## 服务组成

| 服务 | 镜像/构建 | 端口/说明 |
|---|---|---|
| mysql | mysql:8.0 | 仅容器内使用；初始化脚本 `deploy/mysql-init/00-campus.sql` |
| redis | redis:5-alpine | 缓存和登录/黑名单 |
| elasticsearch | 基于 8.11.1 构建，内置 IK 8.11.1 | `campus_dish/campus_shop/campus_knowledge` |
| rabbitmq | rabbitmq:3.12-management-alpine | 后台 http://localhost:15672，账号 campus/Campus@2026 |
| backend1 / backend2 | backend/Dockerfile | 两个实例，Nginx 负载均衡 |
| nginx | frontend/Dockerfile | 前端静态资源 + `/api` + WebSocket 代理，宿主机 **8088** |

## 首次部署

前提：本机已安装 Docker Desktop / Docker Engine 和 Compose v2（本机实测环境为 WSL2 Ubuntu 内的 Docker Engine 29.1.3 + Compose 2.40.3，不需要 Docker Desktop，做法见 `docs/24-Docker容器化部署与一键运行.md`）。

> 本编排已在本机实际跑通（2026-12-20）：`docker compose up -d` 后 7 个容器全部 healthy；
> `http://localhost:8088` 首页 200、学生/管理员登录 200、ES 中文搜索命中（麻辣→麻辣烫、土豆丝→酸辣土豆丝）、
> RabbitMQ 管理台 200；`docker stop campus-backend1` 后 Nginx 自动切到 backend2。
> 验证明细与排障见 `docs/24-Docker容器化部署与一键运行.md`。

```powershell
cd D:\SE\campus-ai-delivery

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
   - `deploy/mysql-init/00-campus.sql` 是当前数据库完整 dump（含 92 道菜、菜单、权限、演示账号、已加密手机号/地址）。
   - 首次启动 MySQL 会自动执行；之后重启不会重复执行。
   - 如需重置：`docker compose down -v` 会删除所有 volume，再 `up -d --build`。

2. **IK 分词器**
   - `deploy/elasticsearch/Dockerfile` 构建时安装 IK 8.11.1，不需要宿主机 ES。
   - 首次启动后调用一次 `POST /api/admin/es/sync`，或管理端“搜索同步”全量重建。

3. **Jasypt 与密钥**
   - 默认 `JASYPT_ENCRYPTOR_PASSWORD=campus-demo`，与 `application.yml` 中 JWT 密钥密文一致。
   - 生产请修改 `.env` 中的 MySQL 密码、Jasypt 口令，并重新生成 ENC 密文；不要把真实 Key 提交 Git。
   - 数据库初始化 dump 中的手机号/地址是 AES-GCM 密文，需要保留默认 `CAMPUS_DATA_KEY`；生产请使用统一密钥。

4. **Nginx 负载均衡**
   - `deploy/nginx.container.conf` 的 upstream 指向 `backend1:8080`、`backend2:8080`。
   - 两个后端实例必须共享 MySQL、Redis、ES、RabbitMQ；当前使用同一份数据库。
   - 如果演示 CDC，需给两个实例不同 `CAMPUS_CDC_SERVER_ID` 或只在一个实例开启 CDC；本 compose 默认关闭 CDC。

5. **可选中间件**
   - RabbitMQ 已包含并启用（手动 ACK/DLQ/publisher confirm）。
   - Kafka/Flink 未加入本 compose；需要演示时按 `docs/16-CDC实时同步（binlog+Kafka）.md` 单独启动。
   - CDC 默认关闭，避免容器 MySQL 的 binlog 账号/权限配置不完整导致启动告警。

6. **AI**
   - `.env` 中 `LLM_API_KEY` 留空时 AI 走知识库降级；填写后使用 DashScope OpenAI 兼容接口。
   - 菜品图片识别使用镜像内 `backend/models/dish.onnx`，不需要外部 Key。

## 常用命令

```powershell
docker compose up -d --build
docker compose restart backend1 backend2
docker compose down
docker compose down -v   # 清空数据卷
```
