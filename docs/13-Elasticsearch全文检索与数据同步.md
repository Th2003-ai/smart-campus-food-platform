# Elasticsearch 全文检索与数据同步

> 对应课程要求：使用 ES 做全文检索，并保持与数据库同步。
> 本机 ES 版本：8.11.1（`D:\SE\elasticsearch-8.11.1`），单节点、开发模式关闭安全认证。

## 1. 整体结构

```
                 ┌──────────────────────────────┐
  写入/修改 ───▶ │  MySQL（dish / shop /        │
                 │  knowledge_base）            │
                 └──────────────┬───────────────┘
                                │ 同步（三种方式）
                                ▼
                 ┌──────────────────────────────┐
                 │  EsSyncService               │
                 │  ① 启动时全量（索引为空）     │
                 │  ② 每 60s 按 update_time 增量│
                 │  ③ 写操作实时写入（菜品/店铺）│
                 └──────────────┬───────────────┘
                                ▼
                 ┌──────────────────────────────┐
                 │ Elasticsearch                │
                 │ campus_dish                  │
                 │ campus_shop                  │
                 │ campus_knowledge             │
                 └──────────────┬───────────────┘
                                ▲
   搜索请求 ───▶ EsSearchService ─┘（失败/关闭 → 回退 MySQL 全文索引）
```

## 2. 代码位置

| 文件 | 作用 |
|---|---|
| `modules/search/document/DishDoc.java` | 菜品索引文档 |
| `modules/search/document/ShopDoc.java` | 店铺索引文档 |
| `modules/search/document/KnowledgeDoc.java` | 知识库索引文档 |
| `modules/search/service/EsSyncService.java` | 全量/增量/实时同步、索引状态 |
| `modules/search/service/EsSearchService.java` | ES 检索，按命中顺序回查数据库 |
| `modules/search/controller/AdminEsController.java` | 管理端状态与手动重建 |
| `modules/search/config/EsProperties.java` | `campus.es.*` 配置 |

## 3. 同步策略

| 方式 | 触发 | 说明 |
|---|---|---|
| 全量同步 | 启动时索引为空 / 手动接口 | 删除并重建索引，适合首次导入、修数据 |
| 增量同步 | 每 `campus.es.sync-interval-ms`（默认 60s） | 按 `update_time > lastSync` 拉取变更 |
| 实时写入 | 菜品新增/改价/上下架/删除，店铺改资料/营业状态 | 写库后立即写 ES，演示“同步更新”最快 |

> 删除店铺/知识库暂无实时钩子，靠“手动全量重建”兜底。

## 4. 检索

| 接口 | ES 查询 | 回退 |
|---|---|---|
| `GET /api/dishes/search?keyword=番茄` | `multi_match`：`dishName^3, tags^2, description, ingredients`，过滤 `status=1` | MySQL ngram 全文 → LIKE |
| `GET /api/shops?keyword=食堂` | `multi_match`：`shopName^3, description`，过滤 `banStatus=0` | MySQL ngram → LIKE |
| AI 客服知识召回 | `multi_match`：`question^3, keywords^2, answer`，过滤 `status=1` | MySQL ngram → LIKE |

返回前按 ES 命中顺序回查数据库，保证文档与表数据一致（ES 只做“找 ID”，不做数据源）。

## 5. 配置

`application-dev.yml`：

```yaml
spring:
  elasticsearch:
    uris: ${ES_URIS:http://localhost:9200}
    connection-timeout: 3s
    socket-timeout: 10s

campus:
  es:
    enabled: ${CAMPUS_ES_ENABLED:true}
    sync-interval-ms: ${CAMPUS_ES_SYNC_MS:60000}
```

ES 没启动时，把 `CAMPUS_ES_ENABLED=false`，搜索自动走 MySQL，不影响系统启动。

## 6. 启动 ES（Windows）

```powershell
cd D:\SE\elasticsearch-8.11.1
.\bin\elasticsearch.bat
```

验证：

```powershell
curl http://127.0.0.1:9200
curl "http://127.0.0.1:9200/_cat/indices/campus_*?v"
```

## 7. 管理端接口（需 admin 登录）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/admin/es/status` | 开关、文档数、上次同步时间 |
| POST | `/api/admin/es/sync` | 清空并全量重建 |

Knife4j 里在「21-搜索同步」分组。

## 8. 演示脚本（约 3 分钟）

1. 启动 ES，重启后端，日志出现 `Elasticsearch 全量同步完成: dish=40, shop=3, knowledge=6`
2. `GET /admin/es/status` → 三个索引文档数
3. 学生端搜索「番茄」→ 命中，说明走 ES
4. 管理端改一个菜品名，或直接改库：
   ```sql
   UPDATE dish SET dish_name='番茄鸡蛋盖饭ES同步验证', update_time=NOW()
   WHERE dish_name='番茄鸡蛋盖饭';
   ```
5. 等 60 秒（或调 `POST /admin/es/sync` 立即全量）
6. 搜「ES同步验证」→ 命中，证明 **数据库变更已同步到 ES**
7. 停掉 ES，再搜索 → 自动回退 MySQL，系统不崩

## 9. 和 KY KMS 的关系

KY KMS 用 ES 做文档知识库；本项目用同样的“ES 检索 + 数据同步”思路，但索引对象是菜品/店铺/客服知识库，数据源是 MySQL，同步由业务代码控制（而不是文件采集）。

## 10. 生产化注意

- 生产开启 `xpack.security`，不要用 `http://` 明文
- ES 中文分词已使用 IK 插件：索引 `ik_max_word`、查询 `ik_smart`（见 `docs/23-ES-IK分词器配置.md`）；MySQL 全文索引仍使用 ngram 作为降级
- 增量同步只覆盖 `update_time` 变更；物理删除需借助软删除标记或手动全量
- 数据量上来后可用 Logstash / Canal 做 CDC，替换应用内同步
