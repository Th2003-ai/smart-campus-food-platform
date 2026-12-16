# ES IK 分词器配置与验证

## 1. 插件版本

必须与 Elasticsearch 版本严格一致。本项目 ES 为 **8.11.1**，IK 插件使用：

```
https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-8.11.1.zip
```

下载后解压到：

```
D:\SE\elasticsearch-8.11.1\plugins\analysis-ik\
```

目录内应直接能看到 `plugin-descriptor.properties`、`elasticsearch-analysis-ik-8.11.1.jar`、`config/`。

> 机器上 ES 版本不同就换对应版本号，插件跨小版本装不上。本机另有一份 **ES 8.14.3**：插件包为
> `https://get.infini.cloud/elasticsearch/analysis-ik/8.14.3`（GitHub release 里 8.14.x 没有资产），
> 解压到 `D:\SE\tools\elasticsearch-8.14.3\plugins\ik`，`_cat/plugins` 显示 `analysis-ik 8.14.3` 即成功。
> 容器化时由 `deploy/docker/elasticsearch/Dockerfile` 在镜像构建阶段装好（插件包随仓库携带，不依赖外网）。

## 2. 安装步骤（Windows）

```powershell
# 1) 停止 Elasticsearch
Stop-Process -Id (Get-NetTCPConnection -LocalPort 9200).OwningProcess -Force

# 2) 下载 IK 8.11.1
Invoke-WebRequest -Uri "https://release.infinilabs.com/analysis-ik/stable/elasticsearch-analysis-ik-8.11.1.zip" `
  -OutFile "D:\SE\elasticsearch-analysis-ik-8.11.1.zip"

# 3) 解压到插件目录
$dst = "D:\SE\elasticsearch-8.11.1\plugins\analysis-ik"
if (Test-Path $dst) { Remove-Item $dst -Recurse -Force }
New-Item -ItemType Directory -Force -Path $dst | Out-Null
Expand-Archive "D:\SE\elasticsearch-analysis-ik-8.11.1.zip" -DestinationPath $dst -Force

# 4) 启动 ES
D:\SE\elasticsearch-8.11.1\bin\elasticsearch.bat
```

验证插件：

```powershell
Invoke-RestMethod "http://127.0.0.1:9200/_cat/plugins?format=json"
```

应看到 `analysis-ik`。

## 3. 分析效果

```powershell
$body = '{"analyzer":"ik_max_word","text":"番茄牛腩盖饭"}'
Invoke-RestMethod "http://127.0.0.1:9200/_analyze" -Method Post `
  -ContentType "application/json; charset=utf-8" `
  -Body ([Text.Encoding]::UTF8.GetBytes($body))
```

`ik_max_word` 会切成中文词而不是单字；索引写入 `ik_max_word`，查询使用 `ik_smart`。

## 4. 代码配置

在 `DishDoc`、`ShopDoc`、`KnowledgeDoc` 的文本字段上：

```java
@Field(type = FieldType.Text, analyzer = "ik_max_word", searchAnalyzer = "ik_smart")
```

`EsSyncService.recreate()` 改为：

```java
index.delete();
index.createWithMapping();   // 使用 @Field 的 IK analyzer 与字段类型生成显式 mapping
```

`id`、`shopId` 声明为 `Keyword`，精确过滤和 `search_after` 排序使用；`EsSearchService` 中对应的 `shopId.keyword` / `id.keyword` 已改为 `shopId` / `id`。

## 5. 重建索引

先启动后端，再用管理员登录，调用：

```powershell
POST http://127.0.0.1:8081/api/admin/es/sync
```

或访问管理端「搜索同步」页面执行全量重建。重建后检查 mapping：

```powershell
Invoke-RestMethod "http://127.0.0.1:9200/campus_dish/_mapping"
```

`dishName` 应为：

```json
{
  "type": "text",
  "analyzer": "ik_max_word",
  "search_analyzer": "ik_smart"
}
```

## 6. 兼容性

- 未安装 IK 插件时 ES 无法创建这些索引；必须先装插件，或者临时把 analyzer 改回 `standard`。
- 降级方案仍然是 MySQL 的 `FULLTEXT ... WITH PARSER ngram`，ES 关闭/不可用时搜索自动走 MySQL。
- IK 支持扩展词典，可在 `plugins/analysis-ik/config/IKAnalyzer.cfg.xml` 中配置自定义词典，然后重启 ES。
