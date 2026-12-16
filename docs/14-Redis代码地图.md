# 14 Redis 代码地图（全量位置）

> 用途：答辩时"Redis 相关代码在哪"要能 10 秒指到。
> 统计口径：`backend/src/main/java` 全量扫描（RedisTemplate / StringRedisTemplate / RedisKeys / Lua 脚本 / RedisConnection）。
> 结论：**23 个类直接操作 Redis**，**31 个已登记 Key**（其中 2 个未使用）+ **2 个未登记在 `RedisKeys` 的硬编码 Key**。

---

## 一、三层结构（先建立地图感）

```
第 1 层 配置         config/RedisConfig.java、application-dev.yml、pom.xml
                     ↓ 提供 RedisTemplate / StringRedisTemplate
第 2 层 Key 定义     common/constant/RedisKeys.java（31 个常量，唯一命名处）
                     ↓ 被业务类引用
第 3 层 业务使用     23 个类：权限缓存 / 看板 / 客服 / 商品缓存 / 榜单 / 抢单 / 队列 / 限流 / 锁
```

---

## 二、第 1 层：配置（3 个文件）

| 文件:行 | 内容 | 要能讲的话 |
|---|---|---|
| `backend/pom.xml:60` | `spring-boot-starter-data-redis` | 默认 Lettuce 客户端 |
| `config/RedisConfig.java:34` | 声明 `RedisTemplate<String,Object>` | 自己定制了序列化，不是用默认 JDK 序列化 |
| `config/RedisConfig.java:38-45` | Key 用 `StringRedisSerializer`，Value 用 `GenericJackson2JsonRedisSerializer` | **redis-cli 里能直接看懂**，不会是一堆 `\xac\xed` |
| `config/RedisConfig.java:50-60` | ObjectMapper 开 `activateDefaultTyping` | 反序列化能还原成原对象（代价：JSON 里带 `@class`） |
| `application-dev.yml:36-40` | `host/port/database/password` 全走环境变量 `${REDIS_HOST:localhost}` | 换机不用改代码 |

**为什么同时存在两个模板？**
- `RedisTemplate<String,Object>`：存对象（菜品详情、权限集合），值自动 JSON 序列化。
- `StringRedisTemplate`：存纯字符串（锁 token、ZSet member、计数），因为 **Lua 脚本里的参数必须是字符串**，而且 `redis-cli` 排查时不用反序列化。

---

## 三、第 2 层：Key 总表（`RedisKeys.java`，31 个）

