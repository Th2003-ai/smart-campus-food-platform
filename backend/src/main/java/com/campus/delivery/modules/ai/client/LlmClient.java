package com.campus.delivery.modules.ai.client;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.common.security.OutboundUrlGuard;
import com.campus.delivery.config.LlmProperties;
import com.campus.delivery.modules.ai.service.AiCallLogService;
import com.campus.delivery.modules.ai.service.AiConfigService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManager;
import org.apache.hc.core5.util.Timeout;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;
import org.springframework.util.StringUtils;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 大模型统一客户端。主责：成员1（点餐/搜索/推荐）与成员3（客服）。
 *
 * <p>职责：
 * <ol>
 *   <li>统一请求构造（模型、温度、Token 上限）与超时控制；</li>
 *   <li>统一解析 OpenAI 兼容格式的响应，取出 message.content；</li>
 *   <li>统一异常转换，避免把上游错误直接抛给前端；</li>
 *   <li>连接池、并发上限、熔断、重试、Token/耗时观测。</li>
 * </ol>
 *
 * <p><b>2026-12 加固说明</b>（对应上一轮评审的问题）：
 * <ul>
 *   <li><b>连接池</b>：原来用 {@code SimpleClientHttpRequestFactory}，每个请求新建 TCP 连接，
 *       流式并发时 FD 会紧张。现在换 httpclient5 池化（总量 40 / 单路由 20）。</li>
 *   <li><b>超时拆分</b>：连接 3 秒、非流式按配置（默认 45 秒）、流式按「两次增量之间的最长间隔」
 *       （默认 60 秒）。原来三者共用 15 秒，整段生成式请求必然超时。</li>
 *   <li><b>熔断与重试</b>：连续失败进入熔断，期间直接降级；5xx/超时做一次退避重试。</li>
 *   <li><b>并发上限</b>：信号量限制同时在途请求，超时直接提示繁忙，避免线程堆积。</li>
 *   <li><b>观测</b>：解析 usage 落 {@code ai_call_log}，含 Token、耗时、错误码。</li>
 *   <li><b>JSON 模式</b>：请求 {@code response_format: json_object}；上游不支持时自动去掉并记忆 10 分钟。</li>
 *   <li><b>流式健壮性</b>：处理 SSE 心跳（冒号开头）、多行 data、上游错误事件、客户端断开。</li>
 * </ul>
 *
 * <p>约定：所有 AI 能力都通过本类访问大模型，业务模块不直接发起 HTTP 调用；
 * API Key 只存在于服务端配置中。
 */
