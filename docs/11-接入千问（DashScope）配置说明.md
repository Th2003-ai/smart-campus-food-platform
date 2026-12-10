# 11 接入通义千问（阿里云百炼 DashScope）配置说明

> 目标：把「AI 智能客服」等 AI 能力接到通义千问上。
> 结论：**不需要改一行 Java 代码**，只改配置即可。

---

## 一、为什么只改配置就能接

项目里的所有 AI 能力都走同一个客户端 `modules/ai/client/LlmClient`，它按 **OpenAI 兼容协议**发请求：

```
POST {campus.ai.api-url}
Authorization: Bearer {campus.ai.api-key}
Body: { "model": ..., "temperature": ..., "max_tokens": ..., "messages": [...] }
```

解析的也是 `choices[0].message.content`。

阿里云百炼（DashScope）提供 **OpenAI 兼容模式**端点，两种写法都行：

```
# 业务空间专属域名（控制台「API Key」页直接给出，推荐，2026-09 后新特性只在这里）
https://ws-xxxxxxxx.cn-beijing.maas.aliyuncs.com/compatible-mode/v1/chat/completions

# 公共 DashScope 域名（2026-09-30 起进入维护态，仍可调用但不再更新）
https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions
```

> 注意：控制台里显示的是「按量付费 Base URL」，只到 `/compatible-mode/v1`，
> 配置值时要在后面补上 `/chat/completions`。

协议一致，所以只需把「地址 / 模型 / Key」换掉。换完以后，下面这些功能一起从「降级兜底」变成「真模型」：

| 能力 | 接口 | 服务类 |
| --- | --- | --- |
| 智能客服（多轮 + 知识库 + 订单上下文 + 转工单） | `POST /api/ai/chat` | `ChatbotService` |
| AI 自然语言点餐 | `POST /api/ai/order` | `NlOrderService` |
| 语义搜索 | `POST /api/ai/search` | `SemanticSearchService` |
| 个性化推荐理由 | `GET /api/ai/recommend` | `RecommendService` |
| 饮食分析 | `GET /api/ai/diet-report` | `DietAnalysisService` |
| 商户评价分析 / 经营分析 | `/api/merchant/ai/*` | `ReviewAnalysisService` / `BusinessAnalysisService` |

---

## 二、三步接入

### 1. 拿 API Key

阿里云百炼控制台 <https://bailian.console.aliyun.com/> → 「API-KEY」→ 新建，形如 `sk-xxxxxxxx`。
新账号有免费额度，课程演示完全够用。

### 2. 填配置（二选一）

**方式 A：环境变量（推荐，Key 不落文件）**

```powershell
$env:DASHSCOPE_API_KEY = "sk-你的Key"
cd backend
mvn spring-boot:run
```

**方式 B：写进本机私有配置**

`backend/src/main/resources/application-local.yml`（已在 `.gitignore`，不会提交）：

```yaml
campus:
  ai:
    enabled: true
    provider: dashscope-qwen
    api-url: https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions
    api-key: sk-你的Key
    model: qwen-plus
    timeout-ms: 30000
```

> 该文件已经按千问配好，`api-key` 目前读环境变量；不想动环境变量就把值直接填进去。

### 3. 重启后端并验证

```powershell
# 1) 登录拿 token（学生演示号）
$login = Invoke-RestMethod -Uri "http://127.0.0.1:8080/api/auth/login" -Method Post `
  -ContentType "application/json" -Body '{"username":"20210001","password":"Stu@Campus2026"}'
$h = @{ Authorization = "Bearer $($login.data.token)"; "Content-Type" = "application/json" }

# 2) 问一句客服
$r = Invoke-RestMethod -Uri "http://127.0.0.1:8080/api/ai/chat" -Method Post -Headers $h `
  -Body '{"message":"我的订单多久能送到？"}'
$r.data.modelVersion   # dashscope-qwen:qwen-plus
$r.data.fallback       # false = 真模型在答；true = 仍走知识库兜底
$r.data.answer
```

**判定标准**：`modelVersion = dashscope-qwen:qwen-plus` 且 `fallback = false` 才算真正接上。
`fallback = true` 说明 `LlmClient.available()` 为 false —— 99% 是 Key 没读到（环境变量没生效 / 改了文件没重启）。

---

## 三、模型怎么选

| 模型 | 特点 | 建议 |
| --- | --- | --- |
| `qwen-plus` | 质量与速度平衡 | **默认推荐** |
| `qwen-turbo` | 最便宜、最快 | 只做演示、预算紧 |
| `qwen-max` | 最强，价格高 | 答辩要效果、不在乎成本 |
| `qwen-flash` | 轻量 | 高频短问答 |

切换只改 `campus.ai.model`（或环境变量 `LLM_MODEL`），无需改代码。

---

## 四、当前状态（2026-11-30 实测）