| # | Key 模式 | 类型 | TTL | 用途 | 定义行 | 主要使用方 |
|---|---|---|---|---|---|---|
| 1 | `auth:token:blacklist:{token}` | String | 剩余有效期 | 退出登录 Token 黑名单 | 14 | `AuthService:357/373` |
| 2 | `auth:perm:{role}` | String(JSON) | 30 min | 角色权限码集合 | 17 | `PermissionService:180/421` |
| 3 | `auth:perm:user:{userId}` | String(JSON) | 30 min | 用户最终权限（角色+个体覆盖） | 20 | `PermissionService:259/402` |
| 4 | `cache:role:all` | String(JSON) | 10 min | 角色字典（登录/注册用） | 23 | `RoleService:71/323/336/345` |
| 5 | `cache:shop:hot` | **ZSet** | — | 热门店铺（score=月销量） | 26 | `HotRankService:188/191` |
| 6 | `cache:dish:hot` | **ZSet** | — | 热门菜品 | 29 | `HotRankService:108/111/210`、`AdminMonitorController:107` |
| 7 | `cache:shop:hot:list` | String(JSON) | 5 min ±抖动 | 店铺榜明细（省回表） | 32 | `HotRankService:114/166/224` |
| 8 | `cache:dish:hot:list` | String(JSON) | 5 min ±抖动 | 菜品榜明细 | 35 | `HotRankService:114/137/210` |
| 9 | `cache:dish:detail:{id}` | String(JSON) | 10 min ±20% | 菜品详情（Cache Aside） | 38 | `DishService:93/111/216/516` |
| 10 | `cache:dish:null:{id}` | String | 60 s | **空值缓存防穿透** | 46 | `DishService:94/193/205` |
| 11 | `cache:dict:{table}` | String(JSON) | 常驻（手动刷新） | 字典预热 | 49 | `DictCacheService:96` |
| 12 | `cache:shop:detail:{id}` | String(JSON) | 10 min | 店铺详情 | 52 | `ShopService:72/73/81/175` |
| 13 | `cache:merchant:hot:{shopId}:{days}:{limit}` | String(JSON) | 5 min | 店内热销榜（商户看板） | 60 | `DishService:299/303/318` |
| 14 | `delivery:grab:pool` | **ZSet** | — | 骑手抢单池（score=出餐时间） | 63 | `OrderService:738/744`、`DeliveryService:146` |
| 15 | `lock:order:grab:{orderId}` | String | 10 s | 抢单分布式锁 | 66 | `DeliveryService:106/109`（Lua 释放 `:80-87`） |
| 16 | `order:timeout:queue` | **ZSet** | — | 订单超时延时队列（score=到期时间） | 78 | `OrderTimeoutQueue:83/93/152/158` |
| 17 | `lock:dish:cache:{id}` | String | 5 s | **缓存击穿互斥锁** | 85 | `DishService:126/129` |
| 18 | `lock:dish:stock:{id}` | — | — | ⚠️ **定义了但全项目没人用** | 88 | 无 |
| 19 | `rider:online:{id}` | String | 心跳续期 | 骑手在线状态 | 91 | `RiderOnlineService:65/81/93/103` |
| 20 | `rider:location:{id}` | String("lat,lng") | 2 min | 骑手实时位置 | 94 | `DeliveryTrackService:76/108` |
| 21 | `rider:delivering:{id}` | — | — | ⚠️ **定义了但全项目没人用** | 97 | 无 |
| 22 | `ai:chat:context:{userId}:{sessionId}` | String(JSON 数组) | 60 min | 客服多轮上下文 | 100 | `ChatbotService:392/412/419` |
| 23 | `ai:recommend:{userId}:{scene}:{size}` | String(JSON) | 10 min | 推荐结果缓存 | 103 | `RecommendService:63/66/125` |
| 24 | `rate:{name}:{subject}:{窗口序号}` | String | 窗口长度 | 接口限流计数 | 111 | `RateLimitInterceptor:83/87/157`（Lua） |
| 25 | `idempotent:order:{userId}:{requestId}` | String | 5 min | 下单幂等（PROCESSING/订单ID） | 119 | `OrderService:128/133/142/158/196` |
| 26 | `lock:task:{taskName}` | String | 5 min | 定时任务分布式锁 | 131 | `TaskLock:52/66`（Lua 释放） |
| 27 | `order:timeout:try:{orderId}` | String(计数) | 1 h | 超时任务重试次数 | 139 | `OrderTimeoutQueue:192/194/206` |
| 28 | `order:timeout:dead` | **ZSet** | — | 死信队列（仅运维观察） | 146 | `OrderTimeoutQueue:114` |
| 29 | `ai:kb:hit` | **Hash** | — | 知识库命中计数（kbId→次数） | 158 | `ChatbotService:337`、`KnowledgeHitFlushTask:67/113` |
| 30 | `ai:search:{md5}` | String(JSON) | 10 min | 语义搜索缓存（防重复付费） | 161 | `SemanticSearchService:117/133/158` |
| 31 | `cache:dashboard:overview` | String(JSON) | 60 s | 管理看板总览 | 164 | `DashboardService:56/71` |

### 两个没走 `RedisKeys` 的硬编码 Key（可当"待改进"讲）

| Key | 位置 | TTL |
|---|---|---|
| `auth:gpriv:{userId}` | `GroupPermissionService:48` `CACHE_KEY` | 30 min |
| `ai:ticket:{sessionId}:{hash}` | `ChatbotService:362` `dedupeKey` | 10 min |

`RedisKeys` 类注释写的是"禁止在各模块中散落硬编码字符串"，这两处属于漏登记 —— 被问到时如实说，比被老师 `grep` 出来强。

---

## 四、第 3 层：23 个业务类（按"是不是你的"分组）

### A. 你负责的（成员3：管理员端 + AI 客服/知识库）—— 必须先讲这一组

