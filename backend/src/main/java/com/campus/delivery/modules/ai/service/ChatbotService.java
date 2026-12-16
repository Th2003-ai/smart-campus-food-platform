package com.campus.delivery.modules.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.config.SysConfigService;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.config.LlmProperties;
import com.campus.delivery.modules.admin.service.TicketService;
import com.campus.delivery.modules.ai.client.AiStreamAbortedException;
import com.campus.delivery.modules.ai.client.LlmClient;
import com.campus.delivery.modules.ai.dto.AiChatRequest;
import com.campus.delivery.modules.ai.entity.KnowledgeBase;
import com.campus.delivery.modules.ai.mapper.KnowledgeBaseMapper;
import com.campus.delivery.modules.ai.prompt.PromptTemplates;
import com.campus.delivery.modules.ai.support.SseSupport;
import com.campus.delivery.modules.order.entity.Order;
import com.campus.delivery.modules.order.service.OrderService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 智能客服。主责：成员3（需求文档 4.4 / 5.5.4）。
 *
 * <p>流程：
 * <pre>
 *   学生提问 → 维护对话上下文 → 知识库召回 → 判断是否订单相关问题（是则取订单数据）
 *   → 组装提示词调用大模型 → 返回回答；无法回答时生成人工工单
 * </pre>
 *
 * <p>上下文管理：Redis 滑动窗口，只保留最近 N 轮，控制 Token 成本
 * （{@code campus.ai.context-rounds}，此前该配置从未生效，代码里写死了 12 条）。
 *
 * <p><b>2026-12 加固</b>：
 * <ul>
 *   <li><b>会话归属</b>：上下文 key 从 {@code ai:chat:context:{sessionId}} 改为
 *       {@code ai:chat:context:{userId}:{sessionId}}，别人拿到 sessionId 也读不到、清不掉；</li>
 *   <li><b>知识库召回</b>：整句 LIKE 改为「整句 + 2-gram + 英文词」OR 召回，
 *       并对命中项做 HINCRBY，交给定时任务回写 hit_count；</li>
 *   <li><b>工单防刷</b>：同一会话对同一问题只建一张工单（Redis SETNX + 10 分钟 TTL），
 *       避免用户诱导模型输出标记导致工单表被刷；</li>
 *   <li><b>客户端断开</b>：SSE 关闭后立刻停止读取上游，不再空跑到底。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatbotService {

    private static final int KNOWLEDGE_LIMIT = 3;
    private static final int ORDER_CONTEXT_LIMIT = 3;
    private static final long CONTEXT_TTL_MINUTES = 60L;

    /** 同一会话同一问题的工单去重窗口 */
    private static final long TICKET_DEDUPE_MINUTES = 10L;

    /** 转人工标记：出现即建工单，返回前端前要剥掉 */
    private static final String TICKET_MARKER = "[NEED_TICKET]";

    /** 订单相关问题关键词，命中时携带订单数据 */
    private static final List<String> ORDER_KEYWORDS =
            List.of("订单", "我的单", "送到", "多久", "配送", "取餐", "退款", "取消", "骑手", "出餐");

    private final LlmClient llmClient;
    private final PromptTemplates promptTemplates;
    private final LlmProperties llmProperties;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final OrderService orderService;
    private final TicketService ticketService;
    private final RedisTemplate<String, Object> redisTemplate;
    /** ES 知识库检索（不可用时回退 MySQL） */
    private final com.campus.delivery.modules.search.service.EsSearchService esSearchService;
    /** 知识库命中计数用 String 模板：HINCRBY 要求纯数字字符串 */
    private final StringRedisTemplate stringRedisTemplate;
    /** 上下文轮数优先读 sys_config（沿用 data.sql 里已有的 ai.chat.context.rounds） */
    private final SysConfigService sysConfigService;

    /** 多轮对话问答 */
    public Map<String, Object> chat(String userId, AiChatRequest request) {
        String sessionId = StringUtils.hasText(request.getSessionId())
                ? request.getSessionId()
                : UUID.randomUUID().toString().replace("-", "");
        String question = request.getMessage();

        List<String> history = loadContext(userId, sessionId);
        List<KnowledgeBase> knowledge = recallKnowledge(question);
        String orderContext = buildOrderContext(userId, question);

        Map<String, Object> result = new HashMap<>(8);
        result.put("sessionId", sessionId);
        result.put("modelVersion", llmClient.modelVersion());

        if (!llmClient.available()) {
            // 降级：直接返回知识库答案，没有则转工单
            if (!knowledge.isEmpty()) {
                result.put("answer", knowledge.get(0).getAnswer());
                result.put("fallback", true);
                result.put("needTicket", false);
            } else {
                result.put("answer", "抱歉，客服暂时无法回答该问题，已为你转人工处理。");
                result.put("fallback", true);
                result.put("needTicket", true);
                createTicket(userId, sessionId, question, null);
            }
            return result;
        }

        Map<String, String> variables = new HashMap<>(6);
        variables.put("knowledge", describeKnowledge(knowledge));
        variables.put("orderContext", orderContext);
        variables.put("history", String.join("\n", history));
        variables.put("message", question);

        String[] prompts = promptTemplates.systemAndUser("chatbot", variables);
        String answer = llmClient.chat("chatbot", prompts[0], prompts[1]);

        // 模型自述无法解决时转人工工单
        boolean needTicket = answer.contains(TICKET_MARKER);
        if (needTicket) {
            answer = answer.replace(TICKET_MARKER, "").trim();
            createTicket(userId, sessionId, question, null);
        }

        appendContext(userId, sessionId, question, answer);
        result.put("answer", answer);
        result.put("fallback", false);
        result.put("needTicket", needTicket);
        result.put("knowledge", knowledge.stream().map(KnowledgeBase::getQuestion).toList());
        return result;
    }

    /**
     * 流式客服：模型每吐一段就推一段，前端可以边收边显示（打字机效果）。
     *
     * <p>与非流式 {@link #chat} 的差别只在传输方式：
     * <ul>
     *   <li>增量文本通过 {@code delta} 事件推送；</li>
     *   <li>收尾时用 {@code done} 事件补 sessionId / needTicket / knowledge，前端据此渲染提示；</li>
     *   <li>{@code [NEED_TICKET]} 标记可能被拆在多个增量里，所以末尾留出标记长度再推送，
     *       最后统一剥离，不会把标记漏给学生；</li>
     *   <li>客户端断开（关页面/切网）时抛 {@link AiStreamAbortedException} 直接中止，不再继续生成。</li>
     * </ul>
     */
    public void streamChat(String userId, AiChatRequest request, SseEmitter emitter) {
        String sessionId = StringUtils.hasText(request.getSessionId())
                ? request.getSessionId()
                : UUID.randomUUID().toString().replace("-", "");
        String question = request.getMessage();

        List<KnowledgeBase> knowledge = recallKnowledge(question);
        String orderContext = buildOrderContext(userId, question);

        Map<String, Object> done = new HashMap<>(8);
        done.put("sessionId", sessionId);
        done.put("modelVersion", llmClient.modelVersion());
        done.put("knowledge", knowledge.stream().map(KnowledgeBase::getQuestion).toList());

        // 模型不可用：直接把知识库答案当作流式内容发出去，前端无需区分
        if (!llmClient.available()) {
            sendKnowledgeFallback(emitter, userId, sessionId, question, knowledge, done);
            return;
        }

        Map<String, String> variables = new HashMap<>(6);
        variables.put("knowledge", describeKnowledge(knowledge));
        variables.put("orderContext", orderContext);
        variables.put("history", String.join("\n", loadContext(userId, sessionId)));
        variables.put("message", question);
        String[] prompts = promptTemplates.systemAndUser("chatbot", variables);

        AtomicBoolean clientGone = new AtomicBoolean(false);
        emitter.onCompletion(() -> clientGone.set(true));
        emitter.onError(e -> clientGone.set(true));
        emitter.onTimeout(() -> clientGone.set(true));

        StringBuilder raw = new StringBuilder();
        int[] sentLength = {0};
        try {
            llmClient.chatStream("chatbot", prompts[0], prompts[1], delta -> {
                if (clientGone.get()) {
                    throw new AiStreamAbortedException("客户端已断开");
                }
                raw.append(delta);
                // 留出标记长度，避免 [NEED_TICKET] 被拆成两段推到前端
                int safeEnd = Math.max(0, raw.length() - TICKET_MARKER.length());
                if (safeEnd > sentLength[0]) {
                    // 发送失败说明客户端已经断开：立刻抛异常中止上游生成，不再空跑
                    if (!SseSupport.delta(emitter, raw.substring(sentLength[0], safeEnd))) {
                        clientGone.set(true);
                        throw new AiStreamAbortedException("客户端已断开");
                    }
                    sentLength[0] = safeEnd;
                }
            });
        } catch (AiStreamAbortedException e) {
            log.info("客服流式输出中止（客户端断开）: sessionId={}", sessionId);
            return;
        } catch (BusinessException e) {
            log.warn("流式客服失败，降级为知识库回答: {}", e.getMessage());
            sendKnowledgeFallback(emitter, userId, sessionId, question, knowledge, done);
            return;
        }

        // 收尾：把剩余文本（剥掉标记）补发出去
        SseSupport.delta(emitter, raw.substring(sentLength[0]).replace(TICKET_MARKER, ""));

        String answer = raw.toString().replace(TICKET_MARKER, "").trim();
        boolean needTicket = raw.indexOf(TICKET_MARKER) >= 0;
        if (needTicket) {
            createTicket(userId, sessionId, question, null);
        }
        appendContext(userId, sessionId, question, answer);

        done.put("needTicket", needTicket);
        done.put("fallback", false);
        SseSupport.send(emitter, "done", done);
        SseSupport.complete(emitter);
    }

    /** 模型不可用时的兜底：知识库有答案就用知识库，否则建工单提示转人工 */
    private void sendKnowledgeFallback(SseEmitter emitter, String userId, String sessionId, String question,
                                       List<KnowledgeBase> knowledge, Map<String, Object> done) {
        boolean needTicket = knowledge.isEmpty();
        String answer = needTicket
                ? "抱歉，客服暂时无法回答该问题，已为你转人工处理。"
                : knowledge.get(0).getAnswer();
        SseSupport.delta(emitter, answer);
        if (needTicket) {
            createTicket(userId, sessionId, question, null);
        }
        done.put("needTicket", needTicket);
        done.put("fallback", true);
        SseSupport.send(emitter, "done", done);
        SseSupport.complete(emitter);
    }

    // ------------------------------------------------------------------

    /** 判断是否订单相关问题 */
    private boolean isOrderRelated(String question) {
        return ORDER_KEYWORDS.stream().anyMatch(question::contains);
    }

    /** 订单相关问题时，带上该学生最近的订单，让模型能给出针对性回答 */
    private String buildOrderContext(String userId, String question) {
        if (!isOrderRelated(question)) {
            return "（本次问题与订单无关）";
        }
        try {
            List<Order> orders = orderService.pageMyOrders(userId, null, 1, ORDER_CONTEXT_LIMIT).getList()
                    .stream().map(vo -> vo.getOrder()).toList();
            if (orders.isEmpty()) {
                return "（该学生暂无历史订单）";
            }
            StringBuilder sb = new StringBuilder();
            for (Order order : orders) {
                sb.append("- 订单号=").append(order.getOrderNo())
                        .append(" | 状态=").append(order.getOrderStatus())
                        .append(" | 金额=").append(order.getTotalAmount())
                        .append(" | 下单时间=").append(order.getCreateTime())
                        .append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            log.warn("组装订单上下文失败: {}", e.getMessage());
            return "（订单数据暂时不可用）";
        }
    }

    private String describeKnowledge(List<KnowledgeBase> knowledge) {
        if (knowledge.isEmpty()) {
            return "（知识库中没有匹配的问答对）";
        }
        StringBuilder sb = new StringBuilder();
        for (KnowledgeBase item : knowledge) {
            sb.append("Q: ").append(item.getQuestion()).append('\n')
                    .append("A: ").append(item.getAnswer()).append("\n\n");
        }
        return sb.toString();
    }

    /**
     * 知识库召回：多检索词 OR 匹配 + 热度累计。
     *
     * <p>检索词构造（简单但有效）：
     * <ol>
     *   <li>整句（去掉标点，最多 20 字）—— 覆盖「订单超时怎么办」这类完整问法；</li>
     *   <li>2-gram 滑窗（最多 8 个）—— 覆盖「怎么」「退款」这类局部词；</li>
     *   <li>英文/数字词 —— 覆盖「APP」「WIFI」这类。</li>
     * </ol>
     */
    private List<KnowledgeBase> recallKnowledge(String question) {
        if (!StringUtils.hasText(question)) {
            return List.of();
        }
        String cleaned = question.replaceAll("[？?！!。，,、；;：:\\s]+", "");
        Set<String> keywords = new LinkedHashSet<>();
        if (!cleaned.isEmpty()) {
            keywords.add(cleaned.length() <= 20 ? cleaned : cleaned.substring(0, 20));
            for (int i = 0; i + 1 < cleaned.length() && keywords.size() < 12; i++) {
                keywords.add(cleaned.substring(i, i + 2));
            }
        }
        for (String token : question.split("[^A-Za-z0-9]+")) {
            if (token.length() >= 2) {
                keywords.add(token);
            }
        }
        if (keywords.isEmpty()) {
            return List.of();
        }

        List<KnowledgeBase> knowledge;
        try {
            knowledge = knowledgeBaseMapper.searchByKeywords(new ArrayList<>(keywords), KNOWLEDGE_LIMIT);
        } catch (Exception e) {
            // 老库还没执行「多关键词召回」相关脚本时，退回原来的检索链（ES → 全文索引 → LIKE）
            log.warn("多关键词召回失败，退回单关键词检索: {}", e.getMessage());
            knowledge = searchKnowledge(shortKeyword(question));
        }

        // 命中计数：写 Redis，由 KnowledgeHitFlushTask 批量回写 hit_count
        for (KnowledgeBase item : knowledge) {
            try {
                stringRedisTemplate.opsForHash().increment(RedisKeys.AI_KB_HIT, item.getId(), 1L);
            } catch (Exception e) {
                log.debug("累计知识库命中失败: kbId={}, err={}", item.getId(), e.getMessage());
            }
        }
        return knowledge;
    }

    /** 取问题的核心关键词（保留给降级查询使用） */
    private String shortKeyword(String question) {
        if (!StringUtils.hasText(question)) {
            return "";
        }
        String cleaned = question.replaceAll("[？?！!。，,、\\s]+", "");
        return cleaned.length() <= 10 ? cleaned : cleaned.substring(0, 10);
    }

    /** 知识库召回：优先全文索引，单字或索引不可用时回退 LIKE */
    private List<KnowledgeBase> searchKnowledge(String keyword) {
        if (!StringUtils.hasText(keyword)) {
            return List.of();
        }
        String kw = keyword.trim();
        // 1) 优先 ES
        if (esSearchService.enabled()) {
            List<KnowledgeBase> esHits = esSearchService.searchKnowledge(kw, KNOWLEDGE_LIMIT);
            if (!esHits.isEmpty()) {
                return esHits;
            }
        }
        // 2) ES 关闭/无结果 → MySQL 全文索引
        if (kw.length() >= 2) {
            try {
                List<KnowledgeBase> hits = knowledgeBaseMapper.searchFulltext(kw, KNOWLEDGE_LIMIT);
                if (!hits.isEmpty()) {
                    return hits;
                }
            } catch (Exception e) {
                log.warn("知识库全文检索失败，回退 LIKE: keyword={}, err={}", kw, e.getMessage());
            }
        }
        return knowledgeBaseMapper.searchByKeyword(kw, KNOWLEDGE_LIMIT);
    }

    /**
     * 建工单（同会话同问题去重）。
     *
     * <p>去重是必须的：模型输出里出现 {@code [NEED_TICKET]} 就建单，
     * 而用户完全可以在提问里诱导模型输出这个标记，从而批量刷工单。
     * 这里用 {@code SETNX + 10 分钟 TTL} 保证同一会话同一问题只建一张。
     */
    private void createTicket(String userId, String sessionId, String question, String orderId) {
        String dedupeKey = "ai:ticket:" + sessionId + ":" + Integer.toHexString(String.valueOf(question).hashCode());
        try {
            Boolean first = stringRedisTemplate.opsForValue()
                    .setIfAbsent(dedupeKey, "1", TICKET_DEDUPE_MINUTES, TimeUnit.MINUTES);
            if (!Boolean.TRUE.equals(first)) {
                log.info("同会话同问题的工单已存在，跳过重复创建: sessionId={}", sessionId);
                return;
            }
        } catch (Exception e) {
            log.debug("工单去重键写入失败，继续创建: {}", e.getMessage());
        }
        try {
            ticketService.createFromChat(userId, sessionId, orderId, question);
        } catch (Exception e) {
            log.error("工单创建失败", e);
        }
    }

    // ------------------------------------------------------------------
    // 上下文（Redis 滑动窗口）
    //   结构：String(JSON 数组) —— ai:chat:context:{userId}:{sessionId}
    //         逻辑上是「滑动窗口」，只保留最近 N 轮；注意 Redis 里存的是序列化字符串，
    //         不是 Redis 原生 List，所以不能用 LRANGE 分片读。
    //   过期：60 分钟（会话过期就重开，丢了也不影响业务）
    //   为什么放 Redis：对话状态不属于「绝不能丢」的数据，放内存库 + TTL 最省事
    //   归属：key 里带 userId，天然隔离不同用户的会话
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private List<String> loadContext(String userId, String sessionId) {
        Object cached = redisTemplate.opsForValue().get(contextKey(userId, sessionId));
        if (cached instanceof List) {
            return new ArrayList<>((List<String>) cached);
        }
        return new ArrayList<>();
    }

    private void appendContext(String userId, String sessionId, String question, String answer) {
        List<String> history = loadContext(userId, sessionId);
        history.add("用户：" + question);
        history.add("客服：" + answer);

        // 滑动窗口：轮数优先取 sys_config 的 ai.chat.context.rounds，
        // 没有再回落到 campus.ai.context-rounds（此前代码写死 12 条，两处配置都失效）
        int defaultRounds = llmProperties.getContextRounds() == null ? 6 : Math.max(1, llmProperties.getContextRounds());
        int rounds = sysConfigService.getInt("ai.chat.context.rounds", defaultRounds);
        int maxMessages = Math.max(1, rounds) * 2;
        if (history.size() > maxMessages) {
            history = new ArrayList<>(history.subList(history.size() - maxMessages, history.size()));
        }
        redisTemplate.opsForValue().set(contextKey(userId, sessionId), history,
                CONTEXT_TTL_MINUTES, TimeUnit.MINUTES);
        // TODO(成员3)：对话消息落库 ai_chat_session / ai_chat_message，供管理端查看客服对话记录
    }

    /** 清空会话上下文（只能清自己的会话：key 里带 userId） */
    public void clearContext(String userId, String sessionId) {
        redisTemplate.delete(contextKey(userId, sessionId));
    }

    private String contextKey(String userId, String sessionId) {
        return RedisKeys.AI_CHAT_CONTEXT + userId + ":" + sessionId;
    }

    /** 知识库列表（管理端维护，见 AdminKnowledgeController） */
    public List<KnowledgeBase> listKnowledge(String category) {
        return knowledgeBaseMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(StringUtils.hasText(category), KnowledgeBase::getCategory, category)
                .orderByDesc(KnowledgeBase::getHitCount));
    }
}