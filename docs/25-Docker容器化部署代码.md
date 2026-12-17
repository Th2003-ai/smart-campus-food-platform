# Docker 容器化部署代码

> 本文集中展示容器部署相关代码；文件原件在对应路径。数据库完整初始化 dump 较大（约 9MB），未在此内嵌，见 deploy/mysql-init/00-campus.sql。

## Docker Compose 编排

路径：docker-compose.yml

`yaml
x-backend-env: &backend-env
  SPRING_PROFILES_ACTIVE: dev
  TZ: Asia/Shanghai
  DB_HOST: mysql
  DB_PORT: 3306
  DB_NAME: campus_ai_delivery
  DB_USERNAME: root
  DB_PASSWORD: ${DB_PASSWORD:-Campus@123456}
  REDIS_HOST: redis
  REDIS_PORT: 6379
  ES_URIS: http://elasticsearch:9200
  CAMPUS_ES_ENABLED: "true"
  CAMPUS_ES_SYNC_MS: "60000"
  # Kafka 作为全文检索 CDC 主链路；Debezium 只在 backend1 启动，消费端两个实例都可消费
  CAMPUS_MQ_KAFKA_ENABLED: "true"
  KAFKA_BOOTSTRAP: kafka:9092
  CAMPUS_CDC_VIA_KAFKA: "true"
  CAMPUS_CDC_USER: cdc
  CAMPUS_CDC_PASSWORD: Cdc@Campus2026
  CAMPUS_MQ_RABBIT_ENABLED: "true"
  RABBIT_HOST: rabbitmq
  RABBIT_PORT: 5672
  RABBIT_USERNAME: campus
  RABBIT_PASSWORD: Campus@2026
  JASYPT_ENCRYPTOR_PASSWORD: ${JASYPT_ENCRYPTOR_PASSWORD:-campus-demo}
  UPLOAD_LOCAL_PATH: /app/uploads
  LOG_PATH: /app/logs
  LLM_API_KEY: ${LLM_API_KEY:-}
  LLM_API_URL: ${LLM_API_URL:-https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions}
  LLM_MODEL: ${LLM_MODEL:-qwen-plus}

services:
  mysql:
    image: mysql:8.0
    container_name: campus-mysql
    command: >
      --character-set-server=utf8mb4
      --collation-server=utf8mb4_unicode_ci
      --server-id=1
      --log-bin=mysql-bin
      --binlog-format=ROW
      --binlog-row-image=FULL
    environment:
      MYSQL_ROOT_PASSWORD: ${MYSQL_ROOT_PASSWORD:-Campus@123456}
      MYSQL_DATABASE: campus_ai_delivery
      TZ: Asia/Shanghai
    volumes:
      - mysql-data:/var/lib/mysql
      - ./deploy/mysql-init:/docker-entrypoint-initdb.d:ro
    healthcheck:
      test: ["CMD-SHELL", "mysqladmin ping -h 127.0.0.1 -u root -p$${MYSQL_ROOT_PASSWORD} --silent"]
      interval: 10s
      timeout: 5s
      retries: 10
    restart: unless-stopped

  redis:
    image: redis:5-alpine
    container_name: campus-redis
    command: redis-server --appendonly yes
    volumes:
      - redis-data:/data
    healthcheck:
      test: ["CMD", "redis-cli", "ping"]
      interval: 5s
      timeout: 3s
      retries: 10
    restart: unless-stopped

  elasticsearch:
    build:
      context: ./deploy/elasticsearch
    container_name: campus-es
    environment:
      discovery.type: single-node
      xpack.security.enabled: "false"
      ES_JAVA_OPTS: -Xms512m -Xmx512m
      TZ: Asia/Shanghai
    ulimits:
      memlock:
        soft: -1
        hard: -1
    volumes:
      - es-data:/usr/share/elasticsearch/data
    healthcheck:
      test: ["CMD-SHELL", "bash -c 'echo > /dev/tcp/127.0.0.1/9200'"]
      interval: 10s
      timeout: 5s
      retries: 15
    restart: unless-stopped

  rabbitmq:
    image: rabbitmq:3.12-management-alpine
    container_name: campus-rabbitmq
    environment:
      RABBITMQ_DEFAULT_USER: campus
      RABBITMQ_DEFAULT_PASS: Campus@2026
      TZ: Asia/Shanghai
    ports:
      - "15672:15672"
    volumes:
      - rabbit-data:/var/lib/rabbitmq
    healthcheck:
      test: ["CMD", "rabbitmq-diagnostics", "-q", "ping"]
      interval: 10s
      timeout: 5s
      retries: 10
    restart: unless-stopped

  kafka:
    image: apache/kafka:3.8.0
    container_name: campus-kafka
    environment:
      KAFKA_NODE_ID: 1
      KAFKA_PROCESS_ROLES: broker,controller
      KAFKA_LISTENERS: PLAINTEXT://:9092,CONTROLLER://:9093
      KAFKA_ADVERTISED_LISTENERS: PLAINTEXT://kafka:9092
      KAFKA_CONTROLLER_LISTENER_NAMES: CONTROLLER
      KAFKA_LISTENER_SECURITY_PROTOCOL_MAP: CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
      KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093
      KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR: 1
      KAFKA_TRANSACTION_STATE_LOG_MIN_ISR: 1
      KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS: 0
      KAFKA_NUM_PARTITIONS: 3
    volumes:
      - kafka-data:/var/lib/kafka/data
    healthcheck:
      test: ["CMD-SHELL", "/opt/kafka/bin/kafka-topics.sh --bootstrap-server localhost:9092 --list >/dev/null 2>&1"]
      interval: 10s
      timeout: 5s
      retries: 15
    restart: unless-stopped

  backend1:
    build:
      context: ./backend
      dockerfile: Dockerfile
    container_name: campus-backend1
    environment:
      <<: *backend-env
      # 只有 backend1 启动 Debezium，避免两个实例使用同一 server-id 重复读取 binlog
      CAMPUS_CDC_ENABLED: "true"
    depends_on:
      mysql:
        condition: service_healthy
      redis:
        condition: service_healthy
      elasticsearch:
        condition: service_healthy
      rabbitmq:
        condition: service_healthy
      kafka:
        condition: service_healthy
    volumes:
      - backend-uploads:/app/uploads
      - backend1-logs:/app/logs
    healthcheck:
      test: ["CMD-SHELL", "curl -fsS 'http://127.0.0.1:8080/api/shops?pageNum=1&pageSize=1' >/dev/null"]
      interval: 10s
      timeout: 5s
      retries: 20
      start_period: 30s
    restart: unless-stopped

  backend2:
    build:
      context: ./backend
      dockerfile: Dockerfile
    container_name: campus-backend2
    environment:
      <<: *backend-env
      CAMPUS_CDC_ENABLED: "false"
    depends_on:
      backend1:
        condition: service_healthy
      mysql:
        condition: service_healthy
      redis:
        condition: service_healthy
      elasticsearch:
        condition: service_healthy
      rabbitmq:
        condition: service_healthy
      kafka:
        condition: service_healthy
    volumes:
      - backend-uploads:/app/uploads
      - backend2-logs:/app/logs
    healthcheck:
      test: ["CMD-SHELL", "curl -fsS 'http://127.0.0.1:8080/api/shops?pageNum=1&pageSize=1' >/dev/null"]
      interval: 10s
      timeout: 5s
      retries: 20
      start_period: 30s
    restart: unless-stopped

  nginx:
    build:
      context: .
      dockerfile: frontend/Dockerfile
    container_name: campus-nginx
    depends_on:
      backend1:
        condition: service_healthy
      backend2:
        condition: service_healthy
    ports:
      - "8088:80"
    restart: unless-stopped

volumes:
  mysql-data:
  redis-data:
  es-data:
  rabbit-data:
  kafka-data:
  backend-uploads:
  backend1-logs:
  backend2-logs:
`