| 文件 | 关键行 | 做什么 |
|---|---|---|
| `modules/admin/service/PermissionService.java` | 83（TTL 30min）、180、184、205、259、261、286、402、421 | 角色权限 + 用户个体权限缓存；授权后精确失效 |
| `modules/admin/service/RoleService.java` | 71、72、323、336、345、354 | 角色字典缓存 10 min；改角色时连带清 `auth:perm:{role}` |
| `modules/admin/service/GroupPermissionService.java` | 48、49、80-117 | 用户组权限缓存（`auth:gpriv:`） |
| `modules/admin/service/DashboardService.java` | 56、71 | 看板总览 60 s 缓存（`campus.dashboard.cache-seconds`） |
| `modules/admin/service/DashboardWarmupTask.java` | 整个类 | 每 5 分钟重算并回填看板缓存 |
| `modules/admin/controller/AdminMonitorController.java` | 43、65-84、107 | 直连 `RedisConnection` 读 `INFO stats/memory/clients` + `DBSIZE`，算命中率、内存、连接数 |
| `modules/cache/controller/CacheOpsController.java` | 44、54、66、73、84、90 | 管理端缓存运维：热 key TopN、字典刷新、缓存 vs 直查库对比 |
| `modules/cache/service/DictCacheService.java` | 64-76、96 | 启动预热字典 → Redis（常驻） |
| `modules/cache/service/CacheSwitch.java` | 27、31、37、47、55 | 防穿透开关 + Redis 可用性降级标记 |
| `modules/ai/service/ChatbotService.java` | 337、362-365、392、412、419 | 知识库命中 HINCRBY、工单去重 SETNX、会话上下文读写清 |
| `modules/ai/task/KnowledgeHitFlushTask.java` | 67、113 | 每 5 分钟把 `ai:kb:hit` 批量回写 `knowledge_base.hit_count` |
| `modules/cache/service/HotKeyTracker.java` | 31 | ⚠️ **这个是纯内存 `ConcurrentHashMap`，不是 Redis**，别答错 |

### B. 成员1 的（AI 点餐/搜索/推荐，你能说"接口约定"即可）

| 文件 | 关键行 | Key |
|---|---|---|
| `modules/ai/service/SemanticSearchService.java` | 48、117、133、158 | `ai:search:{md5}`，10 min |
| `modules/ai/service/RecommendService.java` | 42、63、66、125 | `ai:recommend:*`，10 min |

### C. 成员4 的（平台基础 / 订单 / Redis 底座）

| 文件 | 关键行 | 内容 |
|---|---|---|
| `config/RedisConfig.java` | 34-60 | 序列化配置 |
| `common/constant/RedisKeys.java` | 全文 165 行 | 31 个 Key |
| `security/RateLimitInterceptor.java` | 60-61（Lua）、83、87、157 | 限流：`INCR + 首次 EXPIRE` 原子脚本 |
| `modules/user/service/AuthService.java` | 357、373 | Token 黑名单（退出登录） |
| `modules/order/service/OrderService.java` | 128、133、142、158、196、738、744 | 下单幂等 + 抢单池维护 |
| `modules/order/service/OrderTimeoutQueue.java` | 62、83-206 | 超时延时队列 + 重试计数 + 死信 |
| `modules/task/support/TaskLock.java` | 34-66 | 任务锁（SETNX + Lua 校验 token 释放） |
| `modules/delivery/service/DeliveryService.java` | 80-87（Lua）、106-110、146 | 抢单锁 + 安全释放 |
| `modules/delivery/service/RiderOnlineService.java` | 65-103 | 骑手在线心跳 |
| `modules/delivery/service/DeliveryTrackService.java` | 76-79、108、221、258 | 位置上报（2 min）+ 轨迹缓存（10 min） |

### D. 成员2 / 公共

| 文件 | 关键行 | 内容 |
|---|---|---|
| `modules/dish/service/DishService.java` | 47、93-94、111-225、299-318、516 | 菜品详情 Cache Aside、空值防穿透、击穿互斥锁、TTL 抖动、店内热销 |
| `modules/shop/service/ShopService.java` | 42、72-81、175 | 店铺详情 Cache Aside |
| `modules/rank/service/HotRankService.java` | 57、83-224 | 热榜 ZSet + 明细 List，5 min ±抖动 |
| `modules/cache/service/CacheWarmupService.java` | 全文 | 启动预热热榜/热点业务数据 |

---

## 五、答辩要能讲的 5 个实现点

