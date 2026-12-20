# Docker 容器化部署与一键运行

> 本文记录 `docker-compose.yml` 这套编排**实际在本机跑通**的过程、验证证据和排障经验。
> 编排文件由队友编写，本文的验证记录于 2026-12-20 完成（Docker Engine 29.1.3 + Compose 2.40.3，WSL2 Ubuntu）。

## 一、服务组成

| 服务 | 镜像 | 说明 |
|---|---|---|
| `campus-mysql` | `mysql:8.0` | 初始化脚本 `deploy/mysql-init/00-campus.sql`（9.1MB 终态快照：92 道菜、菜单、权限、演示账号、已加密手机号/地址） |
| `campus-redis` | `redis:5-alpine` | 缓存、登录黑名单、聊天广播（`appendonly yes`） |
| `campus-es` | `deploy/elasticsearch/Dockerfile`（ES 8.11.1 + IK 8.11.1） | 索引 `campus_dish / campus_shop / campus_knowledge` |
| `campus-rabbitmq` | `rabbitmq:3.12-management-alpine` | 管理台 `15672`，账号 `campus / Campus@2026` |
| `campus-backend1` | `backend/Dockerfile`（maven 多阶段编译 → JRE 运行） | 8080，容器内不对外暴露 |
| `campus-backend2` | 同上（同一镜像，两个实例） | 8080 |
| `campus-nginx` | `frontend/Dockerfile`（node 构建 → nginx） | 唯一对外入口 **8088**：静态资源 + `/api` 反代 + WebSocket + 双后端 `upstream` |

Nginx 容器配置见 `deploy/nginx.container.conf`：
- `upstream campus_backend { backend1:8080; backend2:8080; keepalive 32; }` 轮询 + `max_fails=2 fail_timeout=10s`
- `/api/ws/` 单独转发 `Upgrade/Connection`（聊天长连接）
- `/assets/` 7 天强缓存（动静分离）
- `client_max_body_size 20m`

## 二、一键启动

```powershell
cd D:\SE\campus-ai-delivery
Copy-Item .env.example .env      # 可选：改数据库密码 / Jasypt 口令 / LLM_API_KEY
docker compose up -d --build     # 首次会编译后端、前端，拉镜像，约 10~15 分钟
docker compose ps                # 7 个容器，除 nginx 外都带 healthy
```

访问 <http://localhost:8088>，RabbitMQ 管理台 <http://localhost:15672>。

首次启动 MySQL 会自动执行 `deploy/mysql-init/00-campus.sql`；之后重启不会重复执行，需要重置用 `docker compose down -v`。

## 三、验证记录（本机实测，2026-12-20）

1. **编排拉起**：`docker compose up -d` 退出码 0，7 个容器全部 `Up (healthy)`：

   ```
   campus-mysql     Up (healthy)    3306/tcp
   campus-redis     Up (healthy)    6379/tcp
   campus-es        Up (healthy)    9200/tcp, 9300/tcp
   campus-rabbitmq  Up (healthy)    0.0.0.0:15672->15672/tcp
   campus-backend1  Up (healthy)    8080/tcp
   campus-backend2  Up (healthy)    8080/tcp
   campus-nginx     Up              0.0.0.0:8088->80/tcp
   ```

2. **前端**：`GET http://localhost:8088/` → `200`，`<title>智能 AI 校园外卖平台</title>`；`GET /assets/index-CCmdrlAy.js` → `200`（前端构建产物打进 nginx 镜像）。

3. **登录 + 负载均衡**：`POST /api/auth/login`（`20210001 / Stu@Campus2026`）→ `200`，返回 token 长度 298；响应头 `X-Upstream` 分别为 `172.18.0.2:8080` 与 `172.18.0.3:8080`（两个后端实例都在接流量）。

4. **ES 与中文分词**：

   ```
   POST /api/admin/es/sync        → {"dish":92,"shop":3,"knowledge":8}
   GET  /api/dishes/search?keyword=麻辣   → 麻辣烫
   GET  /api/dishes/search?keyword=土豆丝 → 酸辣土豆丝
   docker exec campus-es bin/elasticsearch-plugin list → analysis-ik
   ```

