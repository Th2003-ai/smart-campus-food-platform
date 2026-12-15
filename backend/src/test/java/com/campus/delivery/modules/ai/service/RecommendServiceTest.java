package com.campus.delivery.modules.ai.service;

import com.campus.delivery.common.constant.RedisKeys;
import com.campus.delivery.modules.ai.client.LlmClient;
import com.campus.delivery.modules.ai.prompt.PromptTemplates;
import com.campus.delivery.modules.dish.entity.Dish;
import com.campus.delivery.modules.dish.service.DishService;
import com.campus.delivery.modules.user.entity.DietProfile;
import com.campus.delivery.modules.user.service.UserService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RecommendService 单元测试：缓存命中、模型重排、冷启动降级、条数归一化、时段感知。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecommendServiceTest {

    @Mock private LlmClient llmClient;
    @Mock private PromptTemplates promptTemplates;
    @Mock private DishService dishService;
    @Mock private UserService userService;
    @Mock private NlOrderService nlOrderService;
    @Mock private RedisTemplate<String, Object> redisTemplate;
    @Mock private ValueOperations<String, Object> valueOps;

    @InjectMocks private RecommendService recommendService;

    private final ObjectMapper mapper = new ObjectMapper();
    private DietProfile profile;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(valueOps.get(anyString())).thenReturn(null);
        profile = new DietProfile();
        profile.setUserId("u1");
        when(userService.getOrCreateDietProfile("u1")).thenReturn(profile);
        when(llmClient.modelVersion()).thenReturn("deepseek-v1");
        when(promptTemplates.systemAndUser(eq("recommend-reason"), any())).thenReturn(new String[]{"sys", "user"});
        when(nlOrderService.describeProfile(any())).thenReturn("画像");
        when(nlOrderService.describeDishes(anyList())).thenReturn("候选");
        when(nlOrderService.filterAllergens(anyList(), any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    @DisplayName("缓存命中：直接返回缓存结果，不再查库/调模型")
    void recommend_cacheHit() {
        Map<String, Object> cached = Map.of("dishes", List.of(dish("d1")), "coldStart", false);
        when(valueOps.get(RedisKeys.AI_RECOMMEND + "u1:home:6")).thenReturn(cached);

        Map<String, Object> result = recommendService.recommend("u1", "home", null);

        assertThat(result).isSameAs(cached);
        verify(dishService, never()).listOnShelfDishes(any(), anyInt());
        verify(llmClient, never()).chatForJson(anyString(), anyString(), anyString(), anyList());
    }

    @Test
    @DisplayName("模型重排成功：返回模型排序结果与可解释理由")
    void recommend_llmRerank() throws Exception {
        Dish d1 = dish("d1");
        Dish d2 = dish("d2");
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of(d1, d2));
        when(llmClient.available()).thenReturn(true);
        JsonNode json = mapper.readTree("{\"dishIds\":[\"d1\",\"d2\"],\"reason\":\"高蛋白、清淡\"}");
        when(llmClient.chatForJson(eq("recommend"), anyString(), anyString(), eq(List.of("dishIds"))))
                .thenReturn(json);
        when(dishService.listByIds(List.of("d1", "d2"))).thenReturn(List.of(d1, d2));

        Map<String, Object> result = recommendService.recommend("u1", "home", 2);

        assertThat(result.get("coldStart")).isEqualTo(false);
        assertThat(result.get("reason")).isEqualTo("高蛋白、清淡");
        assertThat(result.get("modelVersion")).isEqualTo("deepseek-v1");
        assertThat((List<?>) result.get("dishes")).hasSize(2);
        verify(valueOps).set(eq(RedisKeys.AI_RECOMMEND + "u1:home:2"), any(), eq(10L), eq(TimeUnit.MINUTES));
    }

    @Test
    @DisplayName("模型返回空/字段缺失：退化为规则推荐（冷启动）")
    void recommend_llmEmpty_fallsBack() throws Exception {
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of(dish("d1")));
        when(llmClient.available()).thenReturn(true);
        when(llmClient.chatForJson(eq("recommend"), anyString(), anyString(), anyList()))
                .thenReturn(mapper.readTree("{\"dishIds\":[]}"));
        when(dishService.listByIds(anyList())).thenReturn(List.of());

        Map<String, Object> result = recommendService.recommend("u1", "home", null);

        assertThat(result.get("coldStart")).isEqualTo(true);
        assertThat((String) result.get("reason")).contains("校园热门");
    }

    @Test
    @DisplayName("模型异常：不阻断推荐，降级为规则推荐")
    void recommend_llmThrows_fallsBack() {
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of(dish("d1")));
        when(llmClient.available()).thenReturn(true);
        when(llmClient.chatForJson(anyString(), anyString(), anyString(), anyList()))
                .thenThrow(new RuntimeException("timeout"));

        Map<String, Object> result = recommendService.recommend("u1", "home", null);

        assertThat(result.get("coldStart")).isEqualTo(true);
    }

    @Test
    @DisplayName("模型未配置：直接走规则推荐")
    void recommend_llmUnavailable() {
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of(dish("d1")));
        when(llmClient.available()).thenReturn(false);

        Map<String, Object> result = recommendService.recommend("u1", "home", null);

        assertThat(result.get("coldStart")).isEqualTo(true);
        verify(llmClient, never()).chatForJson(anyString(), anyString(), anyString(), anyList());
    }

    @Test
    @DisplayName("候选为空：返回空列表的冷启动结果")
    void recommend_noCandidates() {
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of());
        when(llmClient.available()).thenReturn(true);

        Map<String, Object> result = recommendService.recommend("u1", "home", null);

        assertThat((List<?>) result.get("dishes")).isEmpty();
        assertThat(result.get("coldStart")).isEqualTo(true);
    }

    @Test
    @DisplayName("条数归一化：0→1、超大→20、空→6，缓存 key 带条数")
    void recommend_limitNormalizedInCacheKey() {
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of());
        when(llmClient.available()).thenReturn(false);

        recommendService.recommend("u1", "home", 0);
        recommendService.recommend("u1", "home", 100);
        recommendService.recommend("u1", "home", null);

        verify(valueOps).get(RedisKeys.AI_RECOMMEND + "u1:home:1");
        verify(valueOps).get(RedisKeys.AI_RECOMMEND + "u1:home:20");
        verify(valueOps).get(RedisKeys.AI_RECOMMEND + "u1:home:6");
    }

    @Test
    @DisplayName("Redis 读/写异常：推荐功能降级但不报错")
    void recommend_redisExceptions_degrade() {
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("redis down"));
        doThrow(new RuntimeException("redis down")).when(valueOps)
                .set(anyString(), any(), anyLong(), any(TimeUnit.class));
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of(dish("d1")));
        when(llmClient.available()).thenReturn(false);

        Map<String, Object> result = recommendService.recommend("u1", "home", null);

        assertThat(result).containsKeys("dishes", "reason", "coldStart");
    }

    @Test
    @DisplayName("不同场景的提示词文案：AI_ORDER / SEARCH / 默认首页")
    void recommend_sceneText() {
        List<Map<String, String>> captured = new ArrayList<>();
        when(promptTemplates.systemAndUser(eq("recommend-reason"), any())).thenAnswer(inv -> {
            captured.add(inv.getArgument(1));
            return new String[]{"sys", "user"};
        });
        when(dishService.listOnShelfDishes(isNull(), eq(40))).thenReturn(List.of(dish("d1")));
        when(llmClient.available()).thenReturn(true);
        when(llmClient.chatForJson(anyString(), anyString(), anyString(), anyList())).thenReturn(null);

        recommendService.recommend("u1", "AI_ORDER", null);
        recommendService.recommend("u1", "SEARCH", null);
        recommendService.recommend("u1", null, null);
        recommendService.recommend("u1", "OTHER", null);

        assertThat(captured).hasSize(4);
        assertThat(captured.get(0).get("scene")).contains("AI 点餐结果页");
        assertThat(captured.get(1).get("scene")).contains("搜索结果页");
        assertThat(captured.get(2).get("scene")).isEqualTo("首页推荐");
        assertThat(captured.get(3).get("scene")).contains("首页个性化推荐");
    }

    @Test
    @DisplayName("时段感知：按当前小时返回早/午/晚/夜宵")
    void currentTimeSlot() {
        int hour = LocalTime.now().getHour();
        String expected = hour < 10 ? "BREAKFAST"
                : hour < 14 ? "LUNCH"
                : hour < 20 ? "DINNER" : "NIGHT_SNACK";

        assertThat(recommendService.currentTimeSlot()).isEqualTo(expected);
    }

    private Dish dish(String id) {
        Dish dish = new Dish();
        dish.setId(id);
        dish.setDishName(id);
        dish.setPrice(new java.math.BigDecimal("10.00"));
        dish.setStatus(1);
        return dish;
    }
}