## 后端镜像

路径：backend/Dockerfile

`dockerfile
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
COPY models ./models
RUN mvn -B -q -DskipTests package

FROM eclipse-temurin:17-jre-jammy
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /build/target/campus-ai-delivery-backend-0.1.0.jar app.jar
RUN mkdir -p /app/uploads /app/logs
EXPOSE 8080
ENV TZ=Asia/Shanghai
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
`

## 前端镜像

路径：frontend/Dockerfile

`dockerfile
FROM node:20-alpine AS build
WORKDIR /app
COPY frontend/package*.json ./
RUN npm ci --no-audit --no-fund
COPY frontend/ .
RUN npm run build

FROM nginx:1.25-alpine
COPY --from=build /app/dist /usr/share/nginx/html
COPY deploy/nginx.container.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
`

## Elasticsearch + IK 镜像

路径：deploy/elasticsearch/Dockerfile

`dockerfile
FROM docker.elastic.co/elasticsearch/elasticsearch:8.11.1
# IK 分词器必须与 ES 版本严格一致；索引字段使用 ik_max_word / ik_smart
RUN bin/elasticsearch-plugin install --batch \
    https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-8.11.1.zip
`

## Nginx 容器配置

路径：deploy/nginx.container.conf

`conf
log_format campus '$remote_addr [$time_local] "$request" $status '
                  'upstream=$upstream_addr time=${request_time}';
access_log /var/log/nginx/access.log campus;

client_max_body_size 20m;

upstream campus_backend {
    server backend1:8080 max_fails=2 fail_timeout=10s;
    server backend2:8080 max_fails=2 fail_timeout=10s;
    keepalive 32;
}

server {
    listen 80 default_server;
    server_name _;
    root /usr/share/nginx/html;
    index index.html;

    location /api/ {
        proxy_pass http://campus_backend/api/;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_set_header X-Forwarded-Proto $scheme;
        add_header X-Upstream $upstream_addr always;
        proxy_next_upstream error timeout http_502 http_503 http_504;
        proxy_connect_timeout 5s;
        proxy_read_timeout 60s;
    }

    # WebSocket 必须单独转发 Upgrade/Connection
    location /api/ws/ {
        proxy_pass http://campus_backend/api/ws/;
        proxy_http_version 1.1;
        proxy_set_header Upgrade $http_upgrade;
        proxy_set_header Connection "upgrade";
        proxy_set_header Host $host;
        proxy_read_timeout 3600s;
    }

    location /assets/ {
        expires 7d;
        add_header Cache-Control "public, max-age=604800";
    }

    location / {
        try_files $uri $uri/ /index.html;
    }
}
`

## CDC 数据库账号初始化

路径：deploy/mysql-init/01-cdc.sql

`sql
-- Debezium CDC 账号；仅在首次初始化数据卷时执行
CREATE USER IF NOT EXISTS 'cdc'@'%' IDENTIFIED WITH mysql_native_password BY 'Cdc@Campus2026';
GRANT SELECT, RELOAD, SHOW DATABASES, REPLICATION SLAVE, REPLICATION CLIENT, LOCK TABLES
  ON *.* TO 'cdc'@'%';
FLUSH PRIVILEGES;
`

## 环境变量模板

路径：.env.example

`dockerfile
# 复制为项目根目录 .env 后按需修改；.env 不要提交到 Git
MYSQL_ROOT_PASSWORD=Campus@123456
DB_PASSWORD=Campus@123456
JASYPT_ENCRYPTOR_PASSWORD=campus-demo

# 可选：配置后 AI 客服/点餐使用真模型；留空则走知识库降级
LLM_API_KEY=
LLM_API_URL=https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions
LLM_MODEL=qwen-plus
`

## 启动命令

`powershell
cd D:\\SE\\smart-campus-food-platform-main
Copy-Item .env.example .env
docker compose up -d --build
docker compose ps
`

访问：<http://localhost:8088>
