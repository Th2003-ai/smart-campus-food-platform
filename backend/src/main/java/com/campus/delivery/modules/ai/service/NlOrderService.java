package com.campus.delivery.modules.ai.service;

import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.ai.client.AiStreamAbortedException;
import com.campus.delivery.modules.ai.client.LlmClient;
import com.campus.delivery.modules.ai.dto.AiChatRequest;
import com.campus.delivery.modules.ai.dto.AiOrderResponse;
import com.campus.delivery.modules.ai.prompt.PromptTemplates;
import com.campus.delivery.modules.ai.support.SseSupport;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.service.DishService;
import com.campus.delivery.modules.user.entity.DietProfile;
import com.campus.delivery.modules.user.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * AI 自然语言点餐。主责：成员1。
 *
 * <p>流程（需求文档 4.3 时序）：
 * <pre>
 *   学生输入自然语言 → 取饮食档案 → 组候选菜品 → 调用大模型解析意图与实体
 *   → 回查菜品 → 忌口/过敏原二次过滤 → 生成推荐理由 → 返回候选列表
 * </pre>
 *
 * <p>关键设计（需求文档 5.6.3 / 5.6.5）：
 * <ol>
 *   <li>业务数据以结构化方式注入提示词，不让模型自行猜测菜品；</li>
 *   <li>模型只返回菜品ID，菜品信息一律回查数据库，避免模型编造；</li>
 *   <li>模型调用或 JSON 解析失败时降级为关键词检索，不把异常抛给前端。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NlOrderService {

    private static final int CANDIDATE_LIMIT = 60;
    private static final int RESULT_LIMIT = 6;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 流式输出里「推荐语」与「JSON」的分隔符 */
    private static final String JSON_MARKER = "###JSON###";

    private final LlmClient llmClient;
    private final PromptTemplates promptTemplates;
    private final DishService dishService;
    private final UserService userService;

    /** 解析自然语言需求并推荐菜品 */
    public AiOrderResponse parseAndMatch(String userId, AiChatRequest request) {
        AiOrderResponse response = new AiOrderResponse();
        response.setModelVersion(llmClient.modelVersion());
        response.setSessionId(request.getSessionId());

        DietProfile profile = userService.getOrCreateDietProfile(userId);
        List<Dish> candidates = dishService.listOnShelfDishes(request.getShopId(), CANDIDATE_LIMIT);

        if (llmClient.available() && !candidates.isEmpty()) {
            try {
                Map<String, String> variables = new HashMap<>(4);
                variables.put("dietProfile", describeProfile(profile));
                variables.put("candidates", describeDishes(candidates));
                variables.put("message", request.getMessage());

                String[] prompts = promptTemplates.systemAndUser("nl-order", variables);
                JsonNode json = llmClient.chatForJson("nl-order", prompts[0], prompts[1],
                        List.of("reply", "dishIds"));

                if (json != null) {
                    response.setReply(json.path("reply").asText(""));
                    response.setConditions(conditionsWithProfile(json.path("conditions"), profile));

                    List<String> dishIds = new ArrayList<>();
                    for (JsonNode node : json.path("dishIds")) {
                        dishIds.add(node.asText());
                    }

                    List<Dish> matched = filterAllergens(dishService.listByIds(dishIds), profile);
                    matched = ensureNamedDish(matched, candidates, request.getMessage(), profile);
                    if (matched.isEmpty() && response.getReply().isEmpty()) {
                        // 模型什么都没给：用候选集兜底，保证一定有结果。
                        // 但模型已给出推荐语（比如「本店暂时没有茄子」）时不再塞销量榜，避免答非所问。
                        matched = fallbackByCandidates(candidates, profile);
                        response.setReply("没有完全符合的菜品，为你推荐几个相近的选择");
                    }
                    response.setDishes(limit(matched));
                    response.setFallback(false);
                    return response;
                }
            } catch (BusinessException e) {
                log.warn("AI 点餐调用失败，降级为关键词检索: {}", e.getMessage());
            }
        }

        // 降级：关键词检索兜底
        response.setFallback(true);
        response.setReply("AI 理解暂时不可用，已按关键词为你推荐以下菜品");
        List<Dish> keywordResult = dishService.searchByKeyword(request.getMessage(), request.getShopId(), RESULT_LIMIT);
        if (keywordResult.isEmpty()) {
            keywordResult = fallbackByCandidates(candidates, profile);
        }
        response.setDishes(limit(filterAllergens(keywordResult, profile)));
        return response;
    }

    /**
     * 流式 AI 点餐：先流式吐出「推荐语」，模型再输出结构化 JSON（用 {@code ###JSON###} 分隔）。
     *
     * <p>为什么要分隔：整段 JSON 要 20 秒左右才生成完，直接流式把 JSON 打到界面上毫无意义；
     * 让学生先看到推荐语（1~3 秒），菜品卡片等 JSON 解析完再一次性补上。
     *
     * <p>模型不按格式输出（没有分隔符/JSON 坏掉）时不报错：
     * 把已流出的文本当回复，菜品退回关键词 + 候选兜底，保证页面一定有结果。
     */
    public void streamOrder(String userId, AiChatRequest request, SseEmitter emitter) {
        DietProfile profile = userService.getOrCreateDietProfile(userId);
        List<Dish> candidates = dishService.listOnShelfDishes(request.getShopId(), CANDIDATE_LIMIT);

        // 模型没配好或没有候选菜：直接走原逻辑（含降级），一次性把结果发完
        if (!llmClient.available() || candidates.isEmpty()) {
            AiOrderResponse direct = parseAndMatch(userId, request);
            SseSupport.send(emitter, "done", direct);
            SseSupport.complete(emitter);
            return;
        }

        Map<String, String> variables = new HashMap<>(4);
        variables.put("dietProfile", describeProfile(profile));
        variables.put("candidates", describeDishes(candidates));
        variables.put("message", request.getMessage());
        String[] prompts = promptTemplates.systemAndUser("nl-order", variables);

        // 客户端断开检测：SSE 关闭后继续生成纯属浪费 Token
        AtomicBoolean clientGone = new AtomicBoolean(false);
        emitter.onCompletion(() -> clientGone.set(true));
        emitter.onError(e -> clientGone.set(true));
        emitter.onTimeout(() -> clientGone.set(true));

        StringBuilder raw = new StringBuilder();
        int[] sentLength = {0};
        int[] jsonStart = {-1};
        try {
            llmClient.chatStream("nl-order", prompts[0], prompts[1], delta -> {
                if (clientGone.get()) {
                    throw new AiStreamAbortedException("客户端已断开");
                }
                raw.append(delta);
                if (jsonStart[0] >= 0) {
                    return; // JSON 段不推给前端
                }
                int markerIndex = raw.indexOf(JSON_MARKER);
                if (markerIndex >= 0) {
                    jsonStart[0] = markerIndex + JSON_MARKER.length();
                    if (markerIndex > sentLength[0]) {
                        // 发送失败 = 客户端已断开，直接中止上游生成
                        if (!SseSupport.delta(emitter, raw.substring(sentLength[0], markerIndex))) {
                            clientGone.set(true);
                            throw new AiStreamAbortedException("客户端已断开");
                        }
                        sentLength[0] = markerIndex;
                    }
                    return;
                }
                // 分隔符可能被拆在两次增量之间，先留出分隔符长度
                int safeEnd = Math.max(0, raw.length() - JSON_MARKER.length());
                if (safeEnd > sentLength[0]) {
                    if (!SseSupport.delta(emitter, raw.substring(sentLength[0], safeEnd))) {
                        clientGone.set(true);
                        throw new AiStreamAbortedException("客户端已断开");
                    }
                    sentLength[0] = safeEnd;
                }
            });
        } catch (AiStreamAbortedException e) {
            log.info("流式点餐中止（客户端断开）: userId={}", userId);
            return;
        } catch (BusinessException e) {
            log.warn("流式点餐失败，降级为关键词检索: {}", e.getMessage());
            AiOrderResponse direct = parseAndMatch(userId, request);
            SseSupport.send(emitter, "done", direct);
            SseSupport.complete(emitter);
            return;
        }

        String reply = jsonStart[0] >= 0
                ? raw.substring(0, raw.indexOf(JSON_MARKER)).trim()
                : raw.toString().trim();
        JsonNode json = parseStreamJson(raw, jsonStart[0]);

        AiOrderResponse response = new AiOrderResponse();
        response.setModelVersion(llmClient.modelVersion());
        response.setSessionId(request.getSessionId());
        response.setReply(reply);

        if (json != null) {
            if (reply.isEmpty()) {
                response.setReply(json.path("reply").asText(""));
            }
            response.setConditions(conditionsWithProfile(json.path("conditions"), profile));
            List<String> dishIds = new ArrayList<>();
            for (JsonNode node : json.path("dishIds")) {
                dishIds.add(node.asText());
            }
            List<Dish> matched = filterAllergens(dishService.listByIds(dishIds), profile);
            matched = ensureNamedDish(matched, candidates, request.getMessage(), profile);
            if (matched.isEmpty() && response.getReply().isEmpty()) {
                matched = fallbackByCandidates(candidates, profile);
                response.setReply("没有完全符合的菜品，为你推荐几个相近的选择");
            }
            response.setDishes(limit(matched));
            response.setFallback(false);
        } else {
            response.setReply(response.getReply().isEmpty()
                    ? "AI 理解暂时不可用，已按关键词为你推荐以下菜品" : response.getReply());
            List<Dish> keywordResult = dishService.searchByKeyword(request.getMessage(), request.getShopId(), RESULT_LIMIT);
            if (keywordResult.isEmpty()) {
                keywordResult = fallbackByCandidates(candidates, profile);
            }
            response.setDishes(limit(filterAllergens(keywordResult, profile)));
            response.setFallback(true);
        }

        SseSupport.send(emitter, "done", response);
        SseSupport.complete(emitter);
    }

    /** 忌口/过敏由后端硬过滤，条件标签也以后端档案为准，避免模型漏填造成误导 */
    private Map<String, Object> conditionsWithProfile(JsonNode node, DietProfile profile) {
        Map<String, Object> map = toMap(node);
        if (profile == null) {
            return map;
        }
        List<String> banned = splitTokens(profile.getAllergyFoods());
        banned.addAll(splitTokens(profile.getDislikeFoods()));
        if (banned.isEmpty()) {
            return map;
        }
        String existing = String.valueOf(map.getOrDefault("avoid", "无"));
        if (!StringUtils.hasText(existing) || "无".equals(existing)) {
            map.put("avoid", String.join(",", banned));
        }
        return map;
    }

    /** 解析流式输出里 {@code ###JSON###} 之后的 JSON；解析失败返回 null 走降级 */
    private JsonNode parseStreamJson(StringBuilder raw, int start) {
        if (start < 0 || start >= raw.length()) {
            return null;
        }
        String extracted = llmClient.extractJson(raw.substring(start));
        if (extracted == null) {
            return null;
        }
        try {
            return MAPPER.readTree(extracted);
        } catch (Exception e) {
            log.warn("流式点餐 JSON 解析失败: {}", e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 供 RecommendService 复用的工具方法
    // ------------------------------------------------------------------

    /** 把饮食档案转成提示词可读的文本 */
    public String describeProfile(DietProfile profile) {
        if (profile == null) {
            return "（无饮食档案）";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("饮食目标：").append(goalText(profile.getDietGoal())).append("；");
        sb.append("口味偏好：").append(textOrNone(profile.getTastePreference())).append("；");
        sb.append("忌口/过敏原：").append(textOrNone(profile.getAllergyFoods())).append("；");
        sb.append("不喜欢的食材：").append(textOrNone(profile.getDislikeFoods()));
        return sb.toString();
    }

    /** 把菜品列表转成提示词可读的文本（只给ID与客观字段，避免模型编造） */
    public String describeDishes(List<Dish> dishes) {
        StringBuilder sb = new StringBuilder();
        for (Dish dish : dishes) {
            sb.append("- id=").append(dish.getId())
                    .append(" | 名称=").append(dish.getDishName())
                    .append(" | 价格=").append(dish.getPrice())
                    .append(" | 标签=").append(textOrNone(dish.getTags()))
                    .append(" | 食材=").append(textOrNone(dish.getIngredients()))
                    .append(" | 月销量=").append(dish.getMonthlySales())
                    .append('\n');
        }
        return sb.toString();
    }

    /**
     * 忌口/过敏原二次过滤。
     *
     * <p>不信任模型结果：即使模型把含过敏原的菜品排进结果，这里也会剔除。
     */
    public List<Dish> filterAllergens(List<Dish> dishes, DietProfile profile) {
        if (dishes == null || dishes.isEmpty() || profile == null) {
            return dishes == null ? List.of() : dishes;
        }
        List<String> banned = splitTokens(profile.getAllergyFoods());
        banned.addAll(splitTokens(profile.getDislikeFoods()));
        if (banned.isEmpty()) {
            return dishes;
        }
        List<Dish> result = new ArrayList<>(dishes.size());
        for (Dish dish : dishes) {
            String haystack = textOrNone(dish.getIngredients()) + "," + textOrNone(dish.getTags())
                    + "," + textOrNone(dish.getDescription());
            boolean hit = banned.stream().anyMatch(haystack::contains);
            if (!hit) {
                result.add(dish);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------

    /**
     * 学生原话里点名要的菜（如「我就要回锅肉」）必须出现在结果最前面。
     *
     * <p>模型容易因为饮食档案里的「减脂」把人劝退，这里做服务端兜底：
     * 只要候选里存在这个菜、且它不含忌口/过敏原，就强制置顶。
     */
    private List<Dish> ensureNamedDish(List<Dish> matched, List<Dish> candidates,
                                      String message, DietProfile profile) {
        if (matched == null) {
            return List.of();
        }
        if (!StringUtils.hasText(message)) {
            return matched;
        }
        Dish named = null;
        for (Dish dish : candidates) {
            String name = dish.getDishName();
            if (StringUtils.hasText(name) && name.length() > 1 && message.contains(name)) {
                named = dish;
                break;
            }
        }
        if (named == null) {
            return matched;
        }
        final Dish target = named;
        boolean already = matched.stream().anyMatch(d -> target.getId().equals(d.getId()));
        // 含忌口/过敏原是硬约束，点名也不放行
        boolean allergenSafe = !filterAllergens(List.of(target), profile).isEmpty();
        if (already || !allergenSafe) {
            return matched;
        }
        List<Dish> result = new ArrayList<>(matched.size() + 1);
        result.add(named);
        result.addAll(matched);
        return result;
    }

    /** 无历史数据或模型无结果时：按销量取候选集（冷启动策略） */
    private List<Dish> fallbackByCandidates(List<Dish> candidates, DietProfile profile) {
        return filterAllergens(candidates, profile);
    }

    private List<Dish> limit(List<Dish> dishes) {
        return dishes.size() <= RESULT_LIMIT ? dishes : dishes.subList(0, RESULT_LIMIT);
    }

    private List<String> splitTokens(String text) {
        List<String> tokens = new ArrayList<>();
        if (!StringUtils.hasText(text)) {
            return tokens;
        }
        for (String token : text.split("[,，;；、\\s]+")) {
            if (StringUtils.hasText(token)) {
                tokens.add(token.trim());
            }
        }
        return tokens;
    }

    private Map<String, Object> toMap(JsonNode node) {
        Map<String, Object> map = new LinkedHashMap<>();
        if (node == null || node.isMissingNode() || node.isNull()) {
            return map;
        }
        node.fields().forEachRemaining(entry -> map.put(entry.getKey(), entry.getValue().asText()));
        return map;
    }

    private String goalText(Integer goal) {
        if (goal == null) {
            return "普通";
        }
        switch (goal) {
            case 1:
                return "减脂";
            case 2:
                return "增肌";
            default:
                return "普通";
        }
    }

    private String textOrNone(String text) {
        return StringUtils.hasText(text) ? text : "无";
    }
}