1. **两个模板的分工**：对象用 `RedisTemplate<String,Object>`（JSON 值），锁/计数/ZSet member 用 `StringRedisTemplate`（Lua 参数必须字符串）。
2. **Cache Aside**：读缓存→未命中查库→回填；写库后**删**缓存（`DishService:516`、`ShopService:175`、`PermissionService:421`），不是更新缓存。
3. **三大问题各在哪**：穿透 = `cache:dish:null:`（60 s）+ `CacheSwitch` 开关；击穿 = `lock:dish:cache:` 互斥锁（5 s）；雪崩 = TTL ±20% 抖动（`DishService:217` `jitterMinutes`）。
4. **Lua 三处**：限流 `RateLimitInterceptor:60`、抢单锁释放 `DeliveryService:80`、任务锁释放 `TaskLock:34`。为什么用 Lua：`GET + 比对 + DEL` 必须原子，否则会误删别人的锁。
5. **管理端能看见 Redis**：`GET /admin/monitor/overview` 返回命中率/键数/内存/连接数（`AdminMonitorController:65-84`），演示时可以一边刷页面一边看 `keyspace_hits` 涨。

---

## 六、现场可用的 redis-cli 命令

```bash
redis-cli ping
redis-cli DBSIZE
redis-cli --scan --pattern 'cache:dish:detail:*' | head
redis-cli TTL cache:dish:detail:DI0000000000000000000000000002      # 8~12 分钟之间
redis-cli GET cache:dashboard:overview | head -c 200
redis-cli ZREVRANGE cache:dish:hot 0 4 WITHSCORES
redis-cli HGETALL ai:kb:hit
redis-cli ZRANGE order:timeout:queue 0 -1 WITHSCORES
redis-cli --scan --pattern 'lock:*'
redis-cli INFO stats | findstr keyspace
```

---

## 七、三个必须知道的坑

1. **验证码不在 Redis 里。** 后端没有 captcha 接口，图形验证码和短信验证码全是前端本地生成/校验（`frontend/src/utils/captcha.ts`、`utils/smsCode.ts`，`Login.vue:297`）。评分表提到"Redis 存验证码"是**通用说法**，本项目没做 —— 千万别顺口说"验证码存 Redis，TTL 5 分钟"，老师一搜 0 结果。
2. **`lock:dish:stock:` 和 `rider:delivering:` 是死常量**（`RedisKeys.java:88/97`），全项目没人引用。库存正确性其实靠 `DishMapper.deductStock` 的条件更新，不靠这把锁 —— 这点讲清楚反而是加分（"我们没用多余的锁"）。
3. **`auth:gpriv:` 和 `ai:ticket:` 没登记进 `RedisKeys`**，与类注释的约定不一致，属可改进项。

---

## 八、一句话总结

> 配置在 `RedisConfig`，命名在 `RedisKeys`（31 个），
> **你的**在 `PermissionService / RoleService / GroupPermissionService / DashboardService / AdminMonitorController / ChatbotService / KnowledgeHitFlushTask`，
> Lua 在 `RateLimitInterceptor / DeliveryService / TaskLock` 三处。

---

## 九、评分表「内存数据库」5 条 —— 逐条对答

评分表原文（以个人为单位考核，要求通过业务功能体现）：

> (1) redis 存放热点数据，包括静态热点和查询热点
> (2) redis 启动成功，基本设置数据分布式存储策略（存放验证码等公共资源，解决分布式系统问题）
> (3) Redis 的过期策略
> (4) Redis 缓存与数据库同步设置思想
> (5) 缓存三大问题的处理策略

### (1) 热点数据：要能分成"静态热点 / 查询热点"两类各举 2 个

| 类型 | 判断标准 | 项目里的例子 | 证据 |
|---|---|---|---|
| **静态热点**（写少读多、可启动预热、常驻） | 数据几乎不变，变了手动刷新 | 字典 `cache:dict:{table}` | `DictCacheService:64-96`（`ApplicationRunner` 启动预热）、`CacheOpsController:73` 手动刷新 |
| | | 角色字典 `cache:role:all` | `RoleService:71/323/336`，10 min |
| | | 权限集合 `auth:perm:{role}`、`auth:perm:user:{id}` | `PermissionService:180/259`，30 min |
| **查询热点**（高 QPS、按 TTL 自然过期） | 每次访问现算太贵，缓存一份 | 菜品详情 `cache:dish:detail:` | `DishService:93/111/211`，10 min ±20% |
| | | 店铺详情 `cache:shop:detail:` | `ShopService:72/81`，10 min |
| | | 热榜 `cache:dish:hot`(ZSet) + `cache:dish:hot:list` | `HotRankService:108-194`，5 min ±抖动 |
| | | 看板总览 `cache:dashboard:overview` | `DashboardService:56/71`，60 s |

