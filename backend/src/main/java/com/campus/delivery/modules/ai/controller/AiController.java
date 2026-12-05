package com.campus.delivery.modules.ai.controller;

import com.campus.delivery.common.annotation.RateLimit;
import com.campus.delivery.common.api.Result;
import com.campus.delivery.modules.ai.dto.AiChatRequest;
import com.campus.delivery.modules.ai.dto.AiOrderResponse;
import com.campus.delivery.modules.ai.service.ChatbotService;
import com.campus.delivery.modules.ai.service.DietAnalysisService;
import com.campus.delivery.modules.ai.service.NlOrderService;
import com.campus.delivery.modules.ai.service.RecommendService;
import com.campus.delivery.modules.ai.service.SemanticSearchService;
import com.campus.delivery.modules.ai.support.SseSupport;
import com.campus.delivery.security.RequiresRole;
import com.campus.delivery.security.UserContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Map;

/**
 * AI 能力接口（学生端）。主责：成员1（点餐/搜索/推荐/饮食分析）、成员3（智能客服）。
 *
 * <p>每个 AI 能力都有「普通」和「流式（/stream，SSE）」两个版本：
 * 流式版先推增量文本（delta 事件），收尾再推一次 done 事件带结构化结果，
 * 前端可以先显示文字、后补卡片，避免 20 秒白等。
 */
@Slf4j
@Tag(name = "10-AI·学生端", description = "AI 点餐、语义搜索、个性化推荐、饮食分析、智能客服")
@RestController
@RequestMapping("/ai")
@RequiredArgsConstructor
public class AiController {

    /** SSE 连接超时：点餐整段生成实测 20 秒上下，留足余量 */
    private static final long SSE_TIMEOUT_MS = 180_000L;

    private final NlOrderService nlOrderService;
    private final SemanticSearchService semanticSearchService;
    private final RecommendService recommendService;
    private final DietAnalysisService dietAnalysisService;
    private final ChatbotService chatbotService;

    /**
     * 流式 AI 专用线程池（SchedulingConfig 里定义）。
     *
     * <p>为什么不继续用 {@code CompletableFuture.runAsync}：它跑在公共 ForkJoinPool 上，
     * 并行度只有 CPU 核数 - 1，而这几个任务里全是阻塞的 HTTP/SSE 长连接，
     * 几个并发流就能把公共池占满，连累其他地方的并行流。
     */
    private final ThreadPoolTaskExecutor applicationTaskExecutor;

    @Operation(summary = "AI 自然语言点餐", description = "输入「20 块以内、不辣、有肉」这类描述，返回匹配菜品")
    @RateLimit(name = "ai:order", limit = 20, seconds = 300, message = "AI 点餐调用过于频繁")
    @PostMapping("/order")
    @RequiresRole("STUDENT")
    public Result<AiOrderResponse> aiOrder(@RequestBody @Valid AiChatRequest request) {
        return Result.ok(nlOrderService.parseAndMatch(UserContext.getUserId(), request));
    }

    @Operation(summary = "语义搜索", description = "理解「想吃点暖和的」这类非标准关键词")
    @RateLimit(name = "ai:search", limit = 30, seconds = 300, message = "AI 搜索调用过于频繁")
    @PostMapping("/search")
    public Result<AiOrderResponse> semanticSearch(@RequestBody @Valid AiChatRequest request) {
        return Result.ok(semanticSearchService.search(UserContext.getUserId(), request));
    }

    @Operation(summary = "个性化推荐", description = "scene 可选：HOME / AI_ORDER / SEARCH")
    @RateLimit(name = "ai:recommend", limit = 60, seconds = 300, message = "推荐请求过于频繁")
    @GetMapping("/recommend")
    @RequiresRole("STUDENT")
    public Result<Map<String, Object>> recommend(@RequestParam(required = false) String scene,
                                                 @RequestParam(required = false) Integer limit) {
        return Result.ok(recommendService.recommend(UserContext.getUserId(), scene, limit));
    }

    @Operation(summary = "饮食分析报告", description = "days：7 近 7 天 / 30 近 30 天")
    @RateLimit(name = "ai:diet", limit = 20, seconds = 300, message = "饮食分析请求过于频繁")
    @GetMapping("/diet-report")
    @RequiresRole("STUDENT")
    public Result<Map<String, Object>> dietReport(@RequestParam(defaultValue = "7") Integer days) {
        return Result.ok(dietAnalysisService.report(UserContext.getUserId(), days));
    }

    @Operation(summary = "智能客服问答", description = "多轮对话；无法回答时返回 needTicket=true 并自动建单")
    @RateLimit(name = "ai:chat", limit = 20, seconds = 300, message = "AI 客服调用过于频繁")
    @PostMapping("/chat")
    public Result<Map<String, Object>> chat(@RequestBody @Valid AiChatRequest request) {
        return Result.ok(chatbotService.chat(UserContext.getUserId(), request));
    }

    @Operation(summary = "AI 自然语言点餐（流式）", description = "SSE：delta 推推荐语，done 推完整菜品结果")
    @RateLimit(name = "ai:order", limit = 20, seconds = 300, message = "AI 点餐调用过于频繁")
    @PostMapping(value = "/order/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @RequiresRole("STUDENT")
    public SseEmitter aiOrderStream(@RequestBody @Valid AiChatRequest request) {
        // UserContext 存在 ThreadLocal 里，异步线程读不到，必须先取出来
        String userId = UserContext.getUserId();
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        // 用业务线程池而不是公共 ForkJoinPool：里面是阻塞 HTTP 调用，
        // 跑在 commonPool 上会把并行度占满，连累其他 CompletableFuture/并行流
        applicationTaskExecutor.execute(() -> {
            try {
                nlOrderService.streamOrder(userId, request, emitter);
            } catch (Exception e) {
                log.error("流式点餐异常: {}", e.getMessage(), e);
                SseSupport.error(emitter, e.getMessage());
                SseSupport.complete(emitter);
            }
        });
        return emitter;
    }

    @Operation(summary = "智能客服问答（流式）", description = "SSE：delta 推回答文本，done 推 sessionId / needTicket")
    @RateLimit(name = "ai:chat", limit = 20, seconds = 300, message = "AI 客服调用过于频繁")
    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chatStream(@RequestBody @Valid AiChatRequest request) {
        String userId = UserContext.getUserId();
        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        // 同上：SSE 里是阻塞调用，必须走业务线程池
        applicationTaskExecutor.execute(() -> {
            try {
                chatbotService.streamChat(userId, request, emitter);
            } catch (Exception e) {
                log.error("流式客服异常: {}", e.getMessage(), e);
                SseSupport.error(emitter, e.getMessage());
                SseSupport.complete(emitter);
            }
        });
        return emitter;
    }

    @Operation(summary = "清空客服会话上下文", description = "只能清空自己的会话（key 按 userId 隔离）")
    @PostMapping("/chat/clear")
    public Result<Void> clearChat(@RequestParam String sessionId) {
        // 传 userId：上下文 key 是 ai:chat:context:{userId}:{sessionId}，
        // 只凭 sessionId 清不掉别人的会话，避免越权与刷别人上下文
        chatbotService.clearContext(UserContext.getUserId(), sessionId);
        return Result.ok();
    }
}
