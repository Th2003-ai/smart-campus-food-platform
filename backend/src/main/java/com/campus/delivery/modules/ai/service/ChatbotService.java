package com.campus.delivery.modules.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.admin.service.TicketService;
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
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
 * （{@code campus.ai.context-rounds}）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatbotService {

    private static final int KNOWLEDGE_LIMIT = 3;
    private static final int ORDER_CONTEXT_LIMIT = 3;
    private static final long CONTEXT_TTL_MINUTES = 60L;

    /** 转人工标记：出现即建工单，返回前端前要剥掉 */
    private static final String TICKET_MARKER = "[NEED_TICKET]";

    /** 订单相关问题关键词，命中时携带订单数据 */
    private static final List<String> ORDER_KEYWORDS =
            List.of("订单", "我的单", "送到", "多久", "配送", "取餐", "退款", "取消", "骑手", "出餐");

    private final LlmClient llmClient;
    private final PromptTemplates promptTemplates;
    private final KnowledgeBaseMapper knowledgeBaseMapper;
    private final OrderService orderService;
    private final TicketService ticketService;
    private final RedisTemplate<String, Object> redisTemplate;
    /** ES 知识库检索（不可用时回退 MySQL） */
    private final com.campus.delivery.modules.search.service.EsSearchService esSearchService;

    /** 多轮对话问答 */
    public Map<String, Object> chat(String userId, AiChatRequest request) {
        String sessionId = StringUtils.hasText(request.getSessionId())
                ? request.getSessionId()
                : UUID.randomUUID().toString().replace("-", "");
        String question = request.getMessage();

        List<String> history = loadContext(sessionId);
        List<KnowledgeBase> knowledge = searchKnowledge(shortKeyword(question));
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
        String answer = llmClient.chat(prompts[0], prompts[1]);

        // 模型自述无法解决时转人工工单
        boolean needTicket = answer.contains("[NEED_TICKET]");
        if (needTicket) {
            answer = answer.replace("[NEED_TICKET]", "").trim();
            createTicket(userId, sessionId, question, null);
        }

        appendContext(sessionId, question, answer);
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
     *       最后统一剥离，不会把标记漏给学生。</li>
     * </ul>
     */
    public void streamChat(String userId, AiChatRequest request, SseEmitter emitter) {
        String sessionId = StringUtils.hasText(request.getSessionId())
                ? request.getSessionId()
                : UUID.randomUUID().toString().replace("-", "");
        String question = request.getMessage();

        List<KnowledgeBase> knowledge = searchKnowledge(shortKeyword(question));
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
        variables.put("history", String.join("\n", loadContext(sessionId)));
        variables.put("message", question);
        String[] prompts = promptTemplates.systemAndUser("chatbot", variables);

        StringBuilder raw = new StringBuilder();
        int[] sentLength = {0};
        try {
            llmClient.chatStream(prompts[0], prompts[1], delta -> {
                raw.append(delta);
                // 留出标记长度，避免 [NEED_TICKET] 被拆成两段推到前端
                int safeEnd = Math.max(0, raw.length() - TICKET_MARKER.length());
                if (safeEnd > sentLength[0]) {
                    SseSupport.delta(emitter, raw.substring(sentLength[0], safeEnd));
                    sentLength[0] = safeEnd;
                }
            });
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
        appendContext(sessionId, question, answer);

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

    /** 取问题的核心关键词（简化处理：去掉常见疑问词后取前 10 个字符） */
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

    private void createTicket(String userId, String sessionId, String question, String orderId) {
        try {
            ticketService.createFromChat(userId, sessionId, orderId, question);
        } catch (Exception e) {
            log.error("工单创建失败", e);
        }
    }

    // ------------------------------------------------------------------
    // 上下文（Redis 滑动窗口）
    // ------------------------------------------------------------------

    // ------------------------------------------------------------------
    // 场景 6（PPT 第 13 页）：客服多轮对话上下文
    //   结构：String(JSON 数组) —— ai:chat:context:{sessionId}
    //         逻辑上是「滑动窗口」，只保留最近 N 轮；注意 Redis 里存的是序列化字符串，
    //         不是 Redis 原生 List，所以不能用 LRANGE 分片读。
    //   过期：60 分钟（会话过期就重开，丢了也不影响业务）
    //   为什么放 Redis：对话状态不属于「绝不能丢」的数据，放内存库 + TTL 最省事
    // ------------------------------------------------------------------

    @SuppressWarnings("unchecked")
    private List<String> loadContext(String sessionId) {
        Object cached = redisTemplate.opsForValue().get(RedisKeys.AI_CHAT_CONTEXT + sessionId);
        if (cached instanceof List) {
            return (List<String>) cached;
        }
        return new ArrayList<>();
    }

    private void appendContext(String sessionId, String question, String answer) {
        List<String> history = loadContext(sessionId);
        history.add("用户：" + question);
        history.add("客服：" + answer);

        // 滑动窗口：只保留最近 6 轮（12 条）
        int maxMessages = 12;
        if (history.size() > maxMessages) {
            history = new ArrayList<>(history.subList(history.size() - maxMessages, history.size()));
        }
        redisTemplate.opsForValue().set(RedisKeys.AI_CHAT_CONTEXT + sessionId, history,
                CONTEXT_TTL_MINUTES, TimeUnit.MINUTES);
        // TODO(成员3)：对话消息落库 ai_chat_session / ai_chat_message，供管理端查看客服对话记录
    }

    /** 清空会话上下文 */
    public void clearContext(String sessionId) {
        redisTemplate.delete(RedisKeys.AI_CHAT_CONTEXT + sessionId);
    }

    /** 知识库列表（管理端维护，见 AdminKnowledgeController） */
    public List<KnowledgeBase> listKnowledge(String category) {
        return knowledgeBaseMapper.selectList(new LambdaQueryWrapper<KnowledgeBase>()
                .eq(StringUtils.hasText(category), KnowledgeBase::getCategory, category)
                .orderByDesc(KnowledgeBase::getHitCount));
    }
}