**话术**：“静态热点是配置类数据——字典、角色、权限，启动时预热、变更时手动刷新；查询热点是详情页和榜单，按访问频次设 TTL 自动过期。两类不是一个策略：静态热点求‘一直在’，查询热点求‘过期就重算’。”

**能加分的补充**：`HotKeyTracker` 把每次访问的 key 计数（**JVM 内存里的 `ConcurrentHashMap`，不是 Redis**，`HotKeyTracker:31`），管理端 `GET /admin/cache/hotkeys` 看 TopN —— 这是在用数据回答“凭什么说它热”。**别说成 Redis 实现的**。

### (2) 分布式存储策略：我们没有验证码，但有更强的证据

**先承认**：验证码完全在前端本地生成校验（`frontend/src/utils/captcha.ts`、`utils/smsCode.ts`），后端没有 captcha 接口，Redis 里没有验证码 key。

**再给出真正的证据**：项目用脚本启**两个后端实例 8080 / 8081 共用一套 MySQL + Redis**（`deploy/start-instances.ps1:3-11`），Nginx 做负载均衡（`deploy/nginx.conf`）。所以凡是“必须跨实例一致”的状态一律放 Redis，不放 JVM 内存：

| 状态 | Key | 不放本地的后果 |
|---|---|---|
| 登录态退出 | `auth:token:blacklist:{token}` | 在 A 实例退出，请求落到 B 实例还能用 |
| 权限集合 | `auth:perm:{role}` / `auth:perm:user:{id}` | 管理端改权限，只有一台生效 |
| 抢单池 | `delivery:grab:pool` | 两台各有一份池子，订单被重复抢 |
| 限流计数 | `rate:{name}:{subject}:{window}` | 两台各算一份，实际放行量翻倍 |
| 下单幂等 | `idempotent:order:{uid}:{rid}` | 双击提交落到两台，下两单 |
| 超时延时队列 | `order:timeout:queue` | 两边各扫一份，重复取消 |
| 定时任务锁 | `lock:task:{taskName}` | 9 个任务在两台机器上各跑一遍 |

**话术**：“验证码我们没做，但分布式存储策略做了：我们是双实例部署，所以登录态、权限、抢单池、限流、幂等、任务锁这 7 类都必须在 Redis 里，JVM 内存做不到跨实例共享。**如果补验证码，就是 `captcha:{uuid}` 存 5 分钟，登录时取出来比对并删除**——正好是现有 key 设计的自然延伸。”

> 最后这句“延伸设计”很重要：它把“没做”变成“知道怎么做”，分数不会全丢。

### (3) 过期策略：按 TTL 分层，并说清"哪些故意不设 TTL"

| TTL | Key | 为什么是这个数 |
|---|---|---|
| 60 s | `cache:dish:null:{id}` | 空值缓存只挡短时穿透，太长会让新上架菜品延迟可见 |
| 2 min | `rider:location:{id}` | 位置是流水数据，2 分钟没更新就算失效 |
| 5 min | `cache:*:hot:list`、`idempotent:order:*`、`lock:task:*` | 榜单可容忍 5 分钟旧值；幂等/锁只需覆盖一次操作窗口 |
| 10 min | `cache:dish:detail:*`、`cache:shop:detail:*`、`cache:role:all`、`ai:search:*`、`ai:recommend:*` | 详情页可接受 10 分钟最终一致；AI 结果防重复付费 |
| 30 min | `auth:perm:*`、`auth:gpriv:*` | 权限变更不频繁，且有主动失效兜底 |
| 60 min | `ai:chat:context:*` | 会话过期就重开，丢了不影响业务 |
| 1 h | `order:timeout:try:{id}` | 重试计数，覆盖一次失败-回队周期 |
| 按剩余有效期 | `auth:token:blacklist:{token}` | 黑名单只需活到 Token 自然过期（`AuthService:352`） |
| **不过期** | `cache:dict:*`、`cache:dish:hot`、`cache:shop:hot`、`delivery:grab:pool`、`order:timeout:queue/dead`、`ai:kb:hit` | **这些是“业务状态/索引”，不是缓存**：过期=丢数据（抢单池没了、延时队列没了、命中计数没了） |

**话术**：“TTL 不是随便设的：越容易变、越不能错的越短。还有 6 类是刻意不设 TTL 的，因为它们是数据结构的载体，过期就等于丢业务状态，靠写操作或定时任务维护，不靠过期。”