| 项 | 结果 |
| --- | --- |
| 端到端可达性 | 业务空间专属域名 + 公共 DashScope 域名均可用（假 Key 返回 401） |
| 配置是否生效 | 重启后 `/api/ai/chat` 返回 `modelVersion = dashscope-qwen:qwen-plus` |
| 真实回答 | **已接通**：`fallback = false`，知识与订单类问题均由 qwen-plus 回答 |
| 转人工 | 投诉类问题返回 `needTicket = true`，`ticket` 表新增 1 条工单 |
| 前端客服页 | `/student/chat` 发送问题后正常显示模型回答（无打字机效果，整段返回） |
| 未配 Key 时的降级 | 命中知识库返回知识库答案，未命中自动建工单（`needTicket = true`） |

---

## 五、常见问题

| 现象 | 原因 / 处理 |
| --- | --- |
| `401 invalid_api_key` | Key 错、复制带了空格，或不是百炼的 Key |
| `404 model not found` | 模型名写错；兼容模式下应写 `qwen-plus` 这类**不带** `dashscope/` 前缀的名字 |
| `AI 服务暂时不可用` | 看后端日志 `大模型调用失败`；多为超时（`timeout-ms` 调大到 30000）或网络不通 |
| `429` | 免费额度/并发限流，换 `qwen-turbo` 或稍后再试 |
| 明明配了 Key 还是讲解知识库答案 | 回答被知识库命中优先返回（设计如此）；问知识库没有的问题再看 `fallback` |
| 回答里有 `[NEED_TICKET]` 残留 | 说明提示词被改动过；`ChatbotService` 会在返回前剥离该标记 |

---

## 六、流式输出（SSE）与「思考模式」

### 7.1 为什么要点掉思考模式

`qwen3.x` 默认带思考（reasoning），客服/点餐这种任务不需要推理，实测差异巨大：

| 配置 | 单次延迟 | 消耗 Token |
| --- | --- | --- |
| 默认（开思考） | 3.9 s | 212 |
| `enable_thinking: false` | **1.3 s** | **38** |

AI 点餐（长提示词）从 **24.7 s → 3.9 s**。配置项：`campus.ai.thinking: false`
（不配置则不下发该参数，兼容不支持它的模型，避免 400）。

### 7.2 流式接口

| 接口 | 事件 | 说明 |
| --- | --- | --- |
| `POST /api/ai/chat/stream` | `delta` / `done` / `error` | 客服回答边生成边推；`done` 带 `sessionId`、`needTicket`、`knowledge` |
| `POST /api/ai/order/stream` | `delta` / `done` / `error` | 先推推荐语；`done` 带完整 `AiOrderResponse`（菜品、条件、fallback） |

实现要点：

- 后端 `LlmClient.chatStream()` 直接消费上游 SSE（`stream: true`），逐段回调；
- 控制器用 `SseEmitter` + `CompletableFuture` 把生成放到异步线程，避免占用请求线程；
- `UserContext` 是 ThreadLocal，异步前先取出 `userId` 再传进去；
- AI 点餐要求模型按「推荐语 + `###JSON###` + JSON」三段输出，JSON 段不推给前端，
  解析完再随 `done` 一次性给菜品卡片；
- `[NEED_TICKET]` 标记可能被拆在多个增量里，服务端末尾留出标记长度再推，最后统一剥离；
- 前端 `api/ai.ts` 用 `fetch` + `ReadableStream` 解析 SSE（axios 不支持增量），
  `Chat.vue` / `AiOrder.vue` 先插入空气泡，`delta` 到了就追加文本，`done` 到了再补卡片/工单提示；
- 流式失败会**自动退回普通接口**，不会白屏。

### 7.3 实测（2026-11-30）

```
POST /api/ai/order/stream  总耗时 3,898ms  delta=5  done=1
页面采样：t+2s 出现推荐语（29 字）t+4s 出现 2 个菜品卡片
```

---

## 七、安全约定

- Key **只存在后端**（`application-local.yml` 或环境变量），前端永远拿不到，也不会出现在接口响应里；
- 不要把 Key 写进 `application.yml` / `application-dev.yml` / 任何 `.vue`、`.ts` 文件（这些会提交）；
- `application-local.yml` 已被 `.gitignore` 忽略，换机器时需重新填。

---

## 八、后续可增强

1. **流式输出**：目前是「整段返回」，前端没有打字机效果；需要新增 SSE 端点（`SseEmitter`）+ 前端 `EventSource`。
2. **客服对话落库**：`ChatbotService.appendContext` 仍有 `TODO(成员3)`，目前只存 Redis，管理端看不到历史会话；需写入 `ai_chat_session` / `ai_chat_message`。
3. **模型参数后台可调**：现在改模型要改配置重启，可复用管理端「系统配置」把它做成热更新。
