# 性能测试说明

## 1. 如何查看结果

### 方式一：浏览器可视化看板（推荐）

直接双击打开：

```
perf/性能测试可视化看板.html
```

包含：

- 只读接口 TPS / P95 趋势图
- 写接口（并发加购）TPS / P95 趋势图
- 多用户并发下单结果表
- 各场景结论与限制说明

### 方式二：Word 报告

```
perf/性能测试报告.docx
```

第九章为 2026-12-16 补充的写接口与多用户下单测试，第十章为抢单测试，第十一章为 WebSocket 测试。

### 方式三：Excel

```
perf/results/summary.csv
```

可用 Excel 打开，按 `run`、`label` 筛选。

### 方式四：JMeter GUI 查看原始 JTL

1. 启动 `D:\SE\apache-jmeter-5.6.3\bin\jmeter.bat`
2. 打开 `perf/read-plan.jmx` 或 `perf/write-plan.jmx`
3. 右键线程组 → Add → Listener → **Aggregate Report / Response Time Graph / View Results Tree**
4. 点击监听器的 **Browse...** 打开 `perf/results/*.jtl`
5. 注意：GUI 只用于查看；正式压测用 `-n` 命令行模式

## 2. 测试脚本

| 文件 | 用途 |
|---|---|
| `read-plan.jmx` | 只读接口：店铺列表 + 菜品搜索 |
| `login-plan.jmx` | 登录接口基准 |
| `write-plan.jmx` | 写接口：并发加购（含 200ms 思考时间） |
| `order-plan.jmx` | 多用户下单：加购 + 自取下单（需要 token CSV） |
| `grab-plan.jmx` | 骑手并发抢单（需要 rider-tokens CSV，20 个骑手抢 20 个不同订单） |
| `ws-test.mjs` | WebSocket 功能 + 50/100/200 并发连接、心跳、广播推送测试（Node.js 24） |
| `append_ws_report.py` | 追加 WebSocket 章节和图表到完整版报告/看板 |
| `analyze.py` | 读取只读测试 JTL 汇总 |
| `make_report.py` | 生成只读测试报告 |
| `build_write_report.py` | 生成写测试图表、追加报告章节、生成 HTML 看板 |

## 3. 重跑命令

### 只读接口

```powershell
cd D:\SE\smart-campus-food-platform-main
D:\SE\apache-jmeter-5.6.3\bin\jmeter.bat -n -t perf\read-plan.jmx `
  -l perf\results\read-100.jtl -Jthreads=100 -Jduration=15 -Jport=8081
```

### 写接口（需要登录 token）

```powershell
# 先用学生账号登录取得 token
$login = Invoke-RestMethod "http://127.0.0.1:8081/api/auth/login" -Method Post `
  -ContentType "application/json" -Body '{"username":"20210001","password":"Stu@Campus2026"}'
$token = $login.data.token

D:\SE\apache-jmeter-5.6.3\bin\jmeter.bat -n -t perf\write-plan.jmx `
  -l perf\results\write-50.jtl -Jthreads=50 -Jduration=15 -Jport=8081 "-Jtoken=$token"
```

### 多用户下单

`order-plan.jmx` 需要 `perf/results/order-tokens.csv`（第一列 `token`）。测试时会临时创建 10 个 `perf01~perf10` 学生账号并生成 token，测试后已删除测试数据和 token 文件，避免把登录凭证提交到仓库。

如要重跑：

1. 准备 10 个测试学生账号
2. 逐个登录生成 token，写入 `perf/results/order-tokens.csv`
3. 启动后端后运行：

```powershell
D:\SE\apache-jmeter-5.6.3\bin\jmeter.bat -n -t perf\order-plan.jmx `
  -l perf\results\order-10.jtl -Jthreads=10 -Jduration=8 -Jport=8081
```

## 4. 结果摘要

### 只读接口

| 并发 | TPS | 平均(ms) | P95(ms) | 错误率 |
|---|---|---|---|---|
| 1 | 98.1 | 9.9 | 14 | 0% |
| 50 | 292.8 | 164.9 | 202 | 0% |
| 100 | 379.6 | 254.1 | 303 | 0% |
| 200 | 472.9 | 406.9 | 447 | 0% |
| 500 | 484.0 | 980.9 | 1085 | 0.6% |

### 并发加购（200ms 思考时间）

| 并发 | 样本 | TPS | 平均(ms) | P95(ms) | 错误率 |
|---|---|---|---|---|---|
| 1 | 65 | 4.5 | 17.8 | 17 | 0% |
| 10 | 635 | 43.5 | 19.0 | 26 | 0% |
| 20 | 1329 | 90.4 | 6.5 | 10 | 0% |
| 50 | 3318 | 225.2 | 8.3 | 13 | 0% |

### 多用户并发下单

| 接口 | 样本 | TPS | 平均(ms) | P95(ms) | 错误率 |
|---|---|---|---|---|---|
| POST /api/cart | 30 | 5.3 | 19.3 | 49 | 0% |
| POST /api/orders | 26 | 5.0 | 43.5 | 100 | 0% |

说明：下单测试受每用户 10 单/分钟限流和 1.2 秒思考时间约束，不能当作服务端写能力上限。

### 抢单（20 骑手并发抢 20 个不同订单）

| 场景 | 并发 | 样本 | TPS | 平均(ms) | P95(ms) | 错误率 |
|---|---|---|---|---|---|---|
| POST /api/rider/grab/{orderId} | 20 | 20 | 23.2 | 67.6 | 187 | 0% |

另有同单竞争测试：20 个骑手并发抢 1 单，1 个成功、19 个返回业务错误码 40002（订单已被抢走），
无重复绑定骑手，说明 Redis 分布式锁 + 数据库条件更新的互斥正确。

### WebSocket 功能与连接测试

工具：Node.js 24 内置 WebSocket，脚本 `ws-test.mjs`，结果 `results/ws-test.json`。

| 项目 | 结果 |
|---|---|
| 无 token 握手 | 拒绝 |
| 错误 token 握手 | 拒绝 |
| ping/pong 心跳 | 通过，RTT 4ms |
| 客服消息实时推送 | 通过，延迟 29ms |
| 跨实例广播（8081 连接、8082 发消息） | 通过，延迟 96ms |
| 50 连接 | 50 建立成功，ping 50/50，广播收到 50/50 |
| 100 连接 | 100 建立成功，ping 100/100，广播收到 100/100 |
| 200 连接 | 200 建立成功，ping 200/200，广播收到 200/200 |

200 连接时：连接平均 113ms、连接 P95 114ms、推送 P95 29ms。

## 5. 限制

- 加购测试为同一演示学生的同一购物车行，体现的是热点行更新场景
- 未覆盖支付回调、抢单、WebSocket 推送
- 无思考时间的高并发写测试（50~500 线程）出现 JMeter 客户端 `BindException`（本机临时端口耗尽），不作为服务端结论
- 500 并发只读测试有 46 个连接错误，属于连接层限制而非 CPU/内存

## 6. 环境

Windows、24 逻辑核、15.8GB 内存；MySQL 8、Redis 5、Elasticsearch 8.11；后端 8081；
CDC、Kafka、RabbitMQ 关闭；JMeter 与后端同机。
