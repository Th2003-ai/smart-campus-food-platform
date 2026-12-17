# 校园外卖平台 Docker 运行包（给老师/评测机器）

这个目录不需要源码、不需要 Maven、不需要 Node，只需要 Docker Desktop / Docker Engine + Compose v2。

## 包含内容

| 文件 | 作用 |
|---|---|
| `campus-images.tar` | 需要你执行 `export-images.ps1` 生成，包含全部 8 个镜像 |
| `docker-compose.yml` | 只使用已加载镜像，不重新构建 |
| `mysql-init/00-campus.sql` | MySQL 初始化数据 |
| `mysql-init/01-cdc.sql` | Debezium binlog 账号 |
| `.env.example` | 可选的端口与密码配置 |
| `export-images.ps1` | 在当前电脑导出镜像 tar 的脚本 |
| `一键启动.bat` / `start.ps1` | 老师双击自动启动：启动 Docker、加载镜像、选端口、启动服务、打开浏览器 |
| `一键停止.bat` | 停止全部服务（保留数据卷） |

## 一键运行（推荐给老师）

**前提：电脑已经安装 Docker Desktop。** 只需要安装 Docker，不需要配置 Java、Node、Maven、MySQL 等任何环境。

1. 把整个 `handoff` 文件夹发给老师（必须包含 `campus-images.tar`、`docker-compose.yml`、`mysql-init`、脚本）。
2. 老师启动 Docker Desktop（脚本也会尝试自动启动）。
3. 双击：

```text
一键启动.bat
```

脚本会自动完成：

- 检查 Docker Engine
- 首次运行时自动执行 `docker load` 加载 `campus-images.tar`
- 自动选择可用端口（默认 8088，被占用时自动换 18088+）
- 启动 8 个服务
- 等待 Web 就绪后自动打开浏览器

不需要老师手动改 `.env`，不需要改端口，不需要执行 `docker compose up`，也不需要命令行操作。

停止服务可以双击：

```text
一键停止.bat
```

## 手动运行（备用）

如果老师不想用一键脚本，可以按下面手动执行。

## 给老师的操作步骤

### 1. 安装 Docker

安装 Docker Desktop / Docker Engine，确保：

```powershell
docker version
docker compose version
```

Windows 机器需要 WSL2；本机 Docker 已验证可用。

### 2. 加载镜像

在运行包目录执行：

```powershell
docker load -i campus-images.tar
```

加载后应能看见：

```text
smart-campus-food-platform-main-backend1:latest
smart-campus-food-platform-main-backend2:latest
smart-campus-food-platform-main-nginx:latest
smart-campus-food-platform-main-elasticsearch:latest
mysql:8.0
redis:5-alpine
rabbitmq:3.12-management-alpine
apache/kafka:3.8.0
```

### 3. 直接启动

```powershell
docker compose up -d
docker compose ps
```

不需要 `--build`，不需要源码目录，也不需要额外安装 MySQL/Redis/ES/Kafka。

### 4. 访问

```text
http://localhost:8088
```

RabbitMQ 管理台：

```text
http://localhost:15672
账号：campus
密码：Campus@2026
```

演示账号：

```text
管理员：admin / Adm@Campus#2026
学生：20210001 / Stu@Campus2026
```

## 端口怎么配

当前 docker-compose.yml 映射的宿主机端口：

| 服务 | 宿主机端口 | 容器端口 |
|---|---:|---:|
| nginx | 8088 | 80 |
| rabbitmq 管理台 | 15672 | 15672 |

其他服务（MySQL、Redis、ES、Kafka、后端 8080）只在 Docker 内部网络访问，不占用宿主机端口。

如果 8088 被占用，复制 `.env.example` 为 `.env` 并修改：

```text
HTTP_PORT=18088
```

然后：

```powershell
docker compose up -d
```

访问改为：

```text
http://localhost:18088
```

如果不想公开 RabbitMQ 管理台，可以删除 docker-compose.yml 中 rabbitmq 的 `ports` 配置，或改成：

```yaml
ports:
  - "127.0.0.1:15672:15672"
```

不要开放 3306、6379、9200、9092、5672 到公网。

## 环境变量需要配吗

默认演示**不需要创建 `.env`**，docker-compose.yml 里已经有默认值：

```text
MYSQL_ROOT_PASSWORD=Campus@123456
DB_PASSWORD=Campus@123456
JASYPT_ENCRYPTOR_PASSWORD=campus-demo
LLM_API_KEY 留空
```

说明：

- `MYSQL_ROOT_PASSWORD` 和 `DB_PASSWORD` 默认一致；如果修改，必须保持两者一致，且只在首次初始化 MySQL 数据卷时生效。
- `JASYPT_ENCRYPTOR_PASSWORD` 默认 `campus-demo` 与代码中的 JWT 密文配套，不要随意修改，否则 JWT 解密会失败。
- `LLM_API_KEY` 留空时 AI 走知识库降级；需要真实模型时再填。
- 数据库 dump 中的手机号/地址是 AES-GCM 密文，依赖默认 `CAMPUS_DATA_KEY`；演示时不要修改这个密钥。
- 不要把真实 Key、生产密码发到公开仓库或群聊。

## 首次启动数据库

`mysql-init` 目录会挂载到 MySQL 容器，首次创建 `mysql-data` 数据卷时自动执行：

```text
00-campus.sql
01-cdc.sql
```

如果之前已有 MySQL 数据卷，初始化脚本不会重新执行。需要重新初始化时：

```powershell
docker compose down -v
docker compose up -d
```

注意：`down -v` 会删除全部数据库、ES、Kafka、MySQL 数据。

## 验证命令

```powershell
docker compose ps
docker compose logs -f backend1
```

浏览器打开：

```text
http://localhost:8088
```

也可以登录后调用管理端“搜索同步”，或执行：

```text
POST /api/admin/es/sync
```

重建 ES 索引。

## 说明

- 镜像中已包含：前端静态资源、两个后端、带 IK 的 Elasticsearch；MySQL/Redis/RabbitMQ/Kafka 使用标准镜像。
- 数据库 dump 和 CDC 账号脚本通过挂载提供，不能只发镜像 tar 而漏掉本目录。
- 当前 compose 使用已构建镜像名称，所以目录名不同也不影响启动。