@Slf4j
@Service
public class LlmClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 从连接池取连接的等待上限：超过就说明上游已经堵了，快速失败 */
    private static final int CONNECTION_REQUEST_TIMEOUT_MS = 2000;

    /** 上游不支持 response_format 时，记住多久不再尝试（毫秒） */
    private static final long JSON_MODE_SUPPRESS_MS = 10 * 60_000L;

    /** 获取并发许可的等待时间：超过就提示繁忙，不无限排队 */
    private static final long PERMIT_WAIT_SECONDS = 3L;

    private final LlmProperties properties;
    private final AiConfigService aiConfigService;
    private final AiCallLogService callLogService;
    private final LlmCircuitBreaker circuitBreaker;

    /** 在途请求上限（同时打上游的请求数） */
    private final Semaphore permits;

    /** JSON 模式被上游拒绝的截止时间戳 */
    private final AtomicLong jsonModeSuppressedUntil = new AtomicLong(0L);

    private volatile RestTemplate chatTemplate;
    private volatile RestTemplate streamTemplate;
    private volatile CloseableHttpClient chatHttpClient;
    private volatile CloseableHttpClient streamHttpClient;
    private volatile Timeouts builtTimeouts;

    public LlmClient(LlmProperties properties,
                     AiConfigService aiConfigService,
                     AiCallLogService callLogService,
                     LlmCircuitBreaker circuitBreaker) {
        this.properties = properties;
        this.aiConfigService = aiConfigService;
        this.callLogService = callLogService;
        this.circuitBreaker = circuitBreaker;
        int maxConcurrent = properties.getMaxConcurrent() == null ? 8 : properties.getMaxConcurrent();
        this.permits = new Semaphore(Math.max(1, maxConcurrent));
    }

    // ==================================================================
    // 对外能力
    // ==================================================================

    /** 大模型能力是否可用（未配置 Key / 被停用 / 熔断中时业务需走降级逻辑） */
    public boolean available() {
        return aiConfigService.available();
    }

    /** 当前模型标识，用于 AI 结果落库时记录 model_version */
    public String modelVersion() {
        AiConfigService.Effective cfg = aiConfigService.effective();
        return (StringUtils.hasText(cfg.provider()) ? cfg.provider() : "openai-compatible") + ":" + cfg.model();
    }

    /**
     * 发起一次对话请求（不标注能力，兼容旧调用）。
     *
     * @param systemPrompt 系统提示词（角色设定、输出格式约束）
     * @param userPrompt   用户提示词（业务数据注入）
     * @return 模型返回的文本内容
     */
    public String chat(String systemPrompt, String userPrompt) {
        return chat("generic", systemPrompt, userPrompt);
    }

    /**
     * 发起一次对话请求，并标注能力名（用于 Token/耗时统计）。
     *
     * @param capability   能力标识：nl-order / semantic-search / chatbot / review-analysis ...
     */
    public String chat(String capability, String systemPrompt, String userPrompt) {
        AiConfigService.Effective cfg = requireConfig();
        OutboundUrlGuard.validate(cfg.apiUrl());
        Map<String, Object> body = baseBody(cfg, systemPrompt, userPrompt);
        return execute(capability, cfg, body);
    }

    /**
     * 流式对话：模型每吐出一段文本就回调一次 {@code onDelta}。
     *
     * <p>用于「打字机」体验：AI 点餐与智能客服的首字延迟只有 1~3 秒，
     * 不必等整段生成完（点餐实测整段要 20 秒以上）才返回给前端。
     *
     * <p>实现要点：请求体加 {@code "stream": true}，上游返回 SSE 文本流，
     * 逐行解析 {@code data: {...}} 中的 {@code choices[0].delta.content}。
     * 上游报错、网络中断抛业务异常由调用方降级；客户端断开抛
     * {@link AiStreamAbortedException} 由调用方安静返回。
     */
    public void chatStream(String systemPrompt, String userPrompt, Consumer<String> onDelta) {
        chatStream("generic", systemPrompt, userPrompt, onDelta);
    }

    /** 流式对话（标注能力名） */
    public void chatStream(String capability, String systemPrompt, String userPrompt, Consumer<String> onDelta) {
        AiConfigService.Effective cfg = requireConfig();
        OutboundUrlGuard.validate(cfg.apiUrl());
        ensureTemplates(cfg);
        RestTemplate template = this.streamTemplate;

        Map<String, Object> body = baseBody(cfg, systemPrompt, userPrompt);
        body.put("stream", true);
        // 流式场景不需要、部分服务商也不支持 json_object
        body.remove("response_format");

        if (!circuitBreaker.allow()) {
            throw new BusinessException(60015, "AI 服务暂时不可用（熔断保护中），请稍后重试");
        }

        acquirePermit();
        long start = System.currentTimeMillis();
        StringBuilder full = new StringBuilder();
        StreamUsage usage = new StreamUsage();
        try {
            template.execute(cfg.apiUrl(), HttpMethod.POST,
                    request -> {
                        request.getHeaders().addAll(headers(cfg));
                        request.getBody().write(MAPPER.writeValueAsBytes(body));
                    },
                    response -> {
                        int status = response.getStatusCode().value();
                        if (status < 200 || status >= 300) {
                            throw mapHttpError(status, StreamUtils.copyToString(response.getBody(), StandardCharsets.UTF_8));
                        }
                        readSse(response.getBody(), onDelta, full, usage);
                        return null;
                    });
            circuitBreaker.onSuccess();
            record(capability, cfg, usage.prompt, usage.completion,
                    System.currentTimeMillis() - start, true, null, null);
        } catch (AiStreamAbortedException e) {
            // 客户端已断开：不算上游故障，不触发熔断
            log.info("客户端已断开，中止流式生成: capability={}, 已输出 {} 字", capability, full.length());
            throw e;
        } catch (BusinessException e) {
            circuitBreaker.onFailure();
            record(capability, cfg, usage.prompt, usage.completion,
                    System.currentTimeMillis() - start, false, e.getCode(), e.getMessage());
            throw e;
        } catch (ResourceAccessException e) {
            circuitBreaker.onFailure();
            record(capability, cfg, usage.prompt, usage.completion,
                    System.currentTimeMillis() - start, false, 60014, e.getMessage());
            log.warn("大模型流式调用超时: capability={}, err={}", capability, e.getMessage());
            throw new BusinessException(60014, "AI 服务响应超时，请稍后重试");
        } catch (Exception e) {
            circuitBreaker.onFailure();
            record(capability, cfg, usage.prompt, usage.completion,
                    System.currentTimeMillis() - start, false, 60002, e.getMessage());
            log.error("大模型流式调用失败: capability={}", capability, e);
            throw new BusinessException(60002, "AI 服务暂时不可用，请稍后重试");
        } finally {
            permits.release();
        }
    }

    /**
     * 要求模型返回 JSON 并解析为 {@link JsonNode}（兼容旧调用）。
     *
     * <p>解析失败时返回 {@code null}，由调用方决定降级策略
     * （需求文档 5.6.3：解析失败时走关键词搜索兜底）。
     */
    public JsonNode chatForJson(String systemPrompt, String userPrompt) {
        return chatForJson("generic", systemPrompt, userPrompt, null);
    }

    /** 要求模型返回 JSON（标注能力名） */
    public JsonNode chatForJson(String capability, String systemPrompt, String userPrompt) {
        return chatForJson(capability, systemPrompt, userPrompt, null);
    }

    /**
     * 要求模型返回 JSON，并校验必填字段。
     *
     * <p>比旧实现多做三件事：
     * <ol>
     *   <li>校验根节点必须是对象，且 {@code requiredFields} 里的字段都存在；</li>
     *   <li>校验失败时做**一次修复重试**——把「上次不合格」的要求再明确说一遍，
     *       成本远低于直接降级；</li>
     *   <li>仍然失败才返回 null，走业务降级。</li>
     * </ol>
     *
     * @param requiredFields 必填字段名（可为 null，表示只要求是合法 JSON 对象）
     */
    public JsonNode chatForJson(String capability, String systemPrompt, String userPrompt,
                                List<String> requiredFields) {
        String content = chat(capability, systemPrompt, userPrompt);
        JsonNode node = parseJsonNode(content);
        if (isValid(node, requiredFields)) {
            return node;
        }
        log.warn("模型返回 JSON 不合格，尝试修复重试: capability={}, 内容={}", capability, abbreviate(content, 200));
        String repairPrompt = userPrompt + "\n\n【格式纠正】上一次输出未通过校验。"
                + "请只输出一个 JSON 对象，不要 Markdown 代码块、不要任何解释文字"
                + (requiredFields == null || requiredFields.isEmpty() ? "" : "，且必须包含字段：" + String.join("、", requiredFields))
                + "。";
        String retried = chat(capability, systemPrompt, repairPrompt);
        node = parseJsonNode(retried);
        if (isValid(node, requiredFields)) {
            return node;
        }
        log.warn("模型两次返回均不合格，进入业务降级: capability={}", capability);
        return null;
    }

    /**
     * 连通性自检：真正打一次上游，返回延迟与模型信息。
     *
     * <p>给管理端「AI 配置」页的「测试连接」按钮用；失败也返回结构化结果而不是抛异常，
     * 方便前端把错误码显示出来。
     */
    public Map<String, Object> ping() {
        AiConfigService.Effective cfg = aiConfigService.effective();
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("provider", cfg.provider());
        result.put("model", cfg.model());
        result.put("source", cfg.source());
        long start = System.currentTimeMillis();
        try {
            String reply = chat("connectivity-test", "你是连通性测试助手，只回复 OK 两个字。", "回复 OK");
            result.put("ok", true);
            result.put("latencyMs", System.currentTimeMillis() - start);
            result.put("reply", abbreviate(reply, 100));
        } catch (BusinessException e) {
            result.put("ok", false);
            result.put("latencyMs", System.currentTimeMillis() - start);
            result.put("code", e.getCode());
            result.put("error", e.getMessage());
        }
        result.put("circuit", circuitBreaker.snapshot());
        return result;
    }

    /** 解析响应：choices[0].message.content；失败抛 60003 */
    private String extractContent(String rawBody) {
        if (!StringUtils.hasText(rawBody)) {
            throw new BusinessException(60003, "大模型返回内容为空");
        }
        try {
            JsonNode root = MAPPER.readTree(rawBody);
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                return choices.get(0).path("message").path("content").asText("");
            }
            // 部分服务商返回 output_text 字段
            if (root.has("output_text")) {
                return root.path("output_text").asText("");
            }
            throw new BusinessException(60003, "无法解析大模型返回结构");
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("大模型响应解析失败", e);
            throw new BusinessException(60003, "无法解析大模型返回结构");
        }
    }

    /** 去掉 Markdown 代码块围栏，截取最外层 JSON 对象 */
    public String extractJson(String content) {
        if (!StringUtils.hasText(content)) {
            return null;
        }
        String text = content.trim();
        if (text.startsWith("```")) {
            int firstLineEnd = text.indexOf('\n');
            if (firstLineEnd > 0) {
                text = text.substring(firstLineEnd + 1);
            }
            int fenceEnd = text.lastIndexOf("```");
            if (fenceEnd >= 0) {
                text = text.substring(0, fenceEnd);
            }
            text = text.trim();
        }
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) {
            return null;
        }
        return text.substring(start, end + 1);
    }

    // ==================================================================
    // 内部实现
    // ==================================================================

    /** 取生效配置，并校验「启用 + 有地址 + 有 Key」 */
    private AiConfigService.Effective requireConfig() {
        AiConfigService.Effective cfg = aiConfigService.effective();
        if (!cfg.enabled()) {
            throw new BusinessException(60001, "大模型能力已被停用（管理端 AI 配置或 campus.ai.enabled）");
        }
        if (!StringUtils.hasText(cfg.apiUrl()) || !StringUtils.hasText(cfg.apiKey())) {
            throw new BusinessException(60001, "大模型能力未配置：缺少 API 地址或 API Key");
        }
        return cfg;
    }

    /** 非流式调用：熔断 → 并发许可 → 重试 → 观测 */
    private String execute(String capability, AiConfigService.Effective cfg, Map<String, Object> body) {
        ensureTemplates(cfg);
        RestTemplate template = this.chatTemplate;
        HttpHeaders headers = headers(cfg);
        long start = System.currentTimeMillis();
        int maxAttempts = Math.max(1, (properties.getRetryTimes() == null ? 1 : properties.getRetryTimes()) + 1);
        int attempt = 0;
        boolean jsonFallbackUsed = false;

        while (true) {
            attempt++;
            if (!circuitBreaker.allow()) {
                throw new BusinessException(60015, "AI 服务暂时不可用（熔断保护中），请稍后重试");
            }
            acquirePermit();
            try {
                ResponseEntity<String> response = template.postForEntity(
                        cfg.apiUrl(), new HttpEntity<>(body, headers), String.class);
                String raw = response.getBody();
                String content = extractContent(raw);
                Usage usage = parseUsage(raw);
                circuitBreaker.onSuccess();
                record(capability, cfg, usage.prompt, usage.completion,
                        System.currentTimeMillis() - start, true, null, null);
                return content;
            } catch (HttpStatusCodeException e) {
                int status = e.getStatusCode().value();
                String errBody = e.getResponseBodyAsString();

                // 上游不支持 response_format：去掉参数立刻重试（不算普通重试次数）
                if (status == 400 && !jsonFallbackUsed && body.containsKey("response_format")
                        && containsIgnoreCase(errBody, "response_format")) {
                    body.remove("response_format");
                    jsonModeSuppressedUntil.set(System.currentTimeMillis() + JSON_MODE_SUPPRESS_MS);
                    jsonFallbackUsed = true;
                    log.warn("上游不支持 response_format，已去除该参数并重试: capability={}", capability);
                    continue;
                }

                BusinessException mapped = mapHttpError(status, errBody);
                if (isRetryableStatus(status) && attempt < maxAttempts) {
                    circuitBreaker.onFailure();
                    sleepBackoff(attempt);
                    continue;
                }
                circuitBreaker.onFailure();
                record(capability, cfg, null, null,
                        System.currentTimeMillis() - start, false, mapped.getCode(), mapped.getMessage());
                throw mapped;
            } catch (ResourceAccessException e) {
                if (attempt < maxAttempts) {
                    circuitBreaker.onFailure();
                    log.warn("AI 调用超时/连接失败，第 {} 次重试: capability={}, err={}",
                            attempt, capability, e.getMessage());
                    sleepBackoff(attempt);
                    continue;
                }
                circuitBreaker.onFailure();
                record(capability, cfg, null, null,
                        System.currentTimeMillis() - start, false, 60014, e.getMessage());
                log.warn("大模型调用超时: capability={}, err={}", capability, e.getMessage());
                throw new BusinessException(60014, "AI 服务响应超时，请稍后重试");
            } catch (BusinessException e) {
                // 响应解析失败（60003）等：重试无意义
                circuitBreaker.onFailure();
                record(capability, cfg, null, null,
                        System.currentTimeMillis() - start, false, e.getCode(), e.getMessage());
                throw e;
            } catch (Exception e) {
                circuitBreaker.onFailure();
                record(capability, cfg, null, null,
                        System.currentTimeMillis() - start, false, 60002, e.getMessage());
                log.error("大模型调用失败: capability={}", capability, e);
                throw new BusinessException(60002, "AI 服务暂时不可用，请稍后重试");
            } finally {
                permits.release();
            }
        }
    }

    /** 组请求体：模型、温度、Token 上限、思考开关、JSON 模式、messages */
    private Map<String, Object> baseBody(AiConfigService.Effective cfg, String systemPrompt, String userPrompt) {
        Map<String, Object> body = new HashMap<>(12);
        body.put("model", cfg.model());
        body.put("temperature", cfg.temperature());
        body.put("max_tokens", cfg.maxTokens());
        // 只有显式配置了才传：不支持该参数的模型传了会 400
        if (properties.getThinking() != null) {
            body.put("enable_thinking", properties.getThinking());
        }
        // JSON 模式：能显著提升结构化输出的合法率；被上游拒绝过一次就暂停 10 分钟
        if (Boolean.TRUE.equals(properties.getJsonMode())
                && System.currentTimeMillis() > jsonModeSuppressedUntil.get()) {
            body.put("response_format", Map.of("type", "json_object"));
        }
        String system = systemPrompt == null ? "" : systemPrompt;
        String user = userPrompt == null ? "" : userPrompt;
        body.put("messages", List.of(
                Map.of("role", "system", "content", system),
                Map.of("role", "user", "content", user)));
        return body;
    }

    private HttpHeaders headers(AiConfigService.Effective cfg) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(cfg.apiKey());
        return headers;
    }

    /**
     * 读取 SSE 流。
     *
     * <p>比旧实现多处理的细节：冒号开头的心跳行、{@code event:}/{@code id:} 行、
     * 被拆成多行的 data（按 SSE 规范用换行拼接）、{@code [DONE]} 结束标记、
     * 上游在流里返回的 error 对象、以及最后的 usage 汇总。
     */
    private void readSse(InputStream inputStream, Consumer<String> onDelta,
                         StringBuilder full, StreamUsage usage) throws java.io.IOException {
        if (inputStream == null) {
            return;
        }
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    dispatchEvent(data.toString(), onDelta, full, usage);
                    data.setLength(0);
                    continue;
                }
                if (line.startsWith(":")) {
                    continue; // 注释 / 心跳
                }
                if (line.startsWith("data:")) {
                    String payload = line.substring(5).trim();
                    if (data.length() > 0) {
                        data.append('\n');
                    }
                    data.append(payload);
                }
                // event: / id: / retry: 行对本场景无用，忽略
            }
            // 流末尾可能没有空行分隔
            dispatchEvent(data.toString(), onDelta, full, usage);
        }
    }

    private void dispatchEvent(String payload, Consumer<String> onDelta,
                               StringBuilder full, StreamUsage usage) {
        if (payload == null || payload.isBlank() || "[DONE]".equals(payload)) {
            return;
        }
        JsonNode root;
        try {
            root = MAPPER.readTree(payload);
        } catch (Exception e) {
            log.debug("忽略无法解析的 SSE 数据: {}", abbreviate(payload, 120));
            return;
        }
        JsonNode error = root.path("error");
        if (!error.isMissingNode() && !error.isNull()) {
            String message = error.path("message").asText("上游返回错误");
            throw new BusinessException(60016, "上游错误：" + message);
        }
        // 部分服务商在最后一个 chunk 里给 usage（stream_options.include_usage）
        JsonNode usageNode = root.path("usage");
        if (usageNode.isObject()) {
            usage.prompt = intOrNull(usageNode, "prompt_tokens");
            usage.completion = intOrNull(usageNode, "completion_tokens");
        }
        JsonNode delta = root.path("choices").path(0).path("delta").path("content");
        if (delta.isTextual() && !delta.asText().isEmpty()) {
            String text = delta.asText();
            full.append(text);
            try {
                onDelta.accept(text);
            } catch (AiStreamAbortedException e) {
                throw e;
            } catch (RuntimeException e) {
                // 回调里抛异常通常意味着 SSE 发送失败（客户端已断开）
                throw new AiStreamAbortedException("客户端回调中断：" + e.getMessage());
            }
        }
    }

    // ------------------------------------------------------------------

    /** 连接池与超时按生效配置懒构建；配置里的超时变化时重建 */
    private void ensureTemplates(AiConfigService.Effective cfg) {
        int connect = intOrDefault(properties.getConnectTimeoutMs(), 3000);
        int read = cfg.timeoutMs() > 0 ? cfg.timeoutMs() : intOrDefault(properties.getTimeoutMs(), 45000);
        int streamRead = Math.max(intOrDefault(properties.getStreamReadTimeoutMs(), 60000), read);
        Timeouts key = new Timeouts(connect, read, streamRead);
        if (chatTemplate != null && key.equals(builtTimeouts)) {
            return;
        }
        synchronized (this) {
            if (chatTemplate != null && key.equals(builtTimeouts)) {
                return;
            }
            closeQuietly(chatHttpClient);
            closeQuietly(streamHttpClient);
            chatHttpClient = buildClient(key.connectMs(), key.readMs());
            streamHttpClient = buildClient(key.connectMs(), key.streamReadMs());
            chatTemplate = new RestTemplate(new HttpComponentsClientHttpRequestFactory(chatHttpClient));
            streamTemplate = new RestTemplate(new HttpComponentsClientHttpRequestFactory(streamHttpClient));
            builtTimeouts = key;
            log.info("AI 客户端连接池已初始化: 连接超时 {}ms, 非流式读超时 {}ms, 流式间隔超时 {}ms",
                    key.connectMs(), key.readMs(), key.streamReadMs());
        }
    }

    private CloseableHttpClient buildClient(int connectMs, int responseMs) {
        PoolingHttpClientConnectionManager cm = new PoolingHttpClientConnectionManager();
        cm.setMaxTotal(40);
        cm.setDefaultMaxPerRoute(20);
        RequestConfig requestConfig = RequestConfig.custom()
                .setConnectTimeout(Timeout.ofMilliseconds(connectMs))
                .setConnectionRequestTimeout(Timeout.ofMilliseconds(CONNECTION_REQUEST_TIMEOUT_MS))
                .setResponseTimeout(Timeout.ofMilliseconds(responseMs))
                .build();
        return HttpClients.custom()
                .setConnectionManager(cm)
                .setDefaultRequestConfig(requestConfig)
                .build();
    }

    private void closeQuietly(CloseableHttpClient client) {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (Exception e) {
            log.debug("关闭 AI 客户端连接池失败: {}", e.getMessage());
        }
    }

    /** 获取并发许可：排队超过 3 秒直接提示繁忙，避免请求堆积 */
    private void acquirePermit() {
        try {
            if (!permits.tryAcquire(PERMIT_WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new BusinessException(60021, "AI 服务繁忙，请稍后再试");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(60021, "AI 服务繁忙，请稍后再试");
        }
    }

    private void record(String capability, AiConfigService.Effective cfg,
                        Integer promptTokens, Integer completionTokens,
                        long latencyMs, boolean success, Integer errorCode, String errorMsg) {
        try {
            callLogService.record(new AiCallLogService.Call(capability, cfg.provider(), cfg.model(),
                    promptTokens, completionTokens, latencyMs, success, errorCode, errorMsg));
        } catch (Exception e) {
            log.debug("记录 AI 调用统计失败（忽略）: {}", e.getMessage());
        }
    }

    private Usage parseUsage(String raw) {
        Usage usage = new Usage();
        if (!StringUtils.hasText(raw)) {
            return usage;
        }
        try {
            JsonNode node = MAPPER.readTree(raw).path("usage");
            if (node.isObject()) {
                usage.prompt = intOrNull(node, "prompt_tokens");
                usage.completion = intOrNull(node, "completion_tokens");
            }
        } catch (Exception e) {
            log.debug("解析 usage 失败: {}", e.getMessage());
        }
        return usage;
    }

    private JsonNode parseJsonNode(String content) {
        String json = extractJson(content);
        if (json == null) {
            return null;
        }
        try {
            return MAPPER.readTree(json);
        } catch (Exception e) {
            log.warn("模型返回 JSON 解析失败: {}", e.getMessage());
            return null;
        }
    }

    private boolean isValid(JsonNode node, List<String> requiredFields) {
        if (node == null || !node.isObject()) {
            return false;
        }
        if (requiredFields == null || requiredFields.isEmpty()) {
            return true;
        }
        List<String> missing = new ArrayList<>();
        for (String field : requiredFields) {
            JsonNode value = node.get(field);
            if (value == null || value.isNull()) {
                missing.add(field);
            }
        }
        if (!missing.isEmpty()) {
            log.warn("模型返回 JSON 缺少必填字段: {}", missing);
            return false;
        }
        return true;
    }

    private BusinessException mapHttpError(int status, String body) {
        String detail = abbreviate(body, 200);
        if (status == 401 || status == 403) {
            return new BusinessException(60011, "大模型鉴权失败（API Key 无效或已过期），请在管理端重新配置");
        }
        if (status == 429) {
            return new BusinessException(60012, "上游限流，请稍后重试");
        }
        if (status == 400 || status == 422) {
            return new BusinessException(60013, "上游拒绝了本次请求（参数或内容审核未通过）：" + detail);
        }
        if (status >= 500) {
            return new BusinessException(60016, "上游服务异常（HTTP " + status + "），请稍后重试");
        }
        return new BusinessException(60002, "AI 服务暂时不可用（HTTP " + status + "）");
    }

    /** 只有 5xx 与 408 值得重试；429 重试只会更快被限流，401/400 重试没有意义 */
    private boolean isRetryableStatus(int status) {
        return status >= 500 || status == 408;
    }

    private void sleepBackoff(int attempt) {
        long delay = Math.min(1000L, 300L * attempt);
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private Integer intOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isNumber() ? value.asInt() : null;
    }

    private int intOrDefault(Integer value, int defaultValue) {
        return value == null || value <= 0 ? defaultValue : value;
    }

    private boolean containsIgnoreCase(String text, String keyword) {
        return text != null && text.toLowerCase().contains(keyword.toLowerCase());
    }

    private String abbreviate(String text, int max) {
        if (text == null) {
            return "";
        }
        return text.length() <= max ? text : text.substring(0, max) + "...";
    }

    /** 非流式响应的 usage */
    private static final class Usage {
        private Integer prompt;
        private Integer completion;
    }

    /** 流式响应累计的 usage（来自最后一个 chunk） */
    private static final class StreamUsage {
        private Integer prompt;
        private Integer completion;
    }

    /** 超时组合：用于判断是否需要重建连接池 */
    private record Timeouts(int connectMs, int readMs, int streamReadMs) {
    }
}