**被问淘汰策略时**：项目代码里**没有**配 `maxmemory` / `maxmemory-policy`。诚实答：“当前数据量小没设上限；生产环境要配 `maxmemory` + `volatile-lru`，因为我们的缓存 key 都有 TTL，用 volatile 系列才不会误删不过期的业务结构。”

### (4) 缓存与数据库同步思想：Cache Aside + 精确失效 + 一致性边界

要讲清 5 句话：

1. **读**：查缓存 → 未命中查库 → 回填（带 TTL）。
2. **写**：**先写库，再删缓存**（`DishService:515` `evictCache`、`ShopService:175`、`PermissionService:402/421`）。不是“更新缓存”。
3. **为什么删不是改**：改缓存要先算新值，期间别人改了库就会写进错值；删只是让下次读重新加载。
4. **为什么先库后删**：反过来会留下“删完、库没写完”的窗口，读请求把旧值回填进去，脏到 TTL 过期。
5. **删失败怎么办**：靠 TTL 兜底。延迟双删 / 订阅 binlog（Canal）**没做**，是演进项，不是遗漏。

**加分点（这条最能拉开差距）**：说清“**哪些数据绝不放缓存**”——库存靠 `DishMapper.deductStock` 条件更新（`WHERE stock >= ?`，判断与扣减同一条 SQL），金额只走 MySQL 事务，Redis 完全不参与。所以“缓存和库不一致”这个话题在我们这里只发生在详情/榜单这类**可容忍旧值**的数据上，一致性窗口 = TTL。

### (5) 缓存三大问题：穿透 / 击穿 / 雪崩各指一处代码

| 问题 | 项目做法 | 代码 |
|---|---|---|
| **穿透**（查不存在的 ID，缓存永远不命中） | 空值缓存 60 s + 运行期开关 | `DishService:107/154/200-209`（`cacheNullValue` 60 s）；`CacheSwitch:19` 开关；`POST /admin/cache/switch/null-cache` |
| **击穿**（热点 key 过期瞬间并发打库） | `SETNX` 互斥锁 5 s + 双重检查 + 未抢到等 50 ms 再读 + 空值再查 | `DishService:126-166`（锁 `:129`，双重检查 `:139`，等待 `:151`，二次空值 `:154`） |
| **雪崩**（大批 key 同时过期） | TTL ±20% 抖动 + 启动预热 + 看板定时预热 | `DishService:525-529` `jitterMinutes`；`HotRankService:57/115`；`CacheWarmupService`；`DashboardWarmupTask` |

**超出三大问题、但很能加分的**：**Redis 挂了会怎样**——`CacheSwitch` 熔断 30 秒（`markRedisDown` `:47`），期间直接查库、不再尝试缓存，避免每个请求都等一次超时（`DishService:98/118-122`）。回答“缓存挂了系统会不会崩”，这是标准答案。

### 两分钟串讲稿（把 5 条串成一个故事）

> “Redis 在我们项目里干四件事：缓存、共享状态、锁、队列。
> 缓存分两类：字典/角色/权限这类**静态热点**启动就预热、变更手动刷新；菜品详情、店铺详情、榜单、看板这类**查询热点**靠 TTL 自然过期。
> 同步策略是 Cache Aside：**先写库、后删缓存**，删失败由 TTL 兜底；库存和金额**完全不进缓存**，正确性靠数据库条件更新和事务。
> 三大问题各有对应手段：**穿透**用 60 秒空值缓存、**击穿**用 5 秒互斥锁加双重检查、**雪崩**用 TTL ±20% 抖动加预热。Redis 整体宕机时熔断 30 秒直接降级查库，接口不会 500。
> 另外我们是双实例部署，所以登录态、权限、抢单池、限流、幂等、定时任务锁这 7 类都放 Redis 而不是 JVM 内存——这就是分布式存储策略。”

### 这一条最容易翻车的两个地方

1. **说“验证码存在 Redis 里，TTL 5 分钟”** —— 项目里没有，一搜就穿帮。要用“我们没做验证码，但分布式共享状态做了这 7 类”的答法。
2. **把 `HotKeyTracker` 说成 Redis 实现** —— 它是 JVM 内存的 `ConcurrentHashMap`（`HotKeyTracker:31`）。被问“热 key 怎么统计的”，答“客户端埋点，进程内计数，不走 Redis”。