5. **数据初始化**：`docker exec campus-mysql mysql -uroot -p... -N -e "select count(*) from campus_ai_delivery.dish"` → `92`；`sys_user` → `9` 行。

6. **RabbitMQ**：`GET :15672/` → `200`；`GET /api/overview`（campus/Campus@2026）→ `200`，`rabbitmq_version 3.12.14`。

7. **故障转移**：`docker stop campus-backend1` 后连续请求，前两次 `502`（`max_fails=2` 尚未摘除），第三次起 `200` —— Nginx 把流量切到 backend2，恢复实例后重新健康。

## 四、本机环境说明（没有 Docker Desktop 也能跑）

这台开发机没有装 Docker Desktop（非管理员 + C 盘空间紧张），改在 **WSL2 Ubuntu 里跑 Docker Engine**：

```powershell
# 1) 确认 WSL 里的 docker 与 dockerd 已装好（apt 装的 docker.io + docker-compose-v2）
wsl -d Ubuntu -u root -- docker --version       # Docker version 29.1.3
wsl -d Ubuntu -u root -- docker compose version # v2.40.3

# 2) 启动守护进程（WSL 没有 systemd，需要手动拉起）
wsl -d Ubuntu -u root -- bash -lc 'nohup dockerd >/var/log/dockerd.log 2>&1 & sleep 6'

# 3) 拉镜像走国内镜像源（Docker Hub 直连不通）
#    /etc/docker/daemon.json:
#    {"registry-mirrors": ["https://docker.m.daocloud.io", "https://docker.1ms.run", "https://dockerproxy.net"]}

# 4) 在 WSL 里执行 compose（仓库在 /mnt/d）
wsl -d Ubuntu -u root -- bash -lc 'cd /mnt/d/SE/campus-ai-delivery && docker compose up -d --build'
```

宿主机访问 `http://localhost:8088` 即可（WSL2 会自动把发布端口映射到 Windows 的 localhost）。

## 五、排障记录

| 现象 | 原因 | 处理 |
|---|---|---|
| `/api` 全部 `502 Bad Gateway` | Nginx 启动时把 `upstream` 里的容器名解析成 IP 后就固定了；后端容器被重建 / WSL 重启后 IP 变了 | `docker compose restart nginx` 重新解析；正常 `docker compose up -d` 会连带重建 nginx，不会踩到 |
| `docker compose build` 卡在 `mvn package` | 容器内下 Maven 依赖，国内直连慢 | 首次构建耐心等（约 5~8 分钟）；`backend/.dockerignore` 已排除 `target/`，改代码只需重建后端层 |
| 拉 `docker.elastic.co` 基础镜像慢 | 该仓库不走国内镜像 | 实测可直连（约 2MB/s），IK 插件从 `release.infinilabs.com` 下载 |
| 磁盘紧张 | WSL 的 ext4 虚拟磁盘和镜像都落在 C 盘 | 演示完用 `docker compose down -v` 清数据卷，`docker system prune -a` 清镜像 |
| `docker logs` / `docker exec ... tail` 偶发卡住 | 本机 dockerd 在 WSL 里，个别日志流会阻塞 | 改用 `curl` 探活或 `docker compose ps` 判断状态 |

## 六、演示时可以这么说

> 我们用 Docker Compose 做了一键编排：MySQL、Redis、Elasticsearch（自建镜像内置 IK 中文分词）、RabbitMQ 四个中间件，加上后端双实例和 Nginx 前端，共 7 个容器。`docker compose up -d --build` 一条命令拉起，数据库由 9MB 的终态快照自动初始化；Nginx 做静态资源托管、`/api` 反代和双后端轮询，停掉其中一个后端会自动切到另一个。实测 `docker compose ps` 全部 healthy，8088 首页、登录、ES 中文搜索、RabbitMQ 管理台都通。

相关文件：`docker-compose.yml`、`backend/Dockerfile`、`frontend/Dockerfile`、`deploy/elasticsearch/Dockerfile`、`deploy/nginx.container.conf`、`deploy/mysql-init/00-campus.sql`、`.env.example`、`deploy/README-docker.md`。
