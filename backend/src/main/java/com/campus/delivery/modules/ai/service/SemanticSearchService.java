package com.campus.delivery.modules.ai.service;

import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.common.exception.BusinessException;
import com.campus.delivery.modules.ai.client.LlmClient;
import com.campus.delivery.modules.ai.dto.AiChatRequest;
import com.campus.delivery.modules.ai.dto.AiOrderResponse;
import com.campus.delivery.modules.ai.prompt.PromptTemplates;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.service.DishService;
import com.campus.delivery.modules.user.entity.DietProfile;
import com.campus.delivery.modules.user.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * AI 语义搜索。主责：成员1。
 *
 * <p>支持口语化、模糊化描述（如「适合减脂的」「不上火的」），
 * 模型负责理解语义并输出菜品ID，菜品信息一律回查数据库。
 * 失败时降级为关键词检索（需求文档 5.6.3）。
 *
 * <p><b>2026-12 补充</b>：加了 10 分钟结果缓存。
 * 语义搜索是纯读接口、同样的输入会反复出现（首页猜你喜欢、搜索历史点回），
 * 之前每次都要真调一次模型；缓存 key 由「店铺 + 输入 + 饮食档案」共同决定，
 * 档案改了就自然失效，不会把旧画像的推荐结果串给用户。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SemanticSearchService {

    private static final int CANDIDATE_LIMIT = 60;
    private static final int RESULT_LIMIT = 10;

    /** 搜索结果缓存 10 分钟：菜品/价格变化对搜索补全的影响可以接受 */
    private static final long CACHE_MINUTES = 10L;

    private final LlmClient llmClient;
    private final PromptTemplates promptTemplates;
    private final DishService dishService;
    private final UserService userService;
    private final NlOrderService nlOrderService;
    private final RedisTemplate<String, Object> redisTemplate;

    /** 语义搜索 */
    public AiOrderResponse search(String userId, AiChatRequest request) {
        AiOrderResponse response = new AiOrderResponse();
        response.setModelVersion(llmClient.modelVersion());
        response.setSessionId(request.getSessionId());

        DietProfile profile = userService.getOrCreateDietProfile(userId);
        String cacheKey = cacheKey(request, profile);

        CachedResult cached = readCache(cacheKey);
        if (cached != null) {
            response.setReply(cached.reply());
            response.setDishes(nlOrderService.filterAllergens(dishService.listByIds(cached.dishIds()), profile));
            response.setFallback(cached.fallback());
            return response;
        }

        List<Dish> candidates = dishService.listOnShelfDishes(request.getShopId(), CANDIDATE_LIMIT);
        if (llmClient.available() && !candidates.isEmpty()) {
            try {
                Map<String, String> variables = new HashMap<>(4);
                variables.put("dietProfile", nlOrderService.describeProfile(profile));
                variables.put("candidates", nlOrderService.describeDishes(candidates));
                variables.put("message", request.getMessage());

                String[] prompts = promptTemplates.systemAndUser("semantic-search", variables);
                JsonNode json = llmClient.chatForJson("semantic-search", prompts[0], prompts[1],
                        List.of("reply", "dishIds"));
                if (json != null) {
                    String reply = json.path("reply").asText("");
                    List<String> dishIds = new ArrayList<>();
                    for (JsonNode node : json.path("dishIds")) {
                        dishIds.add(node.asText());
                    }
                    List<Dish> matched = nlOrderService.filterAllergens(dishService.listByIds(dishIds), profile);
                    if (!matched.isEmpty()) {
                        response.setReply(reply);
                        response.setDishes(matched);
                        response.setFallback(false);
                        writeCache(cacheKey, new CachedResult(reply,
                                matched.stream().map(Dish::getId).toList(), false));
                        return response;
                    }
                }
            } catch (BusinessException e) {
                log.warn("语义搜索调用失败，降级为关键词检索: {}", e.getMessage());
            }
        }

        response.setFallback(true);
        response.setReply("已按关键词为你匹配以下菜品");
        response.setDishes(nlOrderService.filterAllergens(
                dishService.searchByKeyword(request.getMessage(), request.getShopId(), RESULT_LIMIT), profile));
        return response;
    }

    // ------------------------------------------------------------------

    private String cacheKey(AiChatRequest request, DietProfile profile) {
        String raw = nullToEmpty(request.getShopId()) + "|" + nullToEmpty(request.getMessage()) + "|" + profileSignature(profile);
        return RedisKeys.AI_SEARCH_CACHE + DigestUtils.md5DigestAsHex(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** 画像指纹：目标 + 口味 + 忌口 + 不喜欢；任一项变化都会产生新 key */
    private String profileSignature(DietProfile profile) {
        if (profile == null) {
            return "none";
        }
        return nullToEmpty(String.valueOf(profile.getDietGoal())) + "|"
                + nullToEmpty(profile.getTastePreference()) + "|"
                + nullToEmpty(profile.getAllergyFoods()) + "|"
                + nullToEmpty(profile.getDislikeFoods());
    }

    private CachedResult readCache(String key) {
        try {
            Object cached = redisTemplate.opsForValue().get(key);
            if (cached instanceof Map<?, ?> map) {
                Object reply = map.get("reply");
                Object fallback = map.get("fallback");
                Object ids = map.get("dishIds");
                if (ids instanceof List<?> list) {
                    List<String> dishIds = list.stream().map(String::valueOf).toList();
                    if (!dishIds.isEmpty()) {
                        return new CachedResult(reply == null ? "" : String.valueOf(reply), dishIds,
                                Boolean.TRUE.equals(fallback));
                    }
                }
            }
        } catch (Exception e) {
            log.debug("读取语义搜索缓存失败（忽略）: {}", e.getMessage());
        }
        return null;
    }

    private void writeCache(String key, CachedResult result) {
        Map<String, Object> value = new HashMap<>(4);
        value.put("reply", result.reply());
        value.put("dishIds", result.dishIds());
        value.put("fallback", result.fallback());
        try {
            redisTemplate.opsForValue().set(key, value, CACHE_MINUTES, TimeUnit.MINUTES);
        } catch (Exception e) {
            log.debug("写入语义搜索缓存失败（忽略）: {}", e.getMessage());
        }
    }

    private String nullToEmpty(String text) {
        return text == null ? "" : text;
    }

    /** 缓存内容：只存结果的轻量字段，不存整份菜品实体（体积大且容易过期） */
    private record CachedResult(String reply, List<String> dishIds, boolean fallback) {
    